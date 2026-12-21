import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/FinanceEngineUnitTest.kt - expected values are the Kotlin ones.
final class FinanceEngineUnitTest: XCTestCase {

    func test_merchant_name_extractor_strips_verbose_bank_and_paypal_text() throws {
        let clean1 = MerchantNameExtractor.extractCleanName("PP.8123.PP . DEICHMANN SAGT DANKE 12.03.2026 Mandatsreferenz 9912")
        let clean2 = MerchantNameExtractor.extractCleanName("SEPA-Lastschrift REWE MARKT 55123 DE EREF+12345")
        XCTAssertEqual("Deichmann", clean1)
        XCTAssertEqual("REWE", clean2)
    }

    func test_commerzbank_csv_bookings_parse_as_normal_expenses_and_affect_balance_and_budget() throws {
        let commerzbank = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)
        let paypal = AccountEntity(id: 2, name: "PayPal", initialBalanceCents: 0)
        let shopping = CategoryEntity(id: 10, name: "Shopping", iconKey: "shopping", colorHex: "#857AF5")
        let budget = BudgetEntity(id: 1, name: "Shopping", categoryId: 10, limitCents: 20_000, period: BudgetPeriod.MONTHLY)

        let csv = #"""
        Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
        14.03.2026;14.03.2026;Lastschrift;PayPal (Europe) S.a.r.l. et Cie, S.C.A. PP.9123.PP;-49,90
        15.03.2026;15.03.2026;Kartenzahlung;ZALANDO SE BERLIN;-50,00
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: commerzbank,
            allAccounts: [commerzbank, paypal],
            categories: [shopping],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        XCTAssertEqual(2, parsed.items.count)
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[0].type)
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[1].type)

        let entities = parsed.items.map { it in CsvPreviewEditing.toTransactionEntity(it) }
        let balances = AccountBalanceCalculations.computeAccountBalances([commerzbank, paypal], entities)
        XCTAssertEqual(100_000 - 4_990 - 5_000, balances.kFirst { it in it.account.id == 1 }.balanceCents)

        let progress = BudgetCalculations.computeBudgetProgressList(
            budgets: [budget],
            categories: [shopping],
            transactions: entities,
            allocations: [],
            selectedYearMonth: "2026-03"
        ).kFirst()
        XCTAssertEqual(5_000, progress.netSpentCents)
    }

    func test_paypal_csv_duplicate_detection_skips_overlapping_exports_and_pending_rows() throws {
        let paypal = AccountEntity(id: 2, name: "PayPal", initialBalanceCents: 0)
        let shopping = CategoryEntity(id: 10, name: "Shopping", iconKey: "shopping", colorHex: "#857AF5")

        let csv = #"""
        Datum;Name;Typ;Status;Brutto;Transaktionscode
        14.03.2026;Deichmann SE;Express-Checkout-Zahlung;Abgeschlossen;-49,90;TX123456
        14.03.2026;Deichmann SE;Express-Checkout-Zahlung;Abgeschlossen;-49,90;TX123456
        14.03.2026;Deichmann SE;Autorisierung;Ausstehend;-49,90;TX999999
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: paypal,
            allAccounts: [paypal],
            categories: [shopping],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        // Pending authorization row skipped; second identical TX123456 flagged as duplicate
        XCTAssertEqual(2, parsed.items.count)
        XCTAssertFalse(parsed.items[0].isDuplicate)
        XCTAssertTrue(parsed.items[1].isDuplicate)
        XCTAssertEqual(1, parsed.skippedDuplicatesCount)
    }

    func test_refund_is_automatically_subtracted_from_matching_budget() throws {
        let shopping = CategoryEntity(id: 10, name: "Shopping", iconKey: "shopping", colorHex: "#857AF5")
        let budget = BudgetEntity(id: 1, name: "Shopping", categoryId: 10, limitCents: 20_000, period: BudgetPeriod.MONTHLY)

        let txs = [
            TransactionEntity(
                id: 1, merchantName: "Zalando", amountCents: 10_000,
                type: TransactionType.EXPENSE, yearMonth: "2026-03", dayOfMonth: 10, dateKey: 20260310,
                accountId: 1, categoryId: 10
            ),
            TransactionEntity(
                id: 2, merchantName: "Zalando", amountCents: 4_000,
                type: TransactionType.REFUND, yearMonth: "2026-03", dayOfMonth: 15, dateKey: 20260315,
                accountId: 1, categoryId: 10
            )
        ]

        let progress = BudgetCalculations.computeBudgetProgressList(
            budgets: [budget],
            categories: [shopping],
            transactions: txs,
            allocations: [],
            selectedYearMonth: "2026-03"
        ).kFirst()

        XCTAssertEqual(10_000, progress.spentCents)
        XCTAssertEqual(4_000, progress.refundedCents)
        XCTAssertEqual(6_000, progress.netSpentCents)
        XCTAssertEqual(30, progress.percentInt)
    }

    func test_annual_spread_without_fixposten_and_custom_range_spread_calculate_monthly_slices() throws {
        let vacation = TransactionEntity(
            merchantName: "Urlaub Spanien", amountCents: 120_000,
            type: TransactionType.EXPENSE, yearMonth: "2026-03", dayOfMonth: 1, dateKey: 20260301,
            accountId: 1, categoryId: 5,
            fixedItemId: nil,
            allocationMode: ExpenseAllocationMode.ANNUAL_SPREAD,
            spreadStartYearMonth: "2026-03",
            spreadMonthsCount: 12
        )
        let semesterTicket = TransactionEntity(
            merchantName: "Semesterticket", amountCents: 30_000,
            type: TransactionType.EXPENSE, yearMonth: "2026-03", dayOfMonth: 1, dateKey: 20260301,
            accountId: 1, categoryId: 6,
            allocationMode: ExpenseAllocationMode.CUSTOM_RANGE,
            spreadStartYearMonth: "2026-03",
            spreadMonthsCount: 3
        )

        XCTAssertEqual(10_000, BookingImpactCalculations.expenseImpactForMonth(vacation, "2026-03"))
        XCTAssertEqual(10_000, BookingImpactCalculations.expenseImpactForMonth(vacation, "2026-08"))
        XCTAssertEqual(0, BookingImpactCalculations.expenseImpactForMonth(vacation, "2027-03"))

        XCTAssertEqual(10_000, BookingImpactCalculations.expenseImpactForMonth(semesterTicket, "2026-03"))
        XCTAssertEqual(10_000, BookingImpactCalculations.expenseImpactForMonth(semesterTicket, "2026-05"))
        XCTAssertEqual(0, BookingImpactCalculations.expenseImpactForMonth(semesterTicket, "2026-06"))
    }

    func test_protected_monthly_savings_do_not_flow_into_free_year_money_and_partial_allocations_transfer_cleanly() throws {
        let income = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 200_000)
        let rent = FixedItemEntity(id: 2, title: "Miete", type: FixedItemType.EXPENSE, amountCents: 80_000)
        let expense = TransactionEntity(
            id: 1, merchantName: "REWE", amountCents: 20_000,
            type: TransactionType.EXPENSE, yearMonth: "2025-01", dayOfMonth: 10, dateKey: 20250110,
            accountId: 1, categoryId: 1
        )
        let bonusAnnual = TransactionEntity(
            id: 2, merchantName: "Steuererstattung", amountCents: 50_000,
            type: TransactionType.INCOME, yearMonth: "2025-01", dayOfMonth: 20, dateKey: 20250120,
            accountId: 1, categoryId: 2, incomeAllocationScope: IncomeAllocationScope.ANNUAL
        )
        // Month net = 2000 - 800 - 200 = 1000 EUR; User protects 400 EUR as savings -> 600 EUR left + 500 EUR annual bonus = 1100 EUR
        let saved = [MonthlySavingsEntity(yearMonth: "2025-01", savedCents: 40_000)]
        // User allocates 300 EUR of free year money to a budget -> 800 EUR free year money left
        let allocations = [BudgetAllocationEntity( year: 2025, targetYearMonth: "2025-01", budgetId: 1, amountCents: 30_000)]

        let freeYear = AnnualPoolCalculations.computeFreeYearMoneyCents(
            year: 2025,
            fixedItems: [income, rent],
            transactions: [expense, bonusAnnual],
            monthlySavings: saved,
            allocations: allocations
        )
        XCTAssertEqual(80_000, freeYear)
    }

    func test_what_if_planner_divides_shared_costs_and_detects_deficit() throws {
        let items = [
            PlannerItem(id: "1", title: "BAföG", amountCents: 90_000, isIncome: true),
            PlannerItem(id: "2", title: "Miete", amountCents: 120_000, divisor: 2), // 600 EUR
            PlannerItem(id: "3", title: "Internet", amountCents: 4_000, divisor: 2), // 20 EUR
            PlannerItem(id: "4", title: "Lebensmittel", amountCents: 35_000, isBudget: true)
        ]
        let result = PlannerCalculations.computePlannerResult(items)
        XCTAssertEqual(90_000, result.totalIncomeCents)
        XCTAssertEqual(62_000, result.totalFixedExpensesCents)
        XCTAssertEqual(35_000, result.totalBudgetsCents)
        XCTAssertEqual(-7_000, result.netBalanceCents)
        XCTAssertTrue(result.isInDeficit)
        XCTAssertTrue(result.recommendations.isNotEmpty)
    }

    func test_commerzbank_csv_with_metadata_preamble_multiline_quoted_text_and_trailing_minus_parses_cleanly() throws {
        let commerzbank = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)
        let food = CategoryEntity(id: 1, name: "Lebensmittel", iconKey: "shopping_cart", colorHex: "#34D3C5")

        let csv = #"""
        "Kontonummer";"DE1234567890"
        "Zeitraum";"01.03.2026 - 31.03.2026"

        "Buchungstag";"Wertstellung";"Umsatzart";"Buchungstext";"Betrag";"Währung"
        "18.03.2026";"18.03.2026";"Lastschrift";"REWE MARKT 55123
        EREF+998877
        KREF+112233";"42,50-";"EUR"
        "19.03.2026";"19.03.2026";"Gutschrift";"ARBEITGEBER GMBH
        GEHALT MAERZ";"2.450,00";"EUR"
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: commerzbank,
            allAccounts: [commerzbank],
            categories: [food],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        XCTAssertEqual(2, parsed.items.count)
        XCTAssertEqual(4_250, parsed.items[0].amountCents)
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[0].type)
        XCTAssertEqual("2026-03", parsed.items[0].yearMonth)
        XCTAssertEqual(245_000, parsed.items[1].amountCents)
        XCTAssertEqual(TransactionType.INCOME, parsed.items[1].type)
    }

    func test_paypal_repeated_incoming_transfers_from_same_person_auto_categorize_to_Freizeit_and_offset_budget() throws {
        let paypal = AccountEntity(id: 2, name: "PayPal", initialBalanceCents: 0)
        let freizeit = CategoryEntity(id: 5, name: "Freizeit & Sport", iconKey: "sports", colorHex: "#857AF5")
        let budget = BudgetEntity(id: 1, name: "Freizeit", categoryId: 5, limitCents: 15_000, period: BudgetPeriod.MONTHLY)

        let csv = #"""
        Datum;Name;Typ;Status;Brutto;Transaktionscode
        10.03.2026;Max Mustermann;Zahlung erhalten;Abgeschlossen;15,00;PP001
        14.03.2026;Max Mustermann;Zahlung erhalten;Abgeschlossen;20,00;PP002
        15.03.2026;Einmalig Person;Zahlung erhalten;Abgeschlossen;10,00;PP003
        20.03.2026;Max Mustermann;Zahlung erhalten;Abgeschlossen;5,00;PP004
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: paypal,
            allAccounts: [paypal],
            categories: [freizeit],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        XCTAssertEqual(4, parsed.items.count)
        // Max Mustermann appears 3 times (PAYPAL_REPEAT_SENDER_MIN) -> Freizeit & Sport as a guess, still to review
        XCTAssertEqual(5, parsed.items[0].categoryId)
        XCTAssertTrue(parsed.items[0].needsCategoryReview)
        XCTAssertEqual(5, parsed.items[1].categoryId)
        XCTAssertEqual(5, parsed.items[3].categoryId)
        // Einmalig Person appears only 1 time -> stays uncategorized
        XCTAssertTrue(parsed.items[2].categoryId == nil)

        // Check that incoming Freizeit repayments offset Freizeit spending
        let kinoExpense = TransactionEntity(
            id: 99, merchantName: "Cinestar", amountCents: 6_000,
            type: TransactionType.EXPENSE, yearMonth: "2026-03", dayOfMonth: 9, dateKey: 20260309,
            accountId: 2, categoryId: 5
        )
        let allTxs = [kinoExpense] + parsed.items.map { it in CsvPreviewEditing.toTransactionEntity(it) }
        let progress = BudgetCalculations.computeBudgetProgressList(
            budgets: [budget],
            categories: [freizeit],
            transactions: allTxs,
            allocations: [],
            selectedYearMonth: "2026-03"
        ).kFirst()
        XCTAssertEqual(6_000, progress.spentCents)
        XCTAssertEqual(4_000, progress.refundedCents)
        XCTAssertEqual(2_000, progress.netSpentCents)
    }

    func test_manual_rounded_euro_booking_is_automatically_matched_for_reconciliation_during_csv_import() throws {
        let commerzbank = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)
        let food = CategoryEntity(id: 1, name: "Lebensmittel", iconKey: "shopping_cart", colorHex: "#34D3C5")
        let manualRewe = TransactionEntity(
            id: 42,
            merchantName: "REWE",
            amountCents: 2_000, // User entered 20 € rounded without cents
            type: TransactionType.EXPENSE,
            yearMonth: "2026-03",
            dayOfMonth: 17,
            dateKey: 20260317,
            accountId: 1,
            categoryId: 1,
            externalHash: nil,
            isAutoGeneratedFixed: false
        )

        let csv = #"""
        Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
        18.03.2026;18.03.2026;Lastschrift;REWE MARKT 55123 DE;-19,87
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: commerzbank,
            allAccounts: [commerzbank],
            categories: [food],
            rules: [],
            existingTransactions: [manualRewe],
            existingHashes: []
        )

        XCTAssertEqual(1, parsed.items.count)
        XCTAssertEqual(1, parsed.reconciledManualCount)
        XCTAssertEqual(42, parsed.items[0].reconcileTargetTxId)
        XCTAssertEqual(2_000, parsed.items[0].reconcilePreviousAmountCents)
        XCTAssertEqual(1_987, parsed.items[0].amountCents)
        XCTAssertEqual(1, parsed.items[0].categoryId)
        XCTAssertFalse(parsed.items[0].needsCategoryReview)
    }

    func test_trade_republic_interest_payout_is_categorized_as_Zinsen_income_and_not_Trade_Republic() throws {
        let tr = AccountEntity(id: 3, name: "Trade Republic", initialBalanceCents: 500_000)
        let zinsenCat = CategoryEntity(
            id: 20,
            name: "Zinsen",
            iconKey: "trending_up",
            colorHex: "#10B981",
            isIncome: true
        )

        let csv = #"""
        Datum;Typ;Beschreibung;Betrag
        01.03.2026;Zinsen;Trade Republic Zinszahlung Februar;14,28
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: tr,
            allAccounts: [tr],
            categories: [zinsenCat],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        XCTAssertEqual(1, parsed.items.count)
        let item = parsed.items[0]
        XCTAssertEqual("Zinsen", item.merchantName)
        XCTAssertEqual(TransactionType.INCOME, item.type)
        XCTAssertEqual(20, item.categoryId)
        XCTAssertEqual(1_428, item.amountCents)
        XCTAssertFalse(item.needsCategoryReview)
    }

    func test_csv_import_classifies_bookings_cleanly_as_expense_or_income() throws {
        let commerzbank = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)
        let tr = AccountEntity(id: 3, name: "Trade Republic", initialBalanceCents: 200_000)
        let food = CategoryEntity(id: 1, name: "Lebensmittel", iconKey: "shopping_cart", colorHex: "#34D3C5")

        let csv = #"""
        Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
        10.03.2026;10.03.2026;Überweisung;Erika Muster Umbuchung;-250,00
        11.03.2026;11.03.2026;Gutschrift;Max Beispiel;120,00
        12.03.2026;12.03.2026;Lastschrift;REWE MARKT 55123;-32,40
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: commerzbank,
            allAccounts: [commerzbank, tr],
            categories: [food],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        XCTAssertEqual(3, parsed.items.count)
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[0].type)
        XCTAssertEqual(TransactionType.INCOME, parsed.items[1].type)
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[2].type)
    }

    func test_date_utils_strictly_uses_Europe_Berlin_timezone_and_calculates_date_key_gaps() throws {
        XCTAssertEqual("Europe/Berlin", DateUtils.berlinTimeZone.id)
        XCTAssertEqual(1, DateUtils.daysBetweenDateKeys(20260317, 20260318))
        XCTAssertEqual(3, DateUtils.daysBetweenDateKeys(20260227, 20260302))
    }

    func test_applyCategoryToMerchant_updates_all_matching_non_duplicate_bookings_immediately() throws {
        let commerzbank = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)
        let paypal = AccountEntity(id: 2, name: "PayPal", initialBalanceCents: 0)
        let food = CategoryEntity(id: 1, name: "Lebensmittel", iconKey: "shopping_cart", colorHex: "#34D3C5")
        let shopping = CategoryEntity(id: 2, name: "Shopping", iconKey: "shopping", colorHex: "#857AF5")

        let csv = #"""
        Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
        01.03.2026;01.03.2026;Kartenzahlung;Kaffeerösterei Nord GmbH;-4,50
        05.03.2026;05.03.2026;Kartenzahlung;Kaffeerösterei Nord GmbH;-8,20
        09.03.2026;09.03.2026;Kartenzahlung;Kaffeerösterei Nord GmbH;-6,00
        10.03.2026;10.03.2026;Kartenzahlung;Buchladen Mitte;-19,99
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: commerzbank,
            allAccounts: [commerzbank, paypal],
            categories: [food, shopping],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )
        XCTAssertEqual(4, parsed.items.count)

        let firstCoffeeId = parsed.items[0].id
        let (updated, count) = CsvPreviewEditing.applyCategoryToMerchant(parsed.items, firstCoffeeId, food.id)

        XCTAssertEqual(3, count)
        // All 3 bookings of the same merchant now have categoryId == food.id and needsCategoryReview == false
        XCTAssertEqual(food.id, updated[0].categoryId)
        XCTAssertEqual(food.id, updated[1].categoryId)
        XCTAssertEqual(food.id, updated[2].categoryId)
        XCTAssertFalse(updated[0].needsCategoryReview)
        XCTAssertFalse(updated[1].needsCategoryReview)
        XCTAssertFalse(updated[2].needsCategoryReview)
        // Other merchant remains untouched
        XCTAssertTrue(updated[3].categoryId == nil)
    }

    func test_matchesMerchantRule_matches_both_clean_merchant_name_and_raw_purpose_case_insensitively() throws {
        let rule = MerchantRuleEntity(
            id: 1,
            pattern: "deichmann",
            displayNameOverride: "Deichmann",
            categoryId: 2
        )
        XCTAssertTrue(CsvMerchantRuleMatching.matchesMerchantRule("Deichmann", "Kartenzahlung", rule))
        XCTAssertTrue(CsvMerchantRuleMatching.matchesMerchantRule("Unbekannt", "SEPA DEICHMANN SE FILIALE 42", rule))
        XCTAssertFalse(CsvMerchantRuleMatching.matchesMerchantRule("REWE", "SEPA REWE MARKT", rule))
    }

    func test_trade_republic_english_csv_extracts_merchants_parses_transfer_instant_inbound_as_income_and_isolates_generic_rows() throws {
        let tr = AccountEntity(id: 3, name: "Trade Republic", initialBalanceCents: 500_000)
        let food = CategoryEntity(id: 1, name: "Essen & Trinken", iconKey: "restaurant", colorHex: "#F59E0B")
        let zinsen = CategoryEntity(id: 2, name: "Zinsen", iconKey: "trending_up", colorHex: "#10B981", isIncome: true)

        let csv = #"""
        date;type;title;subtitle;amount
        28.01.2026;card_transaction;Unperfekthaus;Kartenzahlung;-12,50
        28.01.2026;card_transaction;Card transaction;Bäckerei Schmidt;-4,20
        28.01.2026;card_transaction;;;-2,66
        28.01.2026;card_transaction;;;-2,86
        29.01.2026;transfer_instant_inbound;;;1.000,00
        30.01.2026;card_refund;Amazon;Erstattung;39,90
        31.01.2026;interest_payout;Interest;;14,50
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: tr,
            allAccounts: [tr],
            categories: [food, zinsen],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        XCTAssertEqual(7, parsed.items.count)

        // Row 0: real merchant from title
        XCTAssertEqual("Unperfekthaus", parsed.items[0].merchantName)
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[0].type)
        XCTAssertFalse(parsed.items[0].hasGenericMerchantName)
        XCTAssertTrue(parsed.items[0].rawCsvDetails.kContains("Unperfekthaus"))

        // Row 1: generic "Card transaction" in title skipped -> real merchant picked from subtitle!
        XCTAssertEqual("Bäckerei Schmidt", parsed.items[1].merchantName)
        XCTAssertFalse(parsed.items[1].hasGenericMerchantName)

        // Rows 2 & 3: genuinely missing merchant -> friendly German label + generic flag set
        XCTAssertEqual("Kartenzahlung (ohne Händler)", parsed.items[2].merchantName)
        XCTAssertTrue(parsed.items[2].hasGenericMerchantName)
        XCTAssertTrue(parsed.items[3].hasGenericMerchantName)

        // Assigning category to row 2 must NOT blindly bulk-update unrelated generic row 3!
        let (afterCat, affectedCount) = CsvPreviewEditing.applyCategoryToMerchant(parsed.items, parsed.items[2].id, food.id)
        XCTAssertEqual(1, affectedCount)
        XCTAssertEqual(food.id, afterCat[2].categoryId)
        XCTAssertTrue(afterCat[3].categoryId == nil)

        // Row 4: transfer_instant_inbound -> regular INCOME
        XCTAssertEqual(TransactionType.INCOME, parsed.items[4].type)
        XCTAssertEqual("Einzahlung (Überweisung)", parsed.items[4].merchantName)

        // Row 5: positive Amazon booking -> automatically Refund
        XCTAssertEqual(TransactionType.REFUND, parsed.items[5].type)
        XCTAssertTrue(parsed.items[5].isRefundDetected)

        // Row 6: interest_payout -> Zinsen income
        XCTAssertEqual("Zinsen", parsed.items[6].merchantName)
        XCTAssertEqual(TransactionType.INCOME, parsed.items[6].type)
        XCTAssertEqual(zinsen.id, parsed.items[6].categoryId)

        // Interactive edit of row 2 gives it a real merchant name and clears hasGenericMerchantName
        let (edited, editCount) = CsvPreviewEditing.updatePreviewItemDetails(
            parsed.items,
            itemId: parsed.items[2].id,
            newMerchantName: "Kiosk Bahnhof",
            newType: TransactionType.EXPENSE,
            newCategoryId: food.id,
            applyToSameGroup: false
        )
        XCTAssertEqual(1, editCount)
        XCTAssertEqual("Kiosk Bahnhof", edited[2].merchantName)
        XCTAssertFalse(edited[2].hasGenericMerchantName)
        XCTAssertEqual(food.id, edited[2].categoryId)
        XCTAssertFalse(edited[2].needsCategoryReview)
    }

    func test_trade_republic_german_statement_csv_with_Zahlungseingang_and_Zahlungsausgang_parses_signs_cleanly() throws {
        let tr = AccountEntity(id: 3, name: "Trade Republic", initialBalanceCents: 0)
        let food = CategoryEntity(id: 1, name: "Lebensmittel", iconKey: "shopping_cart", colorHex: "#34D3C5")

        let csv = #"""
        Datum;Typ;Beschreibung;Zahlungseingang;Zahlungsausgang;Saldo
        28.01.2026;Kartentransaktion;REWE Markt 123;;18,45;981,55
        29.01.2026;Überweisung;Einzahlung von Girokonto;1.000,00;;1.981,55
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: tr,
            allAccounts: [tr],
            categories: [food],
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )

        XCTAssertEqual(2, parsed.items.count)
        XCTAssertEqual("REWE", parsed.items[0].merchantName)
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[0].type)
        XCTAssertEqual(1_845, parsed.items[0].amountCents)
        XCTAssertEqual(food.id, parsed.items[0].categoryId)

        XCTAssertEqual(TransactionType.INCOME, parsed.items[1].type)
        XCTAssertEqual(100_000, parsed.items[1].amountCents)
    }

    func test_annual_expense_category_does_not_reduce_monthly_available_or_trends_but_counts_in_annual_budget_and_free_year_pool() throws {
        let salary = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 300_000)
        let rent = FixedItemEntity(id: 2, title: "Miete", type: FixedItemType.EXPENSE, amountCents: 100_000)

        let foodCat = CategoryEntity(
            id: 1, name: "Lebensmittel", iconKey: "shopping_cart", colorHex: "#34D3C5",
            isIncome: false, budgetPeriod: BudgetPeriod.MONTHLY
        )
        let urlaubCat = CategoryEntity(
            id: 2, name: "Urlaub", iconKey: "flight", colorHex: "#38BDF8",
            isIncome: false, budgetPeriod: BudgetPeriod.ANNUAL
        )
        let elektronikCat = CategoryEntity(
            id: 3, name: "Elektronik", iconKey: "devices", colorHex: "#857AF5",
            isIncome: false, budgetPeriod: BudgetPeriod.ANNUAL
        )
        let categories = [foodCat, urlaubCat, elektronikCat]

        let foodBudget = BudgetEntity(
            id: 10, name: "Lebensmittel", categoryId: 1, limitCents: 40_000, period: BudgetPeriod.MONTHLY
        )
        let urlaubBudget = BudgetEntity(
            id: 11, name: "Urlaub", categoryId: 2, limitCents: 120_000, period: BudgetPeriod.ANNUAL
        )
        let budgets = [foodBudget, urlaubBudget]

        let txs = [
            // Monthly expense inside food budget: 150 EUR
            TransactionEntity(
                id: 1, merchantName: "REWE", amountCents: 15_000,
                type: TransactionType.EXPENSE, yearMonth: "2025-03", dayOfMonth: 5, dateKey: 20250305,
                accountId: 1, categoryId: 1
            ),
            // Annual expense in Urlaub (has annual budget): 600 EUR
            TransactionEntity(
                id: 2, merchantName: "Lufthansa", amountCents: 60_000,
                type: TransactionType.EXPENSE, yearMonth: "2025-03", dayOfMonth: 10, dateKey: 20250310,
                accountId: 1, categoryId: 2
            ),
            // Annual expense in Elektronik (NO annual budget yet): 200 EUR
            TransactionEntity(
                id: 3, merchantName: "MediaMarkt", amountCents: 20_000,
                type: TransactionType.EXPENSE, yearMonth: "2025-03", dayOfMonth: 12, dateKey: 20250312,
                accountId: 1, categoryId: 3
            )
        ]

        let progressList = BudgetCalculations.computeBudgetProgressList(
            budgets: budgets,
            categories: categories,
            transactions: txs,
            allocations: [],
            selectedYearMonth: "2025-03"
        )
        let urlaubProgress = progressList.kFirst { it in it.budget.id == 11 }
        XCTAssertEqual(60_000, urlaubProgress.netSpentCents)
        XCTAssertEqual(50, urlaubProgress.percentInt)

        let overview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2025-03",
            financialMonthStartDay: 1,
            fixedItems: [salary, rent],
            budgets: budgets,
            categories: categories,
            transactions: txs,
            allocations: []
        )
        // Monthly available = 3000 - 1000 (Miete) - 150 (spent from the food budget) = 1850 EUR.
        // Urlaub (600 EUR) & Elektronik (200 EUR) must NOT reduce monthly available!
        XCTAssertEqual(185_000, overview.availableCents)
        XCTAssertEqual(0, overview.unbudgetedVariableExpensesCents)
        XCTAssertEqual(80_000, overview.annualCategoryExpensesInMonthCents)

        // Monthly Trends exclude annual-category expenses (only Miete 1000 + REWE 150 = 1150 EUR)
        let trends = TrendAndForecastCalculations.computeTrends(
            selectedYearMonth: "2025-03",
            fixedItems: [salary, rent],
            transactions: txs,
            categories: categories,
            budgets: budgets
        )
        XCTAssertEqual(115_000, trends.kLast().expenseCents)

        // Annual Pool Breakdown (for 2025, only 2025-03 has transactions):
        // Month surplus (excl. annual expenses) = 3000 - 1000 - 150 = 1850 EUR
        // Annual category expenses = 600 + 200 = 800 EUR (200 EUR unbudgeted)
        // Free year money = 1850 - 800 = 1050 EUR
        let pool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
            year: 2025,
            fixedItems: [salary, rent],
            transactions: txs,
            monthlySavings: [],
            allocations: [],
            categories: categories,
            budgets: budgets
        )
        XCTAssertEqual(80_000, pool.annualCategoryExpensesCents)
        XCTAssertEqual(20_000, pool.unbudgetedAnnualExpensesCents)
        XCTAssertEqual(105_000, pool.freeYearMoneyCents)
    }

    func test_annual_income_category_flows_into_free_year_money_instead_of_monthly_income_and_csv_importer_sets_annual_scope() throws {
        let tr = AccountEntity(id: 3, name: "Trade Republic", initialBalanceCents: 500_000)
        let zinsenCat = CategoryEntity(
            id: 20, name: "Zinsen", iconKey: "trending_up", colorHex: "#10B981",
            isIncome: true, budgetPeriod: BudgetPeriod.ANNUAL
        )
        let gehaltCat = CategoryEntity(
            id: 21, name: "Einkommen", iconKey: "payments", colorHex: "#10B981",
            isIncome: true, budgetPeriod: BudgetPeriod.MONTHLY
        )
        let categories = [zinsenCat, gehaltCat]

        let csv = #"""
        Datum;Typ;Beschreibung;Betrag
        01.03.2025;Zinsen;Trade Republic Zinszahlung Februar;45,00
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: tr,
            allAccounts: [tr],
            categories: categories,
            rules: [],
            existingTransactions: [],
            existingHashes: []
        )
        let importedTx = CsvPreviewEditing.toTransactionEntity(parsed.items.kSingle(), categories: categories)
        XCTAssertEqual(IncomeAllocationScope.ANNUAL, importedTx.incomeAllocationScope)

        let salary = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 200_000)
        // Monthly income must NOT include annual-scoped Zinsen (stays 2000 EUR)
        let monthlyIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents(
            "2025-03",
            [salary],
            [importedTx],
            categories
        )
        XCTAssertEqual(200_000, monthlyIncome)

        // Annual pool includes Zinsen (+45 EUR) directly in annualScopedIncomeCents & freeYearMoneyCents
        let pool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
            year: 2025,
            fixedItems: [salary],
            transactions: [importedTx],
            monthlySavings: [],
            allocations: [],
            categories: categories,
            budgets: []
        )
        XCTAssertEqual(4_500, pool.annualScopedIncomeCents)
        XCTAssertEqual(204_500, pool.freeYearMoneyCents)
    }

    func test_backup_serializer_resolves_explicit_category_budgetPeriod_and_infers_annual_period_for_legacy_backups() throws {
        let annualBudgetCatIds = Set([4])

        // Explicit budgetPeriod values from current backups are preserved (even if overriding defaults)
        XCTAssertEqual(
            BudgetPeriod.MONTHLY,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(rawBudgetPeriod: BudgetPeriod.MONTHLY, categoryId: 2, categoryName: "Urlaub", annualBudgetCatIds: annualBudgetCatIds)
        )
        XCTAssertEqual(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(rawBudgetPeriod: BudgetPeriod.ANNUAL, categoryId: 1, categoryName: "Lebensmittel", annualBudgetCatIds: annualBudgetCatIds)
        )

        // Legacy backups without budgetPeriod infer ANNUAL for Urlaub, Zinsen, and categories linked to ANNUAL budgets
        XCTAssertEqual(
            BudgetPeriod.MONTHLY,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(rawBudgetPeriod: nil, categoryId: 1, categoryName: "Lebensmittel", annualBudgetCatIds: annualBudgetCatIds)
        )
        XCTAssertEqual(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(rawBudgetPeriod: nil, categoryId: 2, categoryName: "Urlaub", annualBudgetCatIds: annualBudgetCatIds)
        )
        XCTAssertEqual(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(rawBudgetPeriod: nil, categoryId: 3, categoryName: "Zinsen", annualBudgetCatIds: annualBudgetCatIds)
        )
        XCTAssertEqual(
            BudgetPeriod.ANNUAL,
            BackupSerializer.resolveRestoredCategoryBudgetPeriod(rawBudgetPeriod: nil, categoryId: 4, categoryName: "Elektronik", annualBudgetCatIds: annualBudgetCatIds)
        )
    }

    func test_cross_month_refund_offsets_target_purchase_month_in_budgets_overview_trends_and_ytd_while_preserving_bank_balance() throws {
        let acc = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)
        let salary = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 200_000)
        let shopping = CategoryEntity(
            id: 10, name: "Shopping", iconKey: "shopping", colorHex: "#857AF5",
            isIncome: false, budgetPeriod: BudgetPeriod.MONTHLY
        )
        let shoppingBudget = BudgetEntity(
            id: 1, name: "Shopping", categoryId: 10, limitCents: 20_000, period: BudgetPeriod.MONTHLY
        )

        let purchase = TransactionEntity(
            id: 100, merchantName: "Zalando", amountCents: 10_000,
            type: TransactionType.EXPENSE, yearMonth: "2025-02", dayOfMonth: 27, dateKey: 20250227,
            accountId: 1, categoryId: 10
        )
        let crossMonthRefund = TransactionEntity(
            id: 101, merchantName: "Zalando", amountCents: 4_000,
            type: TransactionType.REFUND, yearMonth: "2025-03", dayOfMonth: 4, dateKey: 20250304,
            accountId: 1, categoryId: 10,
            linkedRefundTxId: 100,
            refundTargetYearMonth: "2025-02"
        )
        let txs = [purchase, crossMonthRefund]

        // February budget receives the 40 EUR refund -> netSpent = 60 EUR
        let febProgress = BudgetCalculations.computeBudgetProgressList(
            budgets: [shoppingBudget],
            categories: [shopping],
            transactions: txs,
            allocations: [],
            selectedYearMonth: "2025-02"
        ).kFirst()
        XCTAssertEqual(10_000, febProgress.spentCents)
        XCTAssertEqual(4_000, febProgress.refundedCents)
        XCTAssertEqual(6_000, febProgress.netSpentCents)

        // March budget does NOT get the refund (it was attributed to February)
        let marProgress = BudgetCalculations.computeBudgetProgressList(
            budgets: [shoppingBudget],
            categories: [shopping],
            transactions: txs,
            allocations: [],
            selectedYearMonth: "2025-03"
        ).kFirst()
        XCTAssertEqual(0, marProgress.spentCents)
        XCTAssertEqual(0, marProgress.refundedCents)
        XCTAssertEqual(0, marProgress.netSpentCents)

        // Trends: Feb has 60 EUR net expense, Mar has 0 EUR
        let trends = TrendAndForecastCalculations.computeTrends(
            selectedYearMonth: "2025-03",
            fixedItems: [salary],
            transactions: txs,
            categories: [shopping],
            budgets: [shoppingBudget]
        )
        let febTrend = trends.kFirst { it in it.yearMonth == "2025-02" }
        let marTrend = trends.kFirst { it in it.yearMonth == "2025-03" }
        XCTAssertEqual(6_000, febTrend.expenseCents)
        XCTAssertEqual(0, marTrend.expenseCents)

        // Account balance stays exact (1000 - 100 + 40 = 940 EUR)
        let balances = AccountBalanceCalculations.computeAccountBalances([acc], txs)
        XCTAssertEqual(94_000, balances.kSingle().balanceCents)

        // YTD 2025 includes the cross-month refund attributed to 2025-02 -> ongoingExpensesCents == 60 EUR
        let ytd2025 = TrendAndForecastCalculations.computeYearToDateSummary(
            year: 2025,
            transactions: txs
        )
        XCTAssertEqual(6_000, ytd2025.ongoingExpensesCents)

        // Cross-year refund (booked in 2026-01, attributed to 2025-12) reduces 2025 YTD and not 2026 YTD
        let crossYearRefund = TransactionEntity(
            id: 102, merchantName: "Zalando", amountCents: 1_000,
            type: TransactionType.REFUND, yearMonth: "2026-01", dayOfMonth: 3, dateKey: 20260103,
            accountId: 1, categoryId: 10,
            linkedRefundTxId: 100,
            refundTargetYearMonth: "2025-12"
        )
        XCTAssertEqual(
            5_000,
            TrendAndForecastCalculations.computeYearToDateSummary(year: 2025, transactions: txs + crossYearRefund).ongoingExpensesCents
        )
        XCTAssertEqual(
            0,
            TrendAndForecastCalculations.computeYearToDateSummary(year: 2026, transactions: txs + crossYearRefund).ongoingExpensesCents
        )
    }

    func test_linked_real_booking_overrides_planned_fixed_item_amount_both_lower_and_higher_and_ignores_duplicate_auto_placeholder() throws {
        let salaryFix = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 250_000)
        let rentFix = FixedItemEntity(id: 2, title: "Miete", type: FixedItemType.EXPENSE, amountCents: 90_000)
        let powerFix = FixedItemEntity(id: 3, title: "Strom", type: FixedItemType.EXPENSE, amountCents: 10_000)
        let fixedItems = [salaryFix, rentFix, powerFix]

        let txsMarch = [
            // Real salary booking LOWER than planned (2200 instead of 2500) + duplicate auto placeholder
            TransactionEntity(
                id: 10, merchantName: "Arbeitgeber", amountCents: 220_000,
                type: TransactionType.INCOME, yearMonth: "2025-03", dayOfMonth: 28, dateKey: 20250328,
                accountId: 1, fixedItemId: 1, isAutoGeneratedFixed: false
            ),
            TransactionEntity(
                id: 11, merchantName: "Gehalt", amountCents: 250_000,
                type: TransactionType.INCOME, yearMonth: "2025-03", dayOfMonth: 1, dateKey: 20250301,
                accountId: 1, fixedItemId: 1, isAutoGeneratedFixed: true
            ),
            // Real rent booking HIGHER than planned (950 instead of 900)
            TransactionEntity(
                id: 12, merchantName: "Vermieter", amountCents: 95_000,
                type: TransactionType.EXPENSE, yearMonth: "2025-03", dayOfMonth: 3, dateKey: 20250303,
                accountId: 1, fixedItemId: 2, isAutoGeneratedFixed: false
            )
            // No booking for Strom -> must use planned 100 EUR
        ]

        let marchIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents("2025-03", fixedItems, txsMarch)
        let marchFixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents("2025-03", fixedItems, txsMarch)
        XCTAssertEqual(220_000, marchIncome)
        XCTAssertEqual(105_000, marchFixedExp)

        // Now test LOWER real fixed expense (e.g., 800 instead of 900) -> actual 800 replaces planned 900!
        let txsLowerRent = [
            TransactionEntity(
                id: 13, merchantName: "Vermieter", amountCents: 80_000,
                type: TransactionType.EXPENSE, yearMonth: "2025-04", dayOfMonth: 3, dateKey: 20250403,
                accountId: 1, fixedItemId: 2, isAutoGeneratedFixed: false
            )
        ]
        let aprilFixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents("2025-04", fixedItems, txsLowerRent)
        XCTAssertEqual(90_000, aprilFixedExp) // 800 real rent + 100 planned Strom
    }

    func test_resolveLatestFixedDayOfMonth_returns_latest_real_booking_day_including_29_to_31_and_ignores_auto_placeholders() throws {
        let txs = [
            TransactionEntity(
                id: 1, merchantName: "Arbeitgeber", amountCents: 250_000,
                type: TransactionType.INCOME, yearMonth: "2025-01", dayOfMonth: 15, dateKey: 20250115,
                accountId: 1, fixedItemId: 5, isAutoGeneratedFixed: false
            ),
            TransactionEntity(
                id: 2, merchantName: "Arbeitgeber", amountCents: 250_000,
                type: TransactionType.INCOME, yearMonth: "2025-03", dayOfMonth: 31, dateKey: 20250331,
                accountId: 1, fixedItemId: 5, isAutoGeneratedFixed: false
            ),
            TransactionEntity(
                id: 3, merchantName: "Arbeitgeber", amountCents: 250_000,
                type: TransactionType.INCOME, yearMonth: "2025-02", dayOfMonth: 28, dateKey: 20250228,
                accountId: 1, fixedItemId: 5, isAutoGeneratedFixed: false
            ),
            // Newer auto-generated placeholder MUST be ignored
            TransactionEntity(
                id: 4, merchantName: "Gehalt", amountCents: 250_000,
                type: TransactionType.INCOME, yearMonth: "2025-04", dayOfMonth: 1, dateKey: 20250401,
                accountId: 1, fixedItemId: 5, isAutoGeneratedFixed: true
            )
        ]

        XCTAssertEqual(31, FixedItemCalculations.resolveLatestFixedDayOfMonth(5, txs))
        XCTAssertNil(FixedItemCalculations.resolveLatestFixedDayOfMonth(99, txs))
    }

    func test_csv_importer_auto_links_fixed_income_and_expense_detects_auto_placeholder_replacement_and_links_refunds() throws {
        let acc = AccountEntity(id: 1, name: "Commerzbank", initialBalanceCents: 100_000)
        let incomeCat = CategoryEntity(id: 21, name: "Einkommen", iconKey: "payments", colorHex: "#10B981", isIncome: true)
        let aboCat = CategoryEntity(id: 30, name: "Abos", iconKey: "subscriptions", colorHex: "#857AF5")
        let shoppingCat = CategoryEntity(id: 40, name: "Shopping", iconKey: "shopping", colorHex: "#F59E0B")

        let salaryFix = FixedItemEntity(
            id: 10, title: "Gehalt",
            type: FixedItemType.INCOME, amountCents: 250_000, dayOfMonth: 1, categoryId: 21, accountId: 1
        )
        let netflixFix = FixedItemEntity(
            id: 11, title: "Netflix",
            type: FixedItemType.EXPENSE, amountCents: 1_399, dayOfMonth: 15, categoryId: 30, accountId: 1, providerName: "Netflix"
        )
        let salaryRule = MerchantRuleEntity(
            id: 1, pattern: "arbeitgeber gmbh", displayNameOverride: "Arbeitgeber GmbH",
            categoryId: 21, linkedFixedItemId: 10
        )
        let existingAutoNetflix = TransactionEntity(
            id: 500, merchantName: "Netflix", amountCents: 1_399,
            type: TransactionType.EXPENSE, yearMonth: "2026-03", dayOfMonth: 15, dateKey: 20260315,
            accountId: 1, categoryId: 30, fixedItemId: 11, isAutoGeneratedFixed: true
        )
        let existingAmazon = TransactionEntity(
            id: 600, merchantName: "Amazon", amountCents: 4_990,
            type: TransactionType.EXPENSE, yearMonth: "2026-02", dayOfMonth: 26, dateKey: 20260226,
            accountId: 1, categoryId: 40
        )

        let csv = #"""
        Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
        28.03.2026;28.03.2026;Gutschrift;ARBEITGEBER GMBH GEHALT MAERZ;2.650,00
        15.03.2026;15.03.2026;Lastschrift;NETFLIX.COM AMSTERDAM;-13,99
        05.03.2026;05.03.2026;Gutschrift;AMAZON EU S.A.R.L.;49,90
        """#

        let parsed = CsvBankImporter.parseCsv(
            csvContent: csv,
            targetAccount: acc,
            allAccounts: [acc],
            categories: [incomeCat, aboCat, shoppingCat],
            rules: [salaryRule],
            existingTransactions: [existingAutoNetflix, existingAmazon],
            existingHashes: [],
            fixedItems: [salaryFix, netflixFix]
        )

        XCTAssertEqual(3, parsed.items.count)

        // Row 0: Fixed Income matched via MerchantRule.linkedFixedItemId
        XCTAssertEqual(TransactionType.INCOME, parsed.items[0].type)
        XCTAssertEqual(10, parsed.items[0].linkedFixedItemId)
        XCTAssertEqual(21, parsed.items[0].categoryId)

        // Row 1: Fixed Expense matched via title/provider + detects auto-generated placeholder to replace
        XCTAssertEqual(TransactionType.EXPENSE, parsed.items[1].type)
        XCTAssertEqual(11, parsed.items[1].linkedFixedItemId)
        XCTAssertEqual(500, parsed.items[1].replacesAutoFixedTxId)
        XCTAssertEqual(30, parsed.items[1].categoryId)

        // Row 2: Amazon positive booking auto-detected as Refund & linked to existing Amazon expense
        XCTAssertEqual(TransactionType.REFUND, parsed.items[2].type)
        XCTAssertEqual(600, parsed.items[2].linkedRefundTxId)
        XCTAssertEqual(40, parsed.items[2].categoryId)

        // Verify toTransactionEntity persists fixedItemId, linkedRefundTxId & refundTargetYearMonth
        let salaryEntity = CsvPreviewEditing.toTransactionEntity(
            parsed.items[0],
            categories: [incomeCat, aboCat, shoppingCat],
            fixedItems: [salaryFix, netflixFix]
        )
        XCTAssertEqual(10, salaryEntity.fixedItemId)
        XCTAssertEqual(28, salaryEntity.dayOfMonth)

        let refundEntity = CsvPreviewEditing.toTransactionEntity(
            parsed.items[2].copy { c in c.refundTargetYearMonth = "2026-02" },
            categories: [incomeCat, aboCat, shoppingCat],
            fixedItems: [salaryFix, netflixFix]
        )
        XCTAssertEqual(600, refundEntity.linkedRefundTxId)
        XCTAssertEqual("2026-02", refundEntity.refundTargetYearMonth)
    }

    func test_opposite_bookings_in_same_income_category_net_out_automatically_without_double_counting() throws {
        let salesCat = CategoryEntity(
            id: 50,
            name: "Verkäufe",
            iconKey: "sell",
            colorHex: "#10B981",
            isIncome: true,
            budgetPeriod: BudgetPeriod.MONTHLY
        )
        let cats = [salesCat]
        // Sale +50.00 EUR, shipping cost -5.49 EUR in the same "Verkäufe" category -> +44.51 EUR net income, 0 EUR expense
        let txs = [
            TransactionEntity(
                id: 1, merchantName: "eBay Verkauf", amountCents: 5_000,
                type: TransactionType.INCOME, yearMonth: "2025-05", dayOfMonth: 10, dateKey: 20250510,
                accountId: 1, categoryId: 50
            ),
            TransactionEntity(
                id: 2, merchantName: "DHL Versand", amountCents: 549,
                type: TransactionType.EXPENSE, yearMonth: "2025-05", dayOfMonth: 11, dateKey: 20250511,
                accountId: 1, categoryId: 50
            )
        ]

        let monthlyIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents("2025-05", [], txs, cats)
        let overview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2025-05",
            financialMonthStartDay: 1,
            fixedItems: [],
            budgets: [],
            categories: cats,
            transactions: txs,
            allocations: []
        )

        XCTAssertEqual(4_451, monthlyIncome)
        XCTAssertEqual(4_451, overview.totalMonthlyIncomeCents)
        XCTAssertEqual(0, overview.unbudgetedVariableExpensesCents)
        XCTAssertEqual(4_451, overview.availableCents)
        // Bank balance matches exact cashflow (+50.00 - 5.49 = +44.51)
        let acc = AccountEntity(id: 1, name: "Giro", initialBalanceCents: 0)
        XCTAssertEqual(4_451, AccountBalanceCalculations.computeAccountBalances([acc], txs).kSingle().balanceCents)

        // Deficit case: shipping (-70 EUR) exceeds sale (+50 EUR) -> 0 EUR net income, 20 EUR unbudgeted expense, -20 EUR available
        let deficitTxs = [
            txs[0],
            txs[1].copy { c in c.amountCents = 7_000 }
        ]
        let deficitOverview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2025-05",
            financialMonthStartDay: 1,
            fixedItems: [],
            budgets: [],
            categories: cats,
            transactions: deficitTxs,
            allocations: []
        )
        XCTAssertEqual(0, deficitOverview.totalMonthlyIncomeCents)
        XCTAssertEqual(2_000, deficitOverview.unbudgetedVariableExpensesCents)
        XCTAssertEqual(-2_000, deficitOverview.availableCents)
    }

    func test_opposite_income_booking_in_expense_category_offsets_budget_and_prevents_double_counting_in_overview_and_surplus() throws {
        let hobbyCat = CategoryEntity(
            id: 60,
            name: "Hobby & Verkauf",
            iconKey: "sports",
            colorHex: "#6366F1",
            isIncome: false,
            budgetPeriod: BudgetPeriod.MONTHLY
        )
        let budget = BudgetEntity(
            id: 1,
            name: "Hobby",
            categoryId: 60,
            limitCents: 10_000,
            period: BudgetPeriod.MONTHLY
        )
        let cats = [hobbyCat]

        // Partial offset: -80 EUR expense + +50 EUR income in same expense category -> 30 EUR net spent, 0 EUR extra income
        let partialTxs = [
            TransactionEntity(
                id: 1, merchantName: "Ausrüstung", amountCents: 8_000,
                type: TransactionType.EXPENSE, yearMonth: "2025-06", dayOfMonth: 5, dateKey: 20250605,
                accountId: 1, categoryId: 60
            ),
            TransactionEntity(
                id: 2, merchantName: "Weiterverkauf", amountCents: 5_000,
                type: TransactionType.INCOME, yearMonth: "2025-06", dayOfMonth: 8, dateKey: 20250608,
                accountId: 1, categoryId: 60
            )
        ]

        let partialProgress = BudgetCalculations.computeBudgetProgressList(
            budgets: [budget],
            categories: cats,
            transactions: partialTxs,
            allocations: [],
            selectedYearMonth: "2025-06"
        )
        XCTAssertEqual(3_000, partialProgress.kSingle().netSpentCents)
        XCTAssertEqual(7_000, partialProgress.kSingle().remainingCents)

        let partialOverview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2025-06",
            financialMonthStartDay: 1,
            fixedItems: [],
            budgets: [budget],
            categories: cats,
            transactions: partialTxs,
            allocations: []
        )
        // Income must be 0 because the 50 EUR was fully consumed to offset the 80 EUR expense (zero double counting!)
        XCTAssertEqual(0, partialOverview.totalMonthlyIncomeCents)
        XCTAssertEqual(0, partialOverview.unbudgetedVariableExpensesCents)

        // Surplus case: -80 EUR expense + +100 EUR income -> 0 EUR net spent, +20 EUR net income
        let surplusTxs = [
            partialTxs[0],
            partialTxs[1].copy { c in c.amountCents = 10_000 }
        ]
        let surplusProgress = BudgetCalculations.computeBudgetProgressList(
            budgets: [budget],
            categories: cats,
            transactions: surplusTxs,
            allocations: [],
            selectedYearMonth: "2025-06"
        )
        XCTAssertEqual(0, surplusProgress.kSingle().netSpentCents)

        let surplusOverview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2025-06",
            financialMonthStartDay: 1,
            fixedItems: [],
            budgets: [budget],
            categories: cats,
            transactions: surplusTxs,
            allocations: []
        )
        XCTAssertEqual(2_000, surplusOverview.totalMonthlyIncomeCents)
        XCTAssertEqual(0, surplusOverview.unbudgetedVariableExpensesCents)
    }

    func test_sortCategoriesByUsage_orders_most_used_categories_first_and_budgets_follow_category_sortOrder() throws {
        let catA = CategoryEntity(id: 1, name: "Alpha", iconKey: "tag", colorHex: "#111111", isIncome: false, sortOrder: 0)
        let catB = CategoryEntity(id: 2, name: "Beta", iconKey: "tag", colorHex: "#222222", isIncome: false, sortOrder: 1)
        let catC = CategoryEntity(id: 3, name: "Gamma", iconKey: "tag", colorHex: "#333333", isIncome: false, sortOrder: 2)
        let incA = CategoryEntity(id: 4, name: "Gehalt", iconKey: "payments", colorHex: "#444444", isIncome: true, sortOrder: 0)
        let incB = CategoryEntity(id: 5, name: "Verkäufe", iconKey: "sell", colorHex: "#555555", isIncome: true, sortOrder: 1)

        let txs = [
            TransactionEntity(id: 1, merchantName: "M1", amountCents: 100, type: TransactionType.EXPENSE, yearMonth: "2025-05", dayOfMonth: 1, dateKey: 20250501, accountId: 1, categoryId: 3),
            TransactionEntity(id: 2, merchantName: "M2", amountCents: 100, type: TransactionType.EXPENSE, yearMonth: "2025-05", dayOfMonth: 2, dateKey: 20250502, accountId: 1, categoryId: 3),
            TransactionEntity(id: 3, merchantName: "M3", amountCents: 100, type: TransactionType.EXPENSE, yearMonth: "2025-05", dayOfMonth: 3, dateKey: 20250503, accountId: 1, categoryId: 3),
            TransactionEntity(id: 4, merchantName: "M4", amountCents: 100, type: TransactionType.EXPENSE, yearMonth: "2025-05", dayOfMonth: 4, dateKey: 20250504, accountId: 1, categoryId: 2),
            TransactionEntity(id: 5, merchantName: "S1", amountCents: 500, type: TransactionType.INCOME, yearMonth: "2025-05", dayOfMonth: 5, dateKey: 20250505, accountId: 1, categoryId: 5),
            TransactionEntity(id: 6, merchantName: "S2", amountCents: 500, type: TransactionType.INCOME, yearMonth: "2025-05", dayOfMonth: 6, dateKey: 20250506, accountId: 1, categoryId: 5)
        ]

        let sorted = BudgetCalculations.sortCategoriesByUsage([catA, catB, catC, incA, incB], txs)
        let sortedExp = sorted.filter { it in !it.isIncome }.sortedByKey { it in it.sortOrder }
        let sortedInc = sorted.filter { it in it.isIncome }.sortedByKey { it in it.sortOrder }

        XCTAssertEqual([3, 2, 1], sortedExp.map { it in it.id })
        XCTAssertEqual([0, 1, 2], sortedExp.map { it in it.sortOrder })
        XCTAssertEqual([5, 4], sortedInc.map { it in it.id })
        XCTAssertEqual([0, 1], sortedInc.map { it in it.sortOrder })

        // Verify computeBudgetProgressList respects category sortOrder!
        let budgets = [
            BudgetEntity(id: 10, name: "Alpha Budget", categoryId: 1, limitCents: 10_000, period: BudgetPeriod.MONTHLY),
            BudgetEntity(id: 11, name: "Gamma Budget", categoryId: 3, limitCents: 10_000, period: BudgetPeriod.MONTHLY),
            BudgetEntity(id: 12, name: "Beta Budget", categoryId: 2, limitCents: 10_000, period: BudgetPeriod.MONTHLY)
        ]
        let orderedBudgets = BudgetCalculations.computeBudgetProgressList(
            budgets: budgets,
            categories: sorted,
            transactions: txs,
            allocations: [],
            selectedYearMonth: "2025-05"
        )
        XCTAssertEqual([11, 12, 10], orderedBudgets.map { it in it.budget.id })
    }
}
