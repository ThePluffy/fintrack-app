import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/BalanceAnchorTest.kt - expected values are the Kotlin ones.
final class BalanceAnchorTest: XCTestCase {

    lazy var tr = AccountEntity(id: 2, name: "Trade Republic", accountType: AccountType.SAVINGS_DEPOT)

    lazy var bank = AccountEntity(id: 1, name: "Commerzbank", accountType: AccountType.CHECKING)

    lazy var paypal = AccountEntity(id: 3, name: "PayPal", accountType: AccountType.WALLET)

    lazy var trCsvHeader =
        "\"datetime\",\"date\",\"account_type\",\"category\",\"type\",\"asset_class\",\"name\",\"symbol\",\"shares\",\"price\",\"amount\",\"fee\",\"tax\",\"currency\",\"original_amount\",\"original_currency\",\"fx_rate\",\"description\",\"transaction_id\",\"counterparty_name\",\"counterparty_iban\",\"payment_reference\",\"mcc_code\""

    func trCardRow(date: String, time: String, amount: String, name: String, id: String) -> String {
        "\"\(date)T\(time).000000Z\",\"\(date)\",\"DEFAULT\",\"CASH\",\"CARD_TRANSACTION\",\"\",\"\(name)\",\"\",\"\",\"\",\"\(amount)\",\"\",\"\",\"EUR\",\"\",\"\",\"\",\"\",\"\(id)\",\"\",\"\",\"\",\"5814\""
    }

    func tx(id: Int, account: AccountEntity, dateKey: Int, cents: Int, type: String = TransactionType.EXPENSE, merchant: String = "Shop", purpose: String? = nil, hash: String?? = nil, createdAt: Int? = nil, transferAccountId: Int? = nil) -> TransactionEntity {
        let purpose = purpose ?? merchant
        let hash = hash ?? "h\(id)"
        let createdAt = createdAt ?? 1_000 * id
        return TransactionEntity(
        id: id,
        merchantName: merchant,
        rawPurpose: purpose,
        amountCents: cents,
        type: type,
        yearMonth: DateUtils.formatYearMonthKey(dateKey / 10000, dateKey / 100 % 100),
        dayOfMonth: dateKey % 100,
        dateKey: dateKey,
        accountId: account.id,
        externalHash: hash,
        transferAccountId: transferAccountId,
        createdAt: createdAt
    )
    }

    func livePush(id: Int, dateKey: Int, cents: Int, merchant: String, createdAt: Int? = nil) -> TransactionEntity {
        let createdAt = createdAt ?? 1_000 * id
        return tx(
        id: id,
        account: tr,
        dateKey: dateKey,
        cents: cents,
        merchant: merchant,
        purpose: "\(merchant) · \(merchant) · \(cents / 100),\("%02d".kFormat(cents % 100)) € bei \(merchant) ausgegeben · card_transaction",
        hash: "tr_notif_live\(id)",
        createdAt: createdAt
    )
    }

    // --- Push notification + CSV ---
    func test_tr_csv_rows_confirm_push_bookings_with_other_shop_names_and_keep_the_date_of_purchase() throws {
        let bakery = livePush(id: 1, dateKey: 20261204, cents: 1_450, merchant: "Sonnenbäck Die Backmanufaktur")
        let dhl = livePush(id: 2, dateKey: 20261205, cents: 95, merchant: "DHL")
        let csv = [
            trCsvHeader,
            trCardRow(date: "2026-12-05", time: "14:40:00", amount: "-14.500000", name: "Sonnenbaeck Backmanufaktur", id: "tx-a"),
            trCardRow(date: "2026-12-06", time: "11:05:00", amount: "-0.950000", name: "DHL*AB12CD34EF56", id: "tx-b"),
            trCardRow(date: "2026-12-06", time: "12:02:00", amount: "-4.040000", name: "ALDI SUED", id: "tx-c")
        ].joinToString("\n")

        let result = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: tr,
            allAccounts: [tr],
            categories: [],
            rules: [],
            existingTransactions: [bakery, dhl],
            existingHashes: Set([bakery.externalHash!, dhl.externalHash!])
        )

        let byAmount = result.items.associateBy { it in it.amountCents }
        XCTAssertTrue(byAmount.kGetValue(1_450).isDuplicate)
        XCTAssertEqual(bakery.id, byAmount.kGetValue(1_450).upgradesLiveTxId)
        XCTAssertTrue(byAmount.kGetValue(95).isDuplicate)
        XCTAssertEqual(dhl.id, byAmount.kGetValue(95).upgradesLiveTxId)
        XCTAssertFalse( byAmount.kGetValue(404).isDuplicate, "Aldi has no push booking and is new")
    }

    func test_two_equal_amounts_are_matched_to_the_push_of_the_right_day() throws {
        let first = livePush(id: 1, dateKey: 20261203, cents: 480, merchant: "BackWerk")
        let second = livePush(id: 2, dateKey: 20261204, cents: 480, merchant: "BackWerk")
        let csv = [
            trCsvHeader,
            trCardRow(date: "2026-12-04", time: "08:00:00", amount: "-4.800000", name: "BackWerk Musterstadt HBF 85", id: "tx-1"),
            trCardRow(date: "2026-12-05", time: "08:00:00", amount: "-4.800000", name: "BackWerk Musterstadt HBF 85", id: "tx-2")
        ].joinToString("\n")
        let result = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: tr,
            allAccounts: [tr],
            categories: [],
            rules: [],
            existingTransactions: [first, second],
            existingHashes: []
        )
        XCTAssertEqual([first.id, second.id], result.items.sortedByKey { it in it.dateKey }.map { it in it.upgradesLiveTxId })
    }

    func test_stored_push_and_csv_duplicates_are_merged_with_the_date_of_purchase() throws {
        let bakery = livePush(id: 1, dateKey: 20261204, cents: 1_450, merchant: "Sonnenbäck Die Backmanufaktur")
        let dhl = livePush(id: 2, dateKey: 20261205, cents: 95, merchant: "DHL")
        let bakeryCsv = tx(id: 10, account: tr, dateKey: 20261205, cents: 1_450, merchant: "Sonnenbaeck Backmanufaktur", purpose: "Sonnenbaeck Backmanufaktur · CARD_TRANSACTION")
        let dhlCsv = tx(id: 11, account: tr, dateKey: 20261206, cents: 95, merchant: "Ab12cd34ef56", purpose: "DHL*AB12CD34EF56 · CARD_TRANSACTION")
        let zalando = tx(id: 12, account: tr, dateKey: 20261204, cents: 1_299, merchant: "Zalando", purpose: "ZALANDO OUTLET · CARD_TRANSACTION")

        let merges = CsvLiveCaptureMatching.findStoredLiveCaptureDuplicates([bakery, dhl, bakeryCsv, dhlCsv, zalando])

        XCTAssertEqual(Set([10, 11]), merges.map { it in it.bankRow.id }.kToSet())
        merges.forEach { merge in
            XCTAssertEqual(merge.live.dateKey, merge.merged.dateKey)
            XCTAssertEqual(merge.bankRow.externalHash, merge.merged.externalHash)
        }
        // A booking that another one refers to is left alone
        XCTAssertTrue(CsvLiveCaptureMatching.findStoredLiveCaptureDuplicates([bakery, bakeryCsv], referencedIds: Set([10])).isEmpty)
    }

    // --- PayPal top-ups and payouts ---
    func test_paypal_top_up_and_payout_without_text_become_transfers_and_stop_counting_twice() throws {
        let topUpBank = tx(id: 1, account: bank, dateKey: 20261119, cents: 1_000, type: TransactionType.TRANSFER, merchant: "PayPal",
            purpose: "PayPal Europe · 1054553154049/ADD TO BALANCE", transferAccountId: paypal.id)
        let topUpPaypal = tx(id: 2, account: paypal, dateKey: 20261118, cents: 1_000, type: TransactionType.INCOME, merchant: "Buchung (ohne Händler)", purpose: "")
        let payoutPaypal = tx(id: 3, account: paypal, dateKey: 20261206, cents: 2_504, merchant: "Buchung (ohne Händler)", purpose: "")
        let payoutBank = tx(id: 4, account: bank, dateKey: 20261207, cents: 2_504, type: TransactionType.INCOME, merchant: "PayPal",
            purpose: "PAYPAL · INSTANT TRANSFER PAYPAL INSTANT TRANSFER")
        let friend = tx(id: 5, account: paypal, dateKey: 20261205, cents: 2_100, type: TransactionType.INCOME, merchant: "Lena", purpose: "Lena")
        let all = [topUpBank, topUpPaypal, payoutPaypal, payoutBank, friend]
        let accounts = [bank, paypal]

        let before = AccountBalanceCalculations.computeAccountBalances(accounts, all, todayKey: 20261210).kAssociate { it in ( it.account.id ,  it.balanceCents )}
        XCTAssertEqual( 1_000 + 1_000 + 2_100 - 2_504, before[paypal.id], "top-up counted twice before")

        let movements = PayPalTransferMatcher.findBankMovements(accounts, all)
        XCTAssertEqual(2, movements.count)
        let fixed = movements.flatMap { it in PayPalTransferMatcher.toTransfer(it) }.associateBy { it in it.id }
        let after = all.map { it in fixed[it.id] ?? it }

        let payoutSide = after.kSingle { it in it.id == 3 }
        XCTAssertEqual(TransactionType.TRANSFER, payoutSide.type)
        XCTAssertEqual(bank.id, payoutSide.transferAccountId)
        XCTAssertTrue(after.kSingle { it in it.id == 2 }.isTransferCounterpart)
        XCTAssertTrue(after.kSingle { it in it.id == 4 }.isTransferCounterpart)

        let balances = AccountBalanceCalculations.computeAccountBalances(accounts, after, todayKey: 20261210).kAssociate { it in ( it.account.id ,  it.balanceCents )}
        XCTAssertEqual(1_000 + 2_100 - 2_504, balances[paypal.id])
        XCTAssertEqual(-1_000 + 2_504, balances[bank.id])
        XCTAssertTrue( PayPalTransferMatcher.findBankMovements(accounts, after).isEmpty, "nothing left to match")
    }

    // --- Balance anchor ---
    func test_anchored_balance_adds_only_bookings_after_it() throws {
        let anchorMillis = 50_000
        let account = tr.copy { c in c.initialBalanceCents = 999_999; c.balanceAnchorCents = 100_00; c.balanceAnchorDateKey = 20261206; c.balanceAnchorMillis = anchorMillis; c.balanceAnchorSource = BalanceAnchorSource.MANUAL }
        let old = tx(id: 1, account: tr, dateKey: 20261205, cents: 5_00, createdAt: 1_000)
        let pushSameDayLater = tx(id: 2, account: tr, dateKey: 20261206, cents: 3_00, createdAt: 60_000)
        let oldImportedLater = tx(id: 3, account: tr, dateKey: 20261101, cents: 7_00, createdAt: 70_000)
        let incomingTransfer = tx(id: 4, account: bank, dateKey: 20261206, cents: 20_00, type: TransactionType.TRANSFER, createdAt: 80_000, transferAccountId: tr.id)
        let incomingKnownBefore = tx(id: 5, account: bank, dateKey: 20261207, cents: 11_00, type: TransactionType.TRANSFER, createdAt: 2_000, transferAccountId: tr.id)
        let all = [old, pushSameDayLater, oldImportedLater, incomingTransfer, incomingKnownBefore]

        let balance = AccountBalanceCalculations.computeAccountBalances([account, bank], all, todayKey: 20261210).kFirst { it in it.account.id == tr.id }
        XCTAssertEqual(100_00 - 3_00 + 20_00, balance.balanceCents)

        let since = AccountBalanceCalculations.bookingsSinceAnchor(accountId: tr.id, anchorDateKey: 20261206, anchorMillis: anchorMillis, anchorSource: BalanceAnchorSource.MANUAL, transactions: all, todayKey: 20261210)
        XCTAssertEqual(2, since.count)
        XCTAssertEqual(-3_00 + 20_00, since.sumCents)
    }

    func test_bank_balance_is_the_balance_when_it_was_read_even_with_an_old_reference_date_or_future_booking_dates() throws {
        let account = bank.copy { c in c.balanceAnchorCents = 707_21; c.balanceAnchorDateKey = 20261201; c.balanceAnchorMillis = 100_000; c.balanceAnchorSource = BalanceAnchorSource.BANK_SYNC }
        // Booked by the bank on 05.12. with the date 07.12. – already part of the balance
        let bookedWithFutureDate = tx(id: 1, account: bank, dateKey: 20261207, cents: 25_12, type: TransactionType.TRANSFER, createdAt: 90_000, transferAccountId: paypal.id)
        let beforeRead = tx(id: 2, account: bank, dateKey: 20261203, cents: 10_00, createdAt: 95_000)
        let afterRead = tx(id: 3, account: bank, dateKey: 20261206, cents: 4_00, createdAt: 110_000)
        let balance = AccountBalanceCalculations.computeAccountBalances(
            [account, paypal], [bookedWithFutureDate, beforeRead, afterRead], todayKey: 20261206
        ).kSingle { it in it.account.id == bank.id }
        XCTAssertEqual(707_21 - 4_00, balance.balanceCents)
    }

    func test_statement_balance_counts_pushes_dated_after_the_last_row_even_if_stored_before_the_import() throws {
        let account = paypal.copy { c in c.balanceAnchorCents = 0; c.balanceAnchorDateKey = 20261205; c.balanceAnchorMillis = 100_000; c.balanceAnchorSource = BalanceAnchorSource.CSV }
        let inStatement = tx(id: 1, account: paypal, dateKey: 20261205, cents: 4_00, createdAt: 90_000)
        let afterStatement = tx(id: 2, account: paypal, dateKey: 20261206, cents: 2_50, createdAt: 95_000)
        let balance = AccountBalanceCalculations.computeAccountBalances([account], [inStatement, afterStatement], todayKey: 20261210).kSingle()
        XCTAssertEqual(-2_50, balance.balanceCents)
    }

    func test_csv_balance_column_gives_the_balance_after_the_latest_row_in_either_sort_order() throws {
        let ascending = #"""
        Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Guthaben;Transaktionscode
        03.12.2026;10:00:00;Shop;Zahlung;Abgeschlossen;EUR;-25,12;0,00;T1
        05.12.2026;09:00:00;Lena;Zahlung;Abgeschlossen;EUR;21,00;21,00;T2
        05.12.2026;18:00:00;Paul;Zahlung;Abgeschlossen;EUR;4,04;25,04;T3
        05.12.2026;18:00:00;Shop US;Zahlung;Abgeschlossen;USD;-3,00;-3,00;T4
        """#
        let parsed = CsvBankImporter.parseCsv(csvContent: ascending, targetAccount: paypal, allAccounts: [paypal], categories: [], rules: [], existingTransactions: [], existingHashes: [])
        XCTAssertEqual(2_504, parsed.statementBalance?.cents)
        XCTAssertEqual(20261205, parsed.statementBalance?.dateKey)

        let descending = ascending.kLines().kLet { it in [it.kFirst()] + it.kDrop(1).kReversed() }.joinToString("\n")
        let parsedDesc = CsvBankImporter.parseCsv(csvContent: descending, targetAccount: paypal, allAccounts: [paypal], categories: [], rules: [], existingTransactions: [], existingHashes: [])
        XCTAssertEqual(2_504, parsedDesc.statementBalance?.cents)

        let noBalance = "Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag;Währung\n05.12.2026;05.12.2026;Lastschrift;REWE;-3,10;EUR"
        XCTAssertNil(CsvBankImporter.parseCsv(csvContent: noBalance, targetAccount: bank, allAccounts: [bank], categories: [], rules: [], existingTransactions: [], existingHashes: []).statementBalance)
    }

    // --- Storage ---
    func test_balance_anchor_survives_a_backup_roundtrip() throws {
        let anchored = tr.copy { c in c.balanceAnchorCents = -1_234; c.balanceAnchorDateKey = 20261206; c.balanceAnchorMillis = 42; c.balanceAnchorSource = BalanceAnchorSource.BANK_SYNC }
        let payload = FullBackupPayload(
            accounts: [anchored, bank],
            categories: [], budgets: [], allocations: [], fixedItems: [],
            transactions: [], rules: [], monthlySavings: [], savingsGoals: [],
            insuranceChecks: [], lifeProfile: nil
        )
        let restored = try BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload)).accounts
        XCTAssertEqual(anchored, restored.kSingle { it in it.id == tr.id })
        XCTAssertNil(restored.kSingle { it in it.id == bank.id }.balanceAnchorCents)
    }

    func test_typed_balance_in_the_account_dialog_formula_stays_independent_of_later_imports() throws {
        let account = bank.copy { c in c.balanceAnchorCents = 500_00; c.balanceAnchorDateKey = 20261206; c.balanceAnchorMillis = 10_000; c.balanceAnchorSource = BalanceAnchorSource.MANUAL }
        let backfilled = tx(id: 1, account: bank, dateKey: 20260115, cents: 80_00, createdAt: 20_000)
        let balance = AccountBalanceCalculations.computeAccountBalances([account], [backfilled], todayKey: 20261210).kSingle()
        XCTAssertEqual(500_00, balance.balanceCents)
        XCTAssertNotNil(account.balanceAnchorCents)
    }
}
