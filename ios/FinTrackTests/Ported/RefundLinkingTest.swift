import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/RefundLinkingTest.kt - expected values are the Kotlin ones.
final class RefundLinkingTest: XCTestCase {

    func tx(id: Int, dateKey: Int, cents: Int, type: String = TransactionType.EXPENSE, name: String = "Händler", categoryId: Int? = 1, linkedRefundTxId: Int? = nil, refundTargetYearMonth: String? = nil, allocationMode: String = ExpenseAllocationMode.SINGLE_MONTH, spreadStart: String = "", spreadCount: Int = 1, fixedItemId: Int? = nil) -> TransactionEntity {
        let ym = "%04d-%02d".kFormat(dateKey / 10_000, dateKey / 100 % 100)
        return TransactionEntity(
            id: id, merchantName: name, amountCents: cents, type: type, yearMonth: ym,
            dayOfMonth: dateKey % 100, dateKey: dateKey, accountId: 1, categoryId: categoryId, fixedItemId: fixedItemId,
            allocationMode: allocationMode, spreadStartYearMonth: spreadStart.kIfBlank { _ in ym },
            spreadMonthsCount: spreadCount,
            linkedRefundTxId: linkedRefundTxId, refundTargetYearMonth: refundTargetYearMonth
        )
    }

    // --- Refund beyond the expense -> income ----------------------------------------------------------------
    func test_refund_beyond_the_linked_expense_counts_as_variable_income_of_the_month() throws {
        let shopping = CategoryEntity(id: 3, name: "Shopping")
        let amazon = tx(id: 1646, dateKey: 20261103, cents: 599, name: "Amazon", categoryId: 3)
        let opi = tx(id: 1923, dateKey: 20261124, cents: 600, type: TransactionType.REFUND, name: "Opi", categoryId: 3, linkedRefundTxId: 1646)
        let all = [amazon, opi]

        let share = BookingImpactCalculations.buildRefundShares(all).kGetValue(opi.id)
        XCTAssertEqual(599, share.refundPartCents)
        XCTAssertEqual(1, share.excessCents)

        let income = MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", [], all, [shopping])
        XCTAssertEqual(1, income)

        let budget = BudgetEntity(id: 1, name: "Shopping", categoryId: 3, limitCents: 10_000, period: BudgetPeriod.MONTHLY)
        let progress = BudgetCalculations.computeBudgetProgressList(budgets: [budget], categories: [shopping], transactions: all, allocations: [], selectedYearMonth: "2026-11").kSingle()
        XCTAssertEqual(599, progress.spentCents)
        XCTAssertEqual(599, progress.refundedCents)
    }

    func test_several_refunds_fill_the_expense_in_chronological_order() throws {
        let expense = tx(id: 1, dateKey: 20261101, cents: 1_000)
        let first = tx(id: 2, dateKey: 20261105, cents: 600, type: TransactionType.REFUND, linkedRefundTxId: 1)
        let second = tx(id: 3, dateKey: 20261110, cents: 600, type: TransactionType.REFUND, linkedRefundTxId: 1)

        let shares = BookingImpactCalculations.buildRefundShares([expense, second, first])
        XCTAssertEqual(600, shares.kGetValue(2).refundPartCents)
        XCTAssertEqual(0, shares.kGetValue(2).excessCents)
        XCTAssertEqual(400, shares.kGetValue(3).refundPartCents)
        XCTAssertEqual(200, shares.kGetValue(3).excessCents)
    }

    // --- Refund of a spread expense ---------------------------------------------------------------------------
    func test_refund_of_an_expense_spread_over_the_year_is_spread_the_same_way() throws {
        let mobility = CategoryEntity(id: 5, name: "Mobilität")
        let repair = tx(
            id: 1, dateKey: 20260925, cents: 12_000, categoryId: 5,
            allocationMode: ExpenseAllocationMode.ANNUAL_SPREAD, spreadStart: "2026-09", spreadCount: 12
        )
        // The picker used to set the purchase month as target – it must not pull the whole refund into September
        let refund = tx(
            id: 2, dateKey: 20261113, cents: 6_000, type: TransactionType.REFUND, categoryId: 5,
            linkedRefundTxId: 1, refundTargetYearMonth: "2026-09"
        )
        let all = [repair, refund]
        let budget = BudgetEntity(id: 1, name: "Mobilität", categoryId: 5, limitCents: 5_000, period: BudgetPeriod.MONTHLY)

        func refundedIn(ym: String) -> Int {
            BudgetCalculations.computeBudgetProgressList(budgets: [budget], categories: [mobility], transactions: all, allocations: [], selectedYearMonth: ym).kSingle().refundedCents
    }

        XCTAssertEqual(500, refundedIn(ym: "2026-09"))
        XCTAssertEqual(500, refundedIn(ym: "2026-11"))
        XCTAssertEqual(500, refundedIn(ym: "2027-08"))
        XCTAssertEqual(0, refundedIn(ym: "2027-09"))

        let share = BookingImpactCalculations.buildRefundShares(all).kGetValue(2)
        XCTAssertEqual(2_000, BookingImpactCalculations.refundImpactForYear(refund, 2026, share))
        XCTAssertEqual(4_000, BookingImpactCalculations.refundImpactForYear(refund, 2027, share))
    }

    func test_refund_of_a_single_month_expense_keeps_its_chosen_month() throws {
        let expense = tx(id: 1, dateKey: 20261020, cents: 5_000)
        let refund = tx(id: 2, dateKey: 20261105, cents: 2_000, type: TransactionType.REFUND, linkedRefundTxId: 1, refundTargetYearMonth: "2026-10")
        let share = BookingImpactCalculations.buildRefundShares([expense, refund]).kGetValue(2)

        XCTAssertEqual(2_000, BookingImpactCalculations.refundImpactForMonth(refund, "2026-10", share))
        XCTAssertEqual(0, BookingImpactCalculations.refundImpactForMonth(refund, "2026-11", share))
    }

    // --- Income back payment ------------------------------------------------------------------------------------
    lazy var bafoegFixed = FixedItemEntity(
        id: 10, title: "Bafög", type: FixedItemType.INCOME, amountCents: 12_600,
        interval: BillingInterval.MONTHLY, categoryId: 17, startYearMonth: "2026-09"
    )

    func test_back_payment_linked_to_the_Fixposten_replaces_its_planned_value_in_the_covered_months() throws {
        let backPay = tx(
            id: 1653, dateKey: 20261113, cents: 37_800, type: TransactionType.INCOME, name: "Landeskasse Musterland",
            categoryId: 17,
            allocationMode: ExpenseAllocationMode.CUSTOM_RANGE, spreadStart: "2026-09", spreadCount: 2, fixedItemId: 10
        )
        let all = [backPay]
        let fixed = [bafoegFixed]

        XCTAssertEqual(18_900, MonthlyTotalCalculations.computeMonthlyFixedIncomeCents("2026-09", fixed, all))
        XCTAssertEqual(18_900, MonthlyTotalCalculations.computeMonthlyFixedIncomeCents("2026-10", fixed, all))
        // Booking month outside the range: the planned value stays
        XCTAssertEqual(12_600, MonthlyTotalCalculations.computeMonthlyFixedIncomeCents("2026-11", fixed, all))
        XCTAssertTrue(BookingImpactCalculations.computeAvailableYearMonths(all).contains("2026-09"))
    }

    func test_back_payment_without_Fixposten_is_variable_income_spread_over_its_months() throws {
        let bafoegCat = CategoryEntity(id: 17, name: "BAföG / Förderung", isIncome: true)
        let backPay = tx(
            id: 1, dateKey: 20261113, cents: 37_800, type: TransactionType.INCOME, categoryId: 17,
            allocationMode: ExpenseAllocationMode.CUSTOM_RANGE, spreadStart: "2026-09", spreadCount: 2
        )
        let all = [backPay]

        XCTAssertEqual(18_900, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-09", [], all, [bafoegCat]))
        XCTAssertEqual(18_900, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-10", [], all, [bafoegCat]))
        XCTAssertEqual(0, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", [], all, [bafoegCat]))
        XCTAssertEqual(37_800, TrendAndForecastCalculations.computeYearToDateSummary(year: 2026, transactions: all).ongoingIncomeCents)
    }
}
