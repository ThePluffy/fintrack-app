import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/AuditFixesDTest.kt - expected values are the Kotlin ones.
final class AuditFixesDTest: XCTestCase {

    func tx(id: Int, accountId: Int, dateKey: Int, cents: Int, type: String = TransactionType.EXPENSE, createdAt: Int? = nil, transferAccountId: Int? = nil, categoryId: Int? = nil, merchant: String = "Max Beispiel", purpose: String = "") -> TransactionEntity {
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
        accountId: accountId,
        categoryId: categoryId,
        externalHash: "h\(id)",
        transferAccountId: transferAccountId,
        createdAt: createdAt
    )
    }

    // --- H1: receiving side of a transfer is judged by its own booking on the receiving account ---
    lazy var savings = AccountEntity(id: 1, name: "Tagesgeld", initialBalanceCents: 500_00)

    func test_target_csv_imported_before_source_csv_does_not_count_the_transfer_twice() throws {
        let giro = AccountEntity(
            id: 2, name: "Girokonto", balanceAnchorCents: 1_000_00, balanceAnchorDateKey: 20261205,
            balanceAnchorMillis: 100_000, balanceAnchorSource: BalanceAnchorSource.CSV
        )
        // Giro CSV imported first (its incoming row is part of the statement balance), savings CSV an hour later
        let incoming = tx(id: 1, accountId: giro.id, dateKey: 20261203, cents: 100_00, type: TransactionType.TRANSFER, createdAt: 90_000)
        let outgoing = tx(id: 2, accountId: savings.id, dateKey: 20261203, cents: 100_00, type: TransactionType.TRANSFER, createdAt: 110_000, transferAccountId: giro.id)
        let all = [incoming, outgoing]

        let balances = AccountBalanceCalculations.computeAccountBalances([savings, giro], all, todayKey: 20261210)
            .kAssociate { it in ( it.account.id ,  it.balanceCents )}
        XCTAssertEqual(1_000_00, balances[giro.id])
        XCTAssertEqual(400_00, balances[savings.id])

        let since = AccountBalanceCalculations.bookingsSinceAnchor(accountId: giro.id, anchorDateKey: 20261205, anchorMillis: 100_000, anchorSource: BalanceAnchorSource.CSV, transactions: all, todayKey: 20261210)
        XCTAssertEqual(0, since.count)
        XCTAssertEqual(0, since.sumCents)
    }

    func test_live_payout_stored_before_a_manual_balance_counts_once_the_bank_credit_arrives() throws {
        let giro = AccountEntity(
            id: 2, name: "Girokonto", balanceAnchorCents: 1_000_00, balanceAnchorDateKey: 20261206,
            balanceAnchorMillis: 100_000, balanceAnchorSource: BalanceAnchorSource.MANUAL
        )
        let broker = AccountEntity(id: 3, name: "Trade Republic")
        // Push at 09:00, balance typed at 10:00, the bank credits the money a day later
        let payout = tx(id: 1, accountId: broker.id, dateKey: 20261206, cents: 100_00, type: TransactionType.TRANSFER, createdAt: 90_000, transferAccountId: giro.id)
        let credit = tx(id: 2, accountId: giro.id, dateKey: 20261207, cents: 100_00, type: TransactionType.TRANSFER, createdAt: 120_000)
        func giroBalance(txs: [TransactionEntity]) -> Int {
            AccountBalanceCalculations.computeAccountBalances([giro, broker], txs, todayKey: 20261210).kFirst { it in it.account.id == giro.id }.balanceCents
    }

        XCTAssertEqual( 1_000_00, giroBalance(txs: [payout]), "credit not there yet: old rule")
        XCTAssertEqual(1_100_00, giroBalance(txs: [payout, credit]))
        let since = AccountBalanceCalculations.bookingsSinceAnchor(accountId: giro.id, anchorDateKey: 20261206, anchorMillis: 100_000, anchorSource: BalanceAnchorSource.MANUAL, transactions: [payout, credit], todayKey: 20261210)
        XCTAssertEqual(1, since.count)
        XCTAssertEqual(100_00, since.sumCents)
    }

    func test_two_equal_transfers_use_each_receiving_booking_once() throws {
        let giro = AccountEntity(
            id: 2, name: "Girokonto", balanceAnchorCents: 1_000_00, balanceAnchorDateKey: 20261205,
            balanceAnchorMillis: 100_000, balanceAnchorSource: BalanceAnchorSource.CSV
        )
        // First one already in the giro statement, the second one arrived after it
        let inOld = tx(id: 1, accountId: giro.id, dateKey: 20261203, cents: 50_00, type: TransactionType.TRANSFER, createdAt: 90_000)
        let inNew = tx(id: 2, accountId: giro.id, dateKey: 20261206, cents: 50_00, type: TransactionType.TRANSFER, createdAt: 130_000)
        let outOld = tx(id: 3, accountId: savings.id, dateKey: 20261203, cents: 50_00, type: TransactionType.TRANSFER, createdAt: 110_000, transferAccountId: giro.id)
        let outNew = tx(id: 4, accountId: savings.id, dateKey: 20261206, cents: 50_00, type: TransactionType.TRANSFER, createdAt: 120_000, transferAccountId: giro.id)
        let balance = AccountBalanceCalculations.computeAccountBalances([savings, giro], [inOld, inNew, outOld, outNew], todayKey: 20261210)
            .kFirst { it in it.account.id == giro.id }.balanceCents
        XCTAssertEqual(1_050_00, balance)
    }

    // --- M2: income assigned to the annual budget doesn't also relieve the monthly budget ---
    func test_annual_scoped_income_in_a_monthly_budget_category_counts_only_in_the_annual_pool() throws {
        let electronics = CategoryEntity(id: 5, name: "Elektronik")
        let budget = BudgetEntity(id: 1, name: "Elektronik", categoryId: 5, limitCents: 200_00)
        let salary = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 3_000_00)
        let bought = tx(id: 1, accountId: 1, dateKey: 20260310, cents: 300_00, categoryId: 5)
        let sold = tx(id: 2, accountId: 1, dateKey: 20260312, cents: 100_00, type: TransactionType.INCOME, categoryId: 5)
        func check(scope: String, expectedNetSpent: Int, expectedPoolIncome: Int) {
            let txs = [bought, sold.copy { c in c.incomeAllocationScope = scope }]
            let progress = BudgetCalculations.computeBudgetProgressList(budgets: [budget], categories: [electronics], transactions: txs, allocations: [], selectedYearMonth: "2026-03").kSingle()
            XCTAssertEqual( expectedNetSpent, progress.netSpentCents, scope)
            let pool = AnnualPoolCalculations.computeAnnualPoolBreakdown(
                year: 2026, fixedItems: [salary], transactions: txs, monthlySavings: [], allocations: [], categories: [electronics], budgets: [budget], currentYearMonth: "2026-03"
            )
            XCTAssertEqual( expectedPoolIncome, pool.annualScopedIncomeCents, scope)
        }
        check(scope: IncomeAllocationScope.ANNUAL, expectedNetSpent: 300_00, expectedPoolIncome: 100_00)
        check(scope: IncomeAllocationScope.MONTHLY, expectedNetSpent: 200_00, expectedPoolIncome: 0)
    }

    // --- N1: spread bookings add up to the amount ---
    func test_spread_bookings_add_up_to_exactly_the_amount() throws {
        func spread(cents: Int, mode: String, months: Int, start: String = "2026-01", type: String = TransactionType.EXPENSE) -> TransactionEntity {
            tx(id: 1, accountId: 1, dateKey: DateUtils.makeDateKey(start, 15), cents: cents, type: type).copy { c in c.allocationMode = mode; c.spreadMonthsCount = months; c.spreadStartYearMonth = start }
    }
        let months = (0 ..< 24).map { it in DateUtils.addMonths("2026-01", it) }
        for (cents, mode, count) in [
            (100_00, ExpenseAllocationMode.CUSTOM_RANGE, 3),
            (10_00, ExpenseAllocationMode.CUSTOM_RANGE, 6),
            (500_00, ExpenseAllocationMode.ANNUAL_SPREAD, 12)
        ] {
            let expense = spread(cents: cents, mode: mode, months: count)
            XCTAssertEqual( cents, months.sumOf { it in BookingImpactCalculations.expenseImpactForMonth(expense, it) }, "\(cents)/\(count)")
            XCTAssertEqual( BookingImpactCalculations.expenseImpactForYear(expense, 2026), months.sumOf { it in BookingImpactCalculations.expenseImpactForMonth(expense, it) }, "\(cents)/\(count)")
        }
        // 33,34 + 33,33 + 33,33: never more than a cent apart
        let third = spread(cents: 100_00, mode: ExpenseAllocationMode.CUSTOM_RANGE, months: 3)
        XCTAssertEqual([33_34, 33_33, 33_33], months.kTake(3).map { it in BookingImpactCalculations.expenseImpactForMonth(third, it) })

        let acrossYears = spread(cents: 500_00, mode: ExpenseAllocationMode.ANNUAL_SPREAD, months: 12, start: "2026-11")
        XCTAssertEqual(500_00, BookingImpactCalculations.expenseImpactForYear(acrossYears, 2026) + BookingImpactCalculations.expenseImpactForYear(acrossYears, 2027))

        let backPay = spread(cents: 100_00, mode: ExpenseAllocationMode.CUSTOM_RANGE, months: 3, type: TransactionType.INCOME)
        XCTAssertEqual(100_00, months.sumOf { it in BookingImpactCalculations.incomeImpactForMonth(backPay, it) })

        let refund = tx(id: 2, accountId: 1, dateKey: 20260120, cents: 10_00, type: TransactionType.REFUND)
        let share = RefundShare(refundPartCents: 10_00, excessCents: 0, spreadExpense: spread(cents: 100_00, mode: ExpenseAllocationMode.CUSTOM_RANGE, months: 6))
        XCTAssertEqual(10_00, months.sumOf { it in BookingImpactCalculations.refundImpactForMonth(refund, it, share) })
    }

    // --- N2: daily amount of a future month ---
    func test_daily_amount_of_a_future_month_divides_by_its_days() throws {
        let salary = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 3_200_00)
        let january = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2027-01", financialMonthStartDay: 1, fixedItems: [salary], budgets: [], categories: [], transactions: [], allocations: [], todayDateKey: 20261207
        )
        XCTAssertEqual(31, january.remainingDays)
        XCTAssertEqual(10_323, january.dailyAvailableCents) // 3.200 € / 31
        // The current month still counts today
        let december = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2026-12", financialMonthStartDay: 1, fixedItems: [salary], budgets: [], categories: [], transactions: [], allocations: [], todayDateKey: 20261207
        )
        XCTAssertEqual(24, december.remainingDays)
        XCTAssertEqual(12_800, december.dailyAvailableCents) // 3.200 € / 25
    }

    // --- N3, Z1: individual tariff questions ---
    lazy var now = 1_795_000_000_000

    lazy var car = FixedItemEntity(id: 11, title: "Kfz-Versicherung", amountCents: 6_000, isContract: true)

    lazy var health = FixedItemEntity(id: 12, title: "Krankenversicherung", amountCents: 40_000, isContract: true)

    func test_question_labels_themselves_are_no_benefit_that_ends_with_the_contract() throws {
        func benefits(item: FixedItemEntity, details: String) -> Bool { IndividualTariff.hasNonTransferableBenefits(item.copy { c in c.tariffDetails = details }) }
        XCTAssertFalse(benefits(item: car, details: "SF 4\nSondereinstufung oder Rabatt nur bei diesem Versicherer: weiß ich nicht"))
        XCTAssertFalse(benefits(item: car, details: "Sondereinstufung oder Rabatt nur bei diesem Versicherer: gar nichts"))
        XCTAssertFalse(benefits(item: health, details: "Was würdest du bei einem Wechsel verlieren: weiß nicht"))
        XCTAssertTrue(benefits(item: car, details: "Sondereinstufung oder Rabatt nur bei diesem Versicherer: Young-Driver"))
        XCTAssertTrue(benefits(item: health, details: "Was würdest du bei einem Wechsel verlieren: Altersrückstellungen"))
        XCTAssertTrue( benefits(item: car, details: "Treue: ja"), "free text stays whole")

        let stored = IndividualTariff.withAnswer(car, question: "\(car.title): Sondereinstufung oder Rabatt nur bei diesem Versicherer", answer: "weiß ich nicht")
        XCTAssertFalse(IndividualTariff.hasNonTransferableBenefits(stored))
    }

    func test_answered_question_with_a_question_mark_is_not_asked_again() throws {
        var item = health
        let questions = IndividualTariff.openQuestions(health, now: now)
        XCTAssertTrue(questions.contains { it in it.question.hasSuffix("?") })
        questions.forEach { it in item = IndividualTariff.withAnswer(item, question: it.question, answer: "Antwort") }
        XCTAssertTrue(IndividualTariff.openQuestions(item, now: now).isEmpty)
    }

    // --- N4: bank recognition of own transfers ---
    func test_bank_names_are_matched_as_words_and_IBANs_in_blocks_of_four() throws {
        func certain(from: AccountEntity, to: AccountEntity, purpose: String) -> Int {
            let out = tx(id: 1, accountId: from.id, dateKey: 20261103, cents: 250_00, purpose: purpose)
            let inc = tx(id: 2, accountId: to.id, dateKey: 20261103, cents: 250_00, type: TransactionType.INCOME)
            return OwnTransferMatcher.analyze([from, to], [out, inc]).certain.count
        }
        let sparkasse = AccountEntity(id: 1, name: "Sparkasse Giro")
        XCTAssertEqual( 1, certain(from: sparkasse, to: AccountEntity(id: 2, name: "DKB Banking"), purpose: "Umbuchung BYLADEM1001"), "DKB Banking is DKB")
        XCTAssertEqual(1, certain(from: sparkasse, to: AccountEntity(id: 2, name: "ING Extra-Konto"), purpose: "Umbuchung DE12 5001 0517 0123 4567 89"))
        XCTAssertEqual( 0, certain(from: sparkasse, to: AccountEntity(id: 2, name: "Spending"), purpose: "Umbuchung INGDDEFF"), "Spending is no ING")
    }

    func test_reallocation_without_target_month_counts_in_one_month_only() throws {
        let food = CategoryEntity(id: 5, name: "Lebensmittel")
        let budget = BudgetEntity(id: 1, name: "Lebensmittel", categoryId: 5, limitCents: 200_00)
        let alloc = BudgetAllocationEntity(id: 1, year: 2026, targetYearMonth: "", budgetId: 1, amountCents: 100_00, createdAt: millisOf(year: 2026, month: 3, day: 15))
        func limit(ym: String, a: BudgetAllocationEntity = alloc) -> Int {
            BudgetCalculations.computeBudgetProgressList(budgets: [budget], categories: [food], transactions: [], allocations: [a], selectedYearMonth: ym).kSingle().effectiveLimitCents
    }

        XCTAssertEqual(300_00, limit(ym: "2026-03"))
        XCTAssertEqual(200_00, limit(ym: "2026-04"))
        XCTAssertEqual(200_00, limit(ym: "2027-03"))
        let madeLastYear = alloc.copy { c in c.createdAt = millisOf(year: 2025, month: 12, day: 20) }
        XCTAssertEqual(300_00, limit(ym: "2026-01", a: madeLastYear))
        XCTAssertEqual(200_00, limit(ym: "2026-03", a: madeLastYear))
        // Explicit target month and annual budgets as before
        XCTAssertEqual(300_00, limit(ym: "2026-06", a: alloc.copy { c in c.targetYearMonth = "2026-06" }))
        XCTAssertTrue(BudgetCalculations.allocationAppliesTo(alloc, budget.copy { c in c.period = BudgetPeriod.ANNUAL }, "2026-09"))

        let overview = OverviewCalculations.computeOverviewSummary(selectedYearMonth: "2026-04", financialMonthStartDay: 1, fixedItems: [], budgets: [budget], categories: [food], transactions: [], allocations: [alloc], todayDateKey: 20260410)
        let planned = OverviewCalculations.computePlannedFreeMoneySummary(selectedYearMonth: "2026-04", fixedItems: [], overview: overview, budgets: [budget], allocations: [alloc])
        XCTAssertEqual(0, planned.extraAllocatedMonthlyCents)
        let march = TrendAndForecastCalculations.computeNextMonthForecast(selectedYearMonth: "2026-02", fixedItems: [], budgets: [budget], allocations: [alloc])
        let april = TrendAndForecastCalculations.computeNextMonthForecast(selectedYearMonth: "2026-03", fixedItems: [], budgets: [budget], allocations: [alloc])
        XCTAssertEqual(300_00, march.expectedBudgetsCents)
        XCTAssertEqual(200_00, april.expectedBudgetsCents)
    }
}
