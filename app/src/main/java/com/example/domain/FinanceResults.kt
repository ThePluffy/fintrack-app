// Result types returned by the *Calculations objects: account balances, budget progress, overview and annual pool,
// trends, forecasts and the what-if planner. Plain data classes.

package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.TransactionEntity
import kotlin.math.roundToLong

data class AccountBalanceSummary(
    val account: AccountEntity,
    /** The real balance as the bank shows it; never negative for a PayPal account linked to a bank account. */
    val balanceCents: Long,
    /** Linked PayPal account: purchases it still has to collect from the bank account. */
    val openDebitCents: Long = 0L,
    /** Bank account: what the linked PayPal account will still collect from it (not yet in [balanceCents]). */
    val upcomingDebitCents: Long = 0L
) {
    /** What the account is worth once the open debit is settled. Sums use this value, so nothing counts twice. */
    val ledgerCents: Long get() = balanceCents - openDebitCents
}

data class BudgetProgress(
    val budget: BudgetEntity,
    val category: CategoryEntity?,
    val baseLimitCents: Long,
    val extraAllocatedCents: Long,
    val effectiveLimitCents: Long,
    val spentCents: Long,
    val refundedCents: Long
) {
    /** How close the budget is to its limit; spending without any limit counts as furthest beyond it. */
    val limitProximity: Float
        get() = if (effectiveLimitCents <= 0L && netSpentCents > 0L) Float.MAX_VALUE else progressRatio
    val signedNetSpentCents: Long get() = spentCents - refundedCents
    val netSpentCents: Long get() = signedNetSpentCents.coerceAtLeast(0L)
    /** Positive credit when refunds/offsets exceed expenses in this budget (negative budget balance). */
    val excessCreditCents: Long get() = (refundedCents - spentCents).coerceAtLeast(0L)
    val remainingCents: Long get() = effectiveLimitCents - netSpentCents
    val overdrawnCents: Long get() = (netSpentCents - effectiveLimitCents).coerceAtLeast(0L)
    val progressRatio: Float
        get() = if (effectiveLimitCents <= 0L) 0f else (netSpentCents.toFloat() / effectiveLimitCents.toFloat())
    val percentInt: Int get() = (progressRatio * 100f).roundToLong().toInt()
}

data class BarSegment(
    val id: String,
    val label: String,
    val amountCents: Long,
    val colorHex: String,
    val targetTab: Int,
    val targetBudgetId: Long? = null,
    /** Categories whose bookings make up this segment (null = without category); empty = no category filter */
    val categoryIds: Set<Long?> = emptySet()
)

data class OverviewSummary(
    val selectedYearMonth: String,
    val remainingDays: Int,
    val totalMonthlyIncomeCents: Long,
    val fixedExpensesCents: Long,
    val budgetSpentCents: Long,
    val unbudgetedVariableExpensesCents: Long,
    val availableCents: Long,
    val segments: List<BarSegment>,
    val annualCategoryExpensesInMonthCents: Long = 0L,
    val annualCategoryIdsInMonth: Set<Long?> = emptySet(),
    /** Categories of all bookings behind [variableExpensesCents] */
    val variableCategoryIds: Set<Long?> = emptySet(),
    /** Variable expenses only (all spent monthly budgets + unbudgeted), excluding fixed costs & free money */
    val variableExpenseSegments: List<BarSegment> = emptyList(),
    /** Net excess refunds beyond expenses in unbudgeted/budgeted monthly categories that increase [availableCents]. */
    val unbudgetedExcessRefundCents: Long = 0L,
    /** Safe-to-spend amount per remaining day (including today) for the active/future month (>= 0). */
    val dailyAvailableCents: Long = 0L,
    /** Minus of the month before that this month takes over (>= 0), already deducted from [availableCents]. */
    val carriedDeficitCents: Long = 0L
) {
    /** Everything spent this month beyond the fixed costs: inside and outside of budgets */
    val variableExpensesCents: Long get() = budgetSpentCents + unbudgetedVariableExpensesCents
}

data class AnnualPoolBreakdown(
    val freeYearMoneyCents: Long = 0L,
    val annualScopedIncomeCents: Long = 0L,
    val annualCategoryExpensesCents: Long = 0L,
    val unbudgetedAnnualExpensesCents: Long = 0L,
    /** Credit rolled over from monthly budgets that ended negative (e.g. refunds exceeding expenses). */
    val negativeBudgetCreditsCents: Long = 0L,
    /**
     * Put into savings plans and the like ([MonthlyTotalCalculations.isSavingsCategory]). Still the user's money, so it
     * stays part of [freeYearMoneyCents] and is no expense.
     */
    val investedSavingsCents: Long = 0L,
    /** Moved from the pool onto specific budgets. */
    val transferredToBudgetsCents: Long = 0L
) {
    /** What the months left over after saving; together with the other parts it adds up to [freeYearMoneyCents]. */
    val monthlySurplusCents: Long
        get() = freeYearMoneyCents - annualScopedIncomeCents - negativeBudgetCreditsCents +
            annualCategoryExpensesCents + transferredToBudgetsCents

    /** Free money that can still be moved to a budget: without what is already invested. */
    val distributableCents: Long get() = freeYearMoneyCents - investedSavingsCents.coerceAtLeast(0L)

    /** Part of [annualCategoryExpensesCents] in categories with an annual budget. */
    val budgetedAnnualExpensesCents: Long get() = annualCategoryExpensesCents - unbudgetedAnnualExpensesCents
}

/** Share of [tx] that counts in a year: own expense, refund or income that offsets the expenses. */
data class AnnualExpenseBooking(val tx: TransactionEntity, val amountCents: Long)

/**
 * What was spent in a year in one annual category. All [netExpenseCents] add up to the pool's annual expenses, those of
 * savings categories ([isSavings]) to its [AnnualPoolBreakdown.investedSavingsCents].
 */
data class AnnualExpenseCategory(
    val categoryId: Long,
    val hasAnnualBudget: Boolean,
    val netExpenseCents: Long,
    /** Newest first. */
    val bookings: List<AnnualExpenseBooking>,
    val isSavings: Boolean = false
)

data class MonthlyTrendPoint(
    val yearMonth: String,
    val label: String,
    val incomeCents: Long,
    val expenseCents: Long
)

data class PlannedFreeMoneySummary(
    val plannedFixedIncomeCents: Long = 0L,
    val plannedFixedExpensesCents: Long = 0L,
    val plannedMonthlyBudgetsCents: Long = 0L,
    val extraAllocatedMonthlyCents: Long = 0L,
    val budgetSpentCents: Long = 0L,
    val unbudgetedSpentCents: Long = 0L,
    val excessRefundCents: Long = 0L,
    /** Minus of the month before that this month takes over (>= 0). */
    val carriedDeficitCents: Long = 0L,
    /** Whether a minus of the month before could be taken over: the switch is shown then, also when it is off. */
    val previousMonthDeficitCents: Long = 0L,
    val carryDeficitEnabled: Boolean = true
) {
    val plannedFreeCents: Long get() = plannedFixedIncomeCents - plannedFixedExpensesCents
    /** Positive when monthly budget limits exceed [plannedFreeCents] ("drüber"), negative when below ("drunter"). */
    val budgetsVsPlannedFreeDeltaCents: Long get() = plannedMonthlyBudgetsCents - plannedFreeCents
    /** Unplanned buffer remaining from [plannedFreeCents] after subtracting monthly budget limits (>= 0). */
    val unplannedFreeCents: Long get() = (plannedFreeCents - plannedMonthlyBudgetsCents).coerceAtLeast(0L)
    /** Amount by which monthly budget limits exceed [plannedFreeCents] (>= 0). */
    val overPlannedBudgetsCents: Long get() = (plannedMonthlyBudgetsCents - plannedFreeCents).coerceAtLeast(0L)
    val netVariableSpentCents: Long
        get() = (budgetSpentCents + unbudgetedSpentCents - excessRefundCents).coerceAtLeast(0L)
    val remainingPlannedFreeCents: Long
        get() = plannedFreeCents - budgetSpentCents - unbudgetedSpentCents + excessRefundCents - carriedDeficitCents
}

data class YearToDateSummary(
    val year: Int,
    val fixedCostsCents: Long,
    val fixedIncomeCents: Long,
    val ongoingExpensesCents: Long,
    val ongoingIncomeCents: Long
) {
    val totalIncomeCents: Long get() = fixedIncomeCents + ongoingIncomeCents
    val totalExpensesCents: Long get() = fixedCostsCents + ongoingExpensesCents
    val netBalanceCents: Long get() = totalIncomeCents - totalExpensesCents
    val isSurplus: Boolean get() = netBalanceCents >= 0L
}

data class NextMonthForecast(
    val nextYearMonth: String,
    val expectedIncomeCents: Long,
    val expectedFixedExpensesCents: Long,
    val expectedBudgetsCents: Long,
    val expectedFreeCents: Long,
    /** Known share of costs that were spread over several months without a Fixposten, minus their refunds. */
    val expectedSpreadCents: Long = 0L
)

data class PlannerItem(
    val id: String,
    val title: String,
    val amountCents: Long,
    val divisor: Int = 1,
    val isIncome: Boolean = false,
    val isBudget: Boolean = false,
    val isEnabled: Boolean = true,
    val startYearMonth: String = "",
    val endYearMonth: String = ""
) {
    val effectiveCents: Long
        get() = if (!isEnabled) 0L else (amountCents / divisor.coerceAtLeast(1).toDouble()).roundToLong()

    fun isActiveInMonth(yearMonth: String): Boolean {
        if (!isEnabled) return false
        if (startYearMonth.isNotBlank() && yearMonth < startYearMonth) return false
        if (endYearMonth.isNotBlank() && yearMonth > endYearMonth) return false
        return true
    }
}

data class PlannerMonthPoint(
    val monthOffset: Int,
    val yearMonth: String,
    val shortLabel: String,
    val simulatedIncomeCents: Long,
    val simulatedExpensesCents: Long,
    val simulatedNetCents: Long,
    val simulatedCumulativeCents: Long,
    val baselineNetCents: Long,
    val baselineCumulativeCents: Long
)

data class PlannerProjection(
    val startYearMonth: String = DateUtils.currentYearMonth(),
    val startingWealthCents: Long = 0L,
    val horizonMonths: Int = 12,
    val points: List<PlannerMonthPoint> = emptyList(),
    val hasBaselineDifference: Boolean = false
) {
    val endSimulatedWealthCents: Long
        get() = points.lastOrNull()?.simulatedCumulativeCents ?: startingWealthCents
    val endBaselineWealthCents: Long
        get() = points.lastOrNull()?.baselineCumulativeCents ?: startingWealthCents
    val cumulativeSimulatedDeltaCents: Long
        get() = endSimulatedWealthCents - startingWealthCents
    val differenceToBaselineCents: Long
        get() = endSimulatedWealthCents - endBaselineWealthCents
}

data class PlannerResult(
    val totalIncomeCents: Long,
    val totalFixedExpensesCents: Long,
    val totalBudgetsCents: Long,
    val netBalanceCents: Long,
    val isInDeficit: Boolean,
    val recommendations: List<String>
)
