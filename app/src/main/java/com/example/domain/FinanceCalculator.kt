package com.example.domain

import com.example.data.model.TransactionEntity

/**
 * Entry point for all money calculations of the app. Call sites use `FinanceCalculator.someFunction(...)`.
 *
 * A Kotlin object cannot span several files, so the functions live in topic classes, one file each, that form a
 * single inheritance chain. Each layer may use everything below it, and this object at the top offers all of them
 * under one name. From the bottom up:
 *
 * 1. [IouAndLinkedCostCalculations]: IOU shares and costs linked to incomes (money that is not the user's own)
 * 2. [BookingImpactCalculations]: refund shares, spreads, and how much of a booking counts in a month/year
 * 3. [FixedItemCalculations]: when a Fixposten applies and which placeholders real bookings replace
 * 4. [AccountBalanceCalculations]: live account balances and balance anchors
 * 5. [MonthlyTotalCalculations]: monthly fixed income/costs and variable nets per category
 * 6. [BudgetCalculations]: budget progress, reallocations, category order and AI budget suggestions
 * 7. [AnnualPoolCalculations]: free money of the year and the yearly savings
 * 8. [OverviewCalculations]: the overview bar, daily allowance and planned free money
 * 9. [TrendAndForecastCalculations]: trends, next-month forecast and year to date
 * 10. [PlannerCalculations]: the what-if planner
 *
 * The layer classes are sealed, so nothing outside this package can extend them; helpers shared between layers are
 * `protected`, which keeps them as hidden from callers as the former private functions. The result types are in
 * FinanceResults.kt. The nested types and constants below stay here so that names like
 * `FinanceCalculator.RefundShare` keep working (a nested class cannot be reached through a subclass).
 */
object FinanceCalculator : PlannerCalculations() {

    /** Bookings dated up to this many days before the anchor still count when stored later (late bank bookings). */
    const val ANCHOR_LATE_BOOKING_DAYS = 7

    /**
     * How a refund counts: [refundPartCents] offsets its category (at most what is left of the linked expense),
     * [excessCents] beyond the linked expense counts as variable income. A refund linked to a spread expense
     * ([spreadExpense]) is spread over the same months as that expense.
     */
    data class RefundShare(
        val refundPartCents: Long,
        val excessCents: Long,
        val spreadExpense: TransactionEntity? = null
    )

    /** Bookings that would be added on top of a real balance taken at the given anchor (number and net sum). */
    data class BookingsSinceAnchor(val count: Int, val sumCents: Long)

    /**
     * Costs linked to an income ("Versand für Verkauf", [TransactionEntity.costOfIncomeTxId]):
     * - [coveredByExpense]: cents of each cost expense paid out of its income (no longer own spending)
     * - [costByIncome]: cents deducted from each income, which then counts net (also towards its savings goal)
     */
    data class LinkedCostMaps(
        val coveredByExpense: Map<Long, Long>,
        val costByIncome: Map<Long, Long>
    )
}
