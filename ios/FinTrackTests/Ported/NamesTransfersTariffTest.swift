import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/NamesTransfersTariffTest.kt - expected values are the Kotlin ones.
final class NamesTransfersTariffTest: XCTestCase {

    lazy var bank = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)

    lazy var broker = AccountEntity(id: 2, name: "Trade Republic", initialBalanceCents: 500_000)

    lazy var paypal = AccountEntity(id: 3, name: "PayPal")

    lazy var accounts = [bank, broker, paypal]

    lazy var bankPurpose = "Erika Muster · Erika Muster TRBKDEBB DE75100123450600000001 Sparbetrag · Überweisung"

    lazy var brokerPurpose = "Incoming transfer from Erika Muster (DE75330400010000000001) · TRANSFER_INSTANT_INBOUND"

    func tx(id: Int, dateKey: Int, cents: Int, accountId: Int, type: String, name: String = "Erika Muster", purpose: String = "") -> TransactionEntity { TransactionEntity(
        id: id, merchantName: name, rawPurpose: purpose, amountCents: cents, type: type,
        yearMonth: "%04d-%02d".kFormat(dateKey / 10_000, dateKey / 100 % 100), dayOfMonth: dateKey % 100,
        dateKey: dateKey, accountId: accountId, categoryId: 1, externalHash: "h\(id)"
    )
    }

    lazy var sent = tx(id: 1, dateKey: 20261103, cents: 60_000, accountId: 1, type: TransactionType.EXPENSE, purpose: bankPurpose)

    lazy var received = tx(id: 2, dateKey: 20261102, cents: 60_000, accountId: 2, type: TransactionType.INCOME, purpose: brokerPurpose)

    func balances(txs: [TransactionEntity]) -> [Int: Int] {
        AccountBalanceCalculations.computeAccountBalances(accounts, txs, todayKey: 20261231).kAssociate { it in ( it.account.id ,  it.balanceCents )}
    }

    // --- Merchant names ---
    func test_card_labels_become_the_names_people_know() throws {
        let expected = [
            "SumUp *Asia Wok" : "Asia Wok",
            "LSP*LOsteria Musterstadt" : "L'Osteria",
            "UZR*SUNNY POKE BOWL" : "Sunny Poke Bowl",
            "MGP*Vinted" : "Vinted",
            "Hema EV1234 Musterstadt" : "HEMA",
            "HIT 042 Musterstadt-Nord" : "HIT",
            "BACKWERK 0815" : "BackWerk",
            "Baeckerei Sonnenschein FL 31" : "Bäckerei Sonnenschein",
            "MC DONALDS 1168" : "McDonald's",
            "HANS-PETER BEISPIEL E.K" : "Hans-Peter Beispiel",
            "Post Apotheke OHG" : "Post Apotheke",
            "Only Stores Germany" : "ONLY",
            "NEW YORKER Retail Deut" : "New Yorker",
            "BKK XY" : "BKK XY",
            "BARGELDEINZAHLUNG KARTE 0" : "Bargeldeinzahlung",
            "Parkhaus Lindenstrasse" : "Parkhaus Lindenstraße",
            "Total Nb001234 Musterort" : "TotalEnergies",
            "Muster, Peter Paul" : "Peter Paul Muster",
            "Erika Maria Muster Und" : "Erika Maria Muster"
        ]
        expected.forEach { (raw, name) in
            XCTAssertEqual( name, MerchantNameExtractor.extractCleanName(raw), raw)
            XCTAssertEqual( name, MerchantNameRefiner.refine(name), "stable: \(name)")
        }
    }

    func test_persons_securities_and_unclear_names_stay_as_they_are() throws {
        [
            "Max Mustermann", "R. Muster", "Thomas Huber", "Lena Star", "Core S&P 500 USD (Acc)", "Core MSCI World USD (Acc)",
            "Hochschule Musterstadt-Nord", "Mensa St. Musterort", "PayPal", "Mangopay", "Drillisch Online", "kleinanzeigen.de", "REWE"
        ].forEach { it in XCTAssertEqual(it, MerchantNameRefiner.refine(it)) }
    }

    func test_better_names_keep_learned_rules_and_don_t_import_bookings_twice() throws {
        let food = CategoryEntity(id: 10, name: "Lebensmittel")
        let rule = MerchantRuleEntity(id: 1, pattern: "HIT 042 Musterstadt-Nord", displayNameOverride: "HIT 042 Musterstadt-Nord", categoryId: 10)
        let csv = "Buchungstag;Buchungstext;Betrag\n12.05.2026;HIT 042 Musterstadt-Nord;-7,66\n"
        func parse(existing: [TransactionEntity]) -> CsvParseResult { CsvBankImporter.parseCsv(
            csvContent: csv, targetAccount: broker, allAccounts: accounts, categories: [food], rules: [rule], existingTransactions: existing, existingHashes: existing.compactMap { it in it.externalHash }.kToSet()
        )
    }
        let item = parse(existing: []).items.kSingle()
        XCTAssertEqual("HIT", item.merchantName)
        XCTAssertEqual(10, item.categoryId)

        let stored = CsvPreviewEditing.toTransactionEntity(item).copy { c in c.id = 5; c.merchantName = "HIT 042 Musterstadt-Nord" }
        XCTAssertTrue(parse(existing: [stored]).items.kSingle().isDuplicate)
        XCTAssertTrue( parse(existing: [stored.copy { c in c.externalHash = "old" }]).items.kSingle().isDuplicate, "other hash, same content")
    }

    // --- Transfers between own accounts ---
    func test_both_sides_of_an_own_transfer_are_neither_income_nor_expense_and_keep_the_balances() throws {
        let before = balances(txs: [sent, received])
        let pair = OwnTransferMatcher.analyze(accounts, [sent, received]).certain.kSingle()
        let txs = OwnTransferMatcher.toTransfers(pair)
        XCTAssertEqual(before, balances(txs: txs))
        XCTAssertEqual([40_000, 560_000, 0], accounts.map { it in balances(txs: txs)[it.id] })
        let income = CategoryEntity(id: 1, name: "Einkommen", isIncome: true)
        let overview = OverviewCalculations.computeOverviewSummary(selectedYearMonth: "2026-11", financialMonthStartDay: 1, fixedItems: [], budgets: [], categories: [income], transactions: txs, allocations: [])
        XCTAssertEqual(0, overview.totalMonthlyIncomeCents)
        XCTAssertEqual(0, overview.unbudgetedVariableExpensesCents)
        XCTAssertTrue(OwnTransferMatcher.analyze(accounts, txs).certain.isEmpty)
    }

    func test_same_amount_from_a_friend_without_bank_evidence_or_already_decided_is_no_own_transfer() throws {
        func certain(txs: TransactionEntity...) -> [OwnTransferMatcher.TransferPair] { OwnTransferMatcher.analyze(accounts, txs.kToList()).certain }
        XCTAssertTrue(certain(txs: sent, received.copy { c in c.merchantName = "Max Mustermann" }).isEmpty)
        XCTAssertTrue(certain(txs: sent.copy { c in c.rawPurpose = "Pizza" }, received.copy { c in c.rawPurpose = "Pizza" }).isEmpty)
        XCTAssertTrue(certain(txs: sent, received.copy { c in c.amountCents = 60_001 }).isEmpty)
        XCTAssertTrue(certain(txs: sent, received.copy { c in c.dateKey = 20261110 }).isEmpty)
        XCTAssertTrue(certain(txs: sent.copy { c in c.isTransferReviewed = true }, received).isEmpty)
        XCTAssertTrue(certain(txs: sent, received.copy { c in c.accountId = 1 }).isEmpty)
    }

    func test_two_equal_transfers_on_one_day_are_matched_one_to_one() throws {
        let txs = [sent, received, sent.copy { c in c.id = 3 }, received.copy { c in c.id = 4 }]
        let pairs = OwnTransferMatcher.analyze(accounts, txs).certain
        XCTAssertEqual(Set([1, 3]), pairs.map { it in it.outgoing.id }.kToSet())
        XCTAssertEqual(Set([2, 4]), pairs.map { it in it.incoming.id }.kToSet())
    }

    func test_hidden_own_transfers_are_only_suggested_because_they_change_the_balances() throws {
        let txs = [sent.copy { c in c.isHidden = true }, received.copy { c in c.isHidden = true }]
        let result = OwnTransferMatcher.analyze(accounts, txs)
        XCTAssertTrue(result.certain.isEmpty)
        let transfers = OwnTransferMatcher.toTransfers(result.hidden.kSingle())
        XCTAssertEqual(100_000, balances(txs: txs)[1])
        XCTAssertEqual(40_000, balances(txs: transfers)[1])
        XCTAssertEqual(560_000, balances(txs: transfers)[2])
    }

    func test_payout_from_PayPal_to_the_bank_is_a_transfer_a_purchase_with_the_same_amount_is_not() throws {
        let payout = tx(id: 1, dateKey: 20260805, cents: 22_098, accountId: 3, type: TransactionType.EXPENSE, name: "Buchung (ohne Händler)", purpose: "Von Nutzer eingeleitete Abbuchung")
        let purchase = tx(id: 2, dateKey: 20260805, cents: 22_098, accountId: 3, type: TransactionType.EXPENSE, name: "Shop", purpose: "Handyzahlung")
        let arrival = tx(id: 3, dateKey: 20260806, cents: 22_098, accountId: 1, type: TransactionType.INCOME, name: "PayPal", purpose: "PAYPAL INSTANT TRANSFER")
        let pair = OwnTransferMatcher.analyze(accounts, [purchase, payout, arrival]).certain.kSingle()
        XCTAssertEqual(1, pair.outgoing.id)
        XCTAssertTrue(OwnTransferMatcher.analyze(accounts, [purchase, arrival]).certain.isEmpty)
        // The payout is no purchase that a bank debit could pay
        let debit = tx(id: 4, dateKey: 20260807, cents: 22_098, accountId: 1, type: TransactionType.EXPENSE, name: "PayPal", purpose: "PayPal Europe")
        let txs = OwnTransferMatcher.toTransfers(pair) + debit
        XCTAssertEqual([4], PayPalTransferMatcher.analyze(accounts, txs).uncertain.map { it in it.id })
    }

    func test_removing_one_side_turns_the_other_one_back_into_a_normal_booking() throws {
        let both = OwnTransferMatcher.toTransfers(OwnTransferMatcher.TransferPair(outgoing: sent, incoming: received)), out = both[0], incoming = both[1]
        let txs = [out, incoming]
        let freedIncoming = OwnTransferMatcher.releasedPartner(out, txs)
        XCTAssertEqual(TransactionType.INCOME, freedIncoming?.type)
        XCTAssertEqual(2, freedIncoming?.id)
        let freedOutgoing = OwnTransferMatcher.releasedPartner(incoming, txs)
        XCTAssertEqual(TransactionType.EXPENSE, freedOutgoing?.type)
        XCTAssertNil(freedOutgoing?.transferAccountId)
        XCTAssertNil(OwnTransferMatcher.releasedPartner(sent, [sent, received]))
        // A PayPal debit has no second side
        let debit = sent.copy { c in c.id = 9; c.type = TransactionType.TRANSFER; c.transferAccountId = 3 }
        XCTAssertNil(OwnTransferMatcher.releasedPartner(debit, [debit, incoming]))
    }

    func test_importing_the_statement_again_recognizes_both_sides_of_a_transfer() throws {
        let both = OwnTransferMatcher.toTransfers(OwnTransferMatcher.TransferPair(outgoing: sent, incoming: received)), out = both[0], incoming = both[1]
        XCTAssertTrue(incoming.isTransferCounterpart)
        func duplicate(existing: TransactionEntity, signed: Int, type: String) -> TransactionEntity? { CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions: [existing], consumedExistingIds: [], accountId: existing.accountId,
            dateKey: existing.dateKey, amountCents: existing.amountCents, signedCents: signed,
            candidateMerchant: "Erika Muster", candidatePurpose: existing.rawPurpose, candidateType: type
        )
    }
        XCTAssertNotNil(duplicate(existing: incoming, signed: 60_000, type: TransactionType.INCOME))
        XCTAssertNil(duplicate(existing: incoming, signed: -60_000, type: TransactionType.EXPENSE))
        XCTAssertNotNil(duplicate(existing: out, signed: -60_000, type: TransactionType.EXPENSE))
    }

    // --- Individual tariffs ---
    lazy var now = 1_795_000_000_000

    lazy var car = FixedItemEntity(
        id: 11, title: "Kraftfahrtversicherung (BASIS-Tarif)", amountCents: 61_200,
        interval: BillingInterval.ANNUAL, isContract: true, providerName: "Muster Versicherung AG"
    )

    lazy var phone = FixedItemEntity(id: 12, title: "10GB Internet Handy", amountCents: 499, isContract: true, providerName: "sim.de")

    func finding(title: String, savings: Int = 1_250, individual: Bool = true, lost: String = "", newPrice: Int = 0) -> TariffFinding {
        TariffFinding(fixedItemTitle: title, hasCheaperOption: true, estimatedMonthlySavingsCents: savings, recommendation: "Vergleichen lohnt sich.", isIndividualComparison: individual, lostBenefits: lost, newTariffMonthlyCents: newPrice)
    }

    func accepted(f: TariffFinding, item: FixedItemEntity) -> [AcceptedTariff] { IndividualTariff.acceptedFindings([f], [item], now: now) }

    func test_contracts_are_recognized_by_kind_and_taxes_are_not_comparable() throws {
        func kind(title: String, provider: String = "") -> IndividualTariff.Kind { IndividualTariff.kindOf(FixedItemEntity(title: title, amountCents: 1, providerName: provider)) }
        XCTAssertEqual(IndividualTariff.Kind.car, IndividualTariff.kindOf(car))
        XCTAssertEqual(IndividualTariff.Kind.phoneInternet, IndividualTariff.kindOf(phone))
        XCTAssertEqual(IndividualTariff.Kind.notComparable, kind(title: "Autosteuer"))
        XCTAssertEqual(IndividualTariff.Kind.notComparable, kind(title: "Semesterbeitrag"))
        XCTAssertEqual(IndividualTariff.Kind.notComparable, kind(title: "Autoinspektion"))
        XCTAssertEqual(IndividualTariff.Kind.home, kind(title: "Privathaftpflicht", provider: "HUK"))
        XCTAssertEqual(IndividualTariff.Kind.subscription, kind(title: "YouTube Premium"))
        XCTAssertEqual(IndividualTariff.Kind.energy, kind(title: "Strom", provider: "Stadtwerke"))
        XCTAssertFalse(IndividualTariff.isCheckable(FixedItemEntity(title: "Autosteuer", amountCents: 4_500), "2026-11"))
    }

    func test_car_insurance_without_individual_data_gets_questions_instead_of_a_saving() throws {
        XCTAssertTrue(accepted(f: finding(title: car.title), item: car).isEmpty)
        let questions = IndividualTariff.openQuestions(car, now: now)
        XCTAssertTrue(questions.contains { it in it.question.kContains("Sondereinstufung") })
        XCTAssertEqual(11, IndividualTariff.contractIdOf(questions.kFirst().key))
        XCTAssertNil(IndividualTariff.contractIdOf("wohnflaeche_qm"))
    }

    func test_answers_are_stored_with_the_contract_and_not_asked_again() throws {
        var item = car
        IndividualTariff.openQuestions(car, now: now).forEach { it in item = IndividualTariff.withAnswer(item, question: it.question, answer: "Antwort") }
        XCTAssertTrue(IndividualTariff.openQuestions(item, now: now).isEmpty)
        let first = IndividualTariff.openQuestions(car, now: now).kFirst()
        let changed = IndividualTariff.withAnswer(item, question: first.question, answer: "Neu")
        XCTAssertEqual(item.tariffDetails.kLines().count, changed.tariffDetails.kLines().count)
        XCTAssertTrue(changed.tariffDetails.kContains("Neu"))
    }

    func test_young_driver_upgrade_that_ends_with_the_contract_blocks_a_general_saving() throws {
        let withBenefit = car.copy { c in c.tariffDetails = "SF 4 / 55 %"; c.switchDisadvantages = "Young-Driver-Hochstufung entfällt" }
        XCTAssertTrue(IndividualTariff.hasNonTransferableBenefits(withBenefit))
        XCTAssertTrue(accepted(f: finding(title: car.title), item: withBenefit).isEmpty)
        XCTAssertTrue( accepted(f: finding(title: car.title, savings: 300, individual: true, lost: "Hochstufung", newPrice: 5_600), item: withBenefit).isEmpty, "small saving")
        XCTAssertTrue(IndividualTariff.keepNotes([finding(title: car.title)], [withBenefit], now: now).kSingle().kContains("Young-Driver"))
        // Still much cheaper although the upgrade is gone
        let result = accepted(f: finding(title: car.title, savings: 2_000, individual: true, lost: "Young-Driver-Hochstufung", newPrice: 4_000), item: withBenefit).kSingle()
        XCTAssertEqual(1_100, result.monthlySavingsCents) // 612 € a year = 51 € a month, minus 40 €
        XCTAssertTrue(result.summary.kContains("Entfällt beim Wechsel"))
    }

    func test_denied_benefits_are_none() throws {
        XCTAssertFalse(IndividualTariff.hasNonTransferableBenefits(car.copy { c in c.tariffDetails = "Sondereinstufung oder Rabatt nur bei diesem Versicherer: keine" }))
        XCTAssertFalse(IndividualTariff.hasNonTransferableBenefits(car.copy { c in c.tariffDetails = "SF 4, 55 %" }))
    }

    func test_confirmed_best_tariff_is_respected_for_a_year() throws {
        let confirmed = car.copy { c in c.tariffDetails = "SF 4"; c.bestTariffConfirmedAt = now }
        XCTAssertTrue(accepted(f: finding(title: car.title, savings: 3_000, individual: true, lost: "x", newPrice: 2_000), item: confirmed).isEmpty)
        XCTAssertTrue(IndividualTariff.openQuestions(confirmed, now: now).isEmpty)
        let nextYear = now + 366 * 24 * 60 * 60 * 1000
        XCTAssertFalse(IndividualTariff.isConfirmedBest(confirmed, now: nextYear))
    }

    func test_general_market_prices_and_impossible_savings_are_no_finding() throws {
        XCTAssertTrue(accepted(f: finding(title: phone.title, savings: 100, individual: false), item: phone).isEmpty)
        XCTAssertEqual(100, accepted(f: finding(title: phone.title, savings: 100), item: phone).kSingle().monthlySavingsCents)
        XCTAssertTrue( accepted(f: finding(title: phone.title, savings: 100, individual: true, lost: "", newPrice: 600), item: phone).isEmpty, "more expensive")
        XCTAssertTrue( accepted(f: finding(title: "Gibt es nicht", savings: 100), item: phone).isEmpty, "unknown contract")
    }

    func test_individual_tariff_survives_a_backup() throws {
        let item = car.copy { c in c.tariffDetails = "SF 4\n9.000 km"; c.switchDisadvantages = "Hochstufung"; c.bestTariffConfirmedAt = now }
        let payload = FullBackupPayload(
            accounts: accounts, categories: [], budgets: [], allocations: [],
            fixedItems: [item], transactions: [], rules: [], monthlySavings: [],
            savingsGoals: [], insuranceChecks: [], lifeProfile: nil
        )
        XCTAssertEqual(item, try BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload)).fixedItems.kSingle())
    }
}
