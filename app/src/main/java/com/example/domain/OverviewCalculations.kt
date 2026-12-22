package com.example.domain

import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IouShareEntity
import com.example.data.model.MonthSettingEntity
import com.example.data.model.TransactionEntity
import com.example.domain.MonthlyTotalCalculations.CategoryPeriodNet
import kotlin.math.roundToLong

private const val MAX_INDIVIDUAL_BUDGET_SEGMENTS = 4

/**
 * The overview of a month: income, fixed costs, budgets and free money with the bar segments, the daily
 * allowance and the planned free money. Builds on [MonthlyTotalCalculations] and [BudgetCalculations].
 */
object OverviewCalculations {

    fun computePlannedFreeMoneySummary(
        selectedYearMonth: String,
        fixedItems: List<FixedItemEntity>,
        overview: OverviewSummary,
        budgets: List<BudgetEntity> = emptyList(),
        allocations: List<BudgetAllocationEntity> = emptyList()
    ): PlannedFreeMoneySummary {
        val plannedIncome = fixedItems
            .filter { it.type == FixedItemType.INCOME && FixedItemCalculations.isFixedItemActiveInMonth(it, selectedYearMonth) }
            .sumOf { it.monthlyEquivalentCents() }
        val plannedFixed = fixedItems
            .filter { it.type == FixedItemType.EXPENSE && FixedItemCalculations.isFixedItemActiveInMonth(it, selectedYearMonth) }
            .sumOf { it.monthlyEquivalentCents() }
        val monthlyBudgets = budgets.filter { it.period == BudgetPeriod.MONTHLY }
        val plannedMonthlyBudgets = monthlyBudgets.sumOf { it.limitCents }
        val carry = overview.carriedDeficitCents
        val extraAllocatedMonthly = allocations
            .filter { alloc -> monthlyBudgets.any { BudgetCalculations.allocationAppliesTo(alloc, it, selectedYearMonth) } }
            .sumOf { it.amountCents }
        return PlannedFreeMoneySummary(
            plannedFixedIncomeCents = plannedIncome,
            plannedFixedExpensesCents = plannedFixed,
            plannedMonthlyBudgetsCents = plannedMonthlyBudgets,
            extraAllocatedMonthlyCents = extraAllocatedMonthly,
            budgetSpentCents = overview.budgetSpentCents,
            unbudgetedSpentCents = overview.unbudgetedVariableExpensesCents,
            excessRefundCents = overview.unbudgetedExcessRefundCents,
            carriedDeficitCents = carry
        )
    }

    /** How far back a minus can be carried from month to month. */
    private const val MAX_CARRY_MONTHS = 12

    /** Minus of a month and what of it reaches the next one. */
    data class Carry(
        /** Minus at the end of the month before [selectedYearMonth], with what it took over itself (>= 0). */
        val previousMonthDeficitCents: Long,
        /** What [selectedYearMonth] takes over: [previousMonthDeficitCents], or 0 when its switch is off. */
        val carriedCents: Long
    )

    /**
     * Minus that [selectedYearMonth] takes over from the month before: what that month spent beyond its money
     * ([availableOf], before any carry) plus what it took over itself, so a minus runs on until a month makes up
     * for it. A month without bookings ([availableOf] is null) passes the minus on unchanged: its planned values
     * were never real income or spending. Only completed months (before [currentYearMonth]) hand a minus on, months in [carryOffMonths] take
     * nothing over. "Freies Geld" of the year is not touched: the minus is part of it already.
     */
    fun computeCarry(
        selectedYearMonth: String,
        currentYearMonth: String,
        firstYearMonth: String?,
        carryOffMonths: Set<String>,
        availableOf: (String) -> Long?
    ): Carry {
        if (firstYearMonth == null || firstYearMonth >= selectedYearMonth) return Carry(0L, 0L)
        val earliest = DateUtils.addMonths(selectedYearMonth, -MAX_CARRY_MONTHS)
        var ym = maxOf(firstYearMonth, earliest)
        var carryInto = 0L
        var deficit = 0L
        while (ym < selectedYearMonth) {
            deficit = if (ym < currentYearMonth) (carryInto - (availableOf(ym) ?: 0L)).coerceAtLeast(0L) else 0L
            ym = DateUtils.addMonths(ym, 1)
            carryInto = if (ym in carryOffMonths) 0L else deficit
        }
        return Carry(previousMonthDeficitCents = deficit, carriedCents = carryInto)
    }

    /** Months whose switch "Minus übernehmen" is off: they take no minus over. */
    fun carryOffMonths(monthSettings: List<MonthSettingEntity>): Set<String> =
        monthSettings.filter { !it.carryDeficit }.mapTo(HashSet()) { it.yearMonth }

    /** The overview of a month together with the minus it took over, see [computeCarry]. */
    data class OverviewWithCarry(val overview: OverviewSummary, val carry: Carry)

    /**
     * [computeOverviewSummary] of [selectedYearMonth] with the minus of the months before taken over, the same way
     * for the app and the widget. [transactions] are the ones to calculate with (hidden bookings included: a
     * removed auto-booking means "not due this month"). Only months with a booking of their own can hand a minus on,
     * not those a spread booking merely reaches back into.
     */
    fun computeOverviewWithCarry(
        selectedYearMonth: String,
        currentYearMonth: String,
        carryOffMonths: Set<String>,
        financialMonthStartDay: Int,
        fixedItems: List<FixedItemEntity>,
        budgets: List<BudgetEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        allocations: List<BudgetAllocationEntity>,
        todayDateKey: Int,
        iouShares: List<IouShareEntity>
    ): OverviewWithCarry {
        fun overviewOf(ym: String, carriedDeficitCents: Long) = computeOverviewSummary(
            selectedYearMonth = ym,
            financialMonthStartDay = financialMonthStartDay,
            fixedItems = fixedItems,
            budgets = budgets,
            categories = categories,
            transactions = transactions,
            allocations = allocations,
            todayDateKey = todayDateKey,
            iouShares = iouShares,
            carriedDeficitCents = carriedDeficitCents
        )
        val bookedMonths = transactions.filter { !it.isHidden && it.yearMonth.matches(BookingImpactCalculations.ymRegex) }
            .mapTo(HashSet()) { it.yearMonth }
        val carry = computeCarry(selectedYearMonth, currentYearMonth, bookedMonths.minOrNull(), carryOffMonths) { ym ->
            if (ym in bookedMonths) overviewOf(ym, 0L).availableCents else null
        }
        return OverviewWithCarry(overviewOf(selectedYearMonth, carry.carriedCents), carry)
    }

    /**
     * The overview of [selectedYearMonth]: income, fixed costs, variable spending inside and outside of monthly
     * budgets, the free money with the bar segments, the annual categories of the month and the daily allowance.
     */
    fun computeOverviewSummary(
        selectedYearMonth: String,
        financialMonthStartDay: Int,
        fixedItems: List<FixedItemEntity>,
        budgets: List<BudgetEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        allocations: List<BudgetAllocationEntity>,
        todayDateKey: Int = DateUtils.currentDateKey(),
        iouShares: List<IouShareEntity> = emptyList(),
        carriedDeficitCents: Long = 0L
    ): OverviewSummary {
        val remainingDays = DateUtils.remainingDaysInFinancialMonth(selectedYearMonth, financialMonthStartDay, todayDateKey)
        val totalIncome = MonthlyTotalCalculations.computeMonthlyIncomeCents(
            selectedYearMonth, fixedItems, transactions, categories, budgets, iouShares
        )
        val fixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents(selectedYearMonth, fixedItems, transactions, iouShares)
        val monthlyProgress = BudgetCalculations.computeBudgetProgressList(
            budgets = budgets.filter { it.period == BudgetPeriod.MONTHLY },
            categories = categories,
            transactions = transactions,
            allocations = allocations,
            selectedYearMonth = selectedYearMonth,
            iouShares = iouShares
        )
        // Budgets only count variable bookings (Fixposten are already part of fixedExp)
        val budgetSpent = monthlyProgress.sumOf { it.netSpentCents }
        val monthlyNets = MonthlyTotalCalculations.computeMonthlyVariableCategoryNets(
            selectedYearMonth, transactions, categories, budgets, iouShares
        )
        val outside = spendingOutsideBudgets(monthlyNets, monthlyProgress.map { it.budget.categoryId }.toSet())
        val available = totalIncome - fixedExp - budgetSpent - outside.signedNetCents + outside.budgetedExcessRefundCents -
            carriedDeficitCents

        // Net annual-category expenses occurring in the selected month (informational badge only)
        val annualMonthNets = MonthlyTotalCalculations.annualCategoryNets(
            MonthlyTotalCalculations.Period.Month(selectedYearMonth),
            transactions,
            iouShares,
            MonthlyTotalCalculations.annualScopedCategoryIds(categories, budgets)
        )

        val spentBudgets = monthlyProgress.filter { it.netSpentCents > 0L }
        val segments = barSegments(fixedExp, spentBudgets, outside, available, carriedDeficitCents, selectedYearMonth)
        return OverviewSummary(
            selectedYearMonth = selectedYearMonth,
            remainingDays = remainingDays,
            totalMonthlyIncomeCents = totalIncome,
            fixedExpensesCents = fixedExp,
            budgetSpentCents = budgetSpent,
            unbudgetedVariableExpensesCents = outside.netCents,
            availableCents = available,
            segments = segments,
            annualCategoryExpensesInMonthCents =
                MonthlyTotalCalculations.signedNetExpenseCents(annualMonthNets.values).coerceAtLeast(0L),
            annualCategoryIdsInMonth = annualMonthNets.keys.toSet(),
            variableCategoryIds = segments.filter { it.id != "fixed" && it.id != "free" }
                .flatMap { it.categoryIds }
                .toSet(),
            variableExpenseSegments = variableExpenseSegments(spentBudgets, outside),
            unbudgetedExcessRefundCents = outside.allExcessRefundCents,
            dailyAvailableCents = dailyAllowanceCents(
                selectedYearMonth, remainingDays, available, fixedItems, todayDateKey, financialMonthStartDay
            ),
            carriedDeficitCents = carriedDeficitCents
        )
    }

    /**
     * Variable spending of a month outside of the monthly budgets, and the refunds that went beyond the expenses of
     * their category (inside or outside of budgets): such refunds add to the free money.
     */
    private class SpendingOutsideBudgets(
        /** Unbudgeted net expenses minus unbudgeted refunds beyond expenses; negative when those refunds are larger. */
        val signedNetCents: Long,
        /** Unbudgeted categories (null = without category) with net expenses or refunds beyond them. */
        val categoryIds: Set<Long?>,
        /** Refunds beyond the expenses of budgeted categories. */
        val budgetedExcessRefundCents: Long
    ) {
        val netCents: Long get() = signedNetCents.coerceAtLeast(0L)
        val allExcessRefundCents: Long get() = (-signedNetCents).coerceAtLeast(0L) + budgetedExcessRefundCents
    }

    private fun spendingOutsideBudgets(
        monthlyNets: Map<Long?, CategoryPeriodNet>,
        budgetedCategoryIds: Set<Long>
    ): SpendingOutsideBudgets {
        val budgetedNets = monthlyNets.filterKeys { it != null && it in budgetedCategoryIds }.values
        val unbudgetedNets = monthlyNets.filterKeys { it == null || it !in budgetedCategoryIds }.values
        return SpendingOutsideBudgets(
            signedNetCents = MonthlyTotalCalculations.signedNetExpenseCents(unbudgetedNets),
            categoryIds = unbudgetedNets
                .filter { it.netExpenseCents > 0L || it.excessRefundCents > 0L }
                .map { it.categoryId }
                .toSet(),
            budgetedExcessRefundCents = budgetedNets.sumOf { it.excessRefundCents }
        )
    }

    /**
     * The bar of the month: fixed costs, the first spent budgets one by one, everything else that was spent, and
     * what is still free.
     */
    private fun barSegments(
        fixedExp: Long,
        spentBudgets: List<BudgetProgress>,
        outside: SpendingOutsideBudgets,
        available: Long,
        carriedDeficitCents: Long = 0L,
        selectedYearMonth: String = ""
    ): List<BarSegment> {
        val segments = mutableListOf<BarSegment>()
        if (carriedDeficitCents > 0L) {
            val previous = DateUtils.formatMonthYearGerman(DateUtils.addMonths(selectedYearMonth, -1))
            segments.add(
                BarSegment(id = "carry", label = "Minus aus $previous", amountCents = carriedDeficitCents, colorHex = "#EF4444", targetTab = 1)
            )
        }
        if (fixedExp > 0L) {
            segments.add(BarSegment(id = "fixed", label = "Fixkosten", amountCents = fixedExp, colorHex = "#857AF5", targetTab = 2))
        }
        // Only money that is really spent; the unspent rest of a budget is still part of "Frei".
        // The first budgets are shown individually, all further ones together with
        // the unbudgeted spending as "Weitere Ausgaben".
        spentBudgets.take(MAX_INDIVIDUAL_BUDGET_SEGMENTS).forEach { segments.add(budgetSegment(it)) }
        val restBudgets = spentBudgets.drop(MAX_INDIVIDUAL_BUDGET_SEGMENTS)
        val otherExpenses = restBudgets.sumOf { it.netSpentCents } + outside.netCents
        if (otherExpenses > 0L) {
            val restCategoryIds = restBudgets.map { it.budget.categoryId }.toSet()
            segments.add(
                BarSegment(
                    id = "other",
                    label = "Weitere Ausgaben",
                    amountCents = otherExpenses,
                    colorHex = "#F59E0B",
                    targetTab = 3,
                    categoryIds = if (outside.netCents > 0L) restCategoryIds + outside.categoryIds else restCategoryIds
                )
            )
        }
        if (available > 0L) {
            segments.add(BarSegment(id = "free", label = "Frei", amountCents = available, colorHex = "#34D3C5", targetTab = 1))
        }
        return segments
    }

    /** Variable expenses only: every spent budget (largest first) and the unbudgeted spending. */
    private fun variableExpenseSegments(
        spentBudgets: List<BudgetProgress>,
        outside: SpendingOutsideBudgets
    ): List<BarSegment> {
        val budgetSegments = spentBudgets.sortedByDescending { it.netSpentCents }.map(::budgetSegment)
        if (outside.netCents <= 0L) return budgetSegments
        return budgetSegments + BarSegment(
            id = "unbudgeted",
            label = "Weitere Ausgaben",
            amountCents = outside.netCents,
            colorHex = "#94A3B8",
            targetTab = 3,
            categoryIds = outside.categoryIds
        )
    }

    private fun budgetSegment(progress: BudgetProgress) = BarSegment(
        id = "budget_${progress.budget.id}",
        label = progress.budget.name,
        amountCents = progress.netSpentCents,
        colorHex = progress.budget.colorHex,
        targetTab = 3,
        targetBudgetId = progress.budget.id,
        categoryIds = setOf(progress.budget.categoryId)
    )

    /**
     * Free money per day that is left in the financial month, today included: 0 for past months and when nothing
     * is free.
     */
    private fun dailyAllowanceCents(
        selectedYearMonth: String,
        remainingDays: Int,
        available: Long,
        fixedItems: List<FixedItemEntity>,
        todayDateKey: Int,
        financialMonthStartDay: Int
    ): Long {
        val todayYm = yearMonthOfDateKey(todayDateKey)
        if (selectedYearMonth < todayYm) return 0L
        val isCurrentMonth = selectedYearMonth == todayYm
        // remainingDays counts the days after today; a future month has no "today" in it, all its days are left already
        val inclusiveDaysLeft = (if (isCurrentMonth) remainingDays + 1 else remainingDays).coerceAtLeast(1)
        // With a month start other than the 1st the days run until the day before the next start: the money for
        // them has to follow the same period (Fixposten belong to the period in which they are due)
        val periodMoney = if (isCurrentMonth) {
            available + financialPeriodFixedAdjustment(fixedItems, todayDateKey, financialMonthStartDay)
        } else {
            available
        }
        if (periodMoney <= 0L) return 0L
        return (periodMoney / inclusiveDaysLeft.toDouble()).roundToLong()
    }

    private fun yearMonthOfDateKey(dateKey: Int): String =
        DateUtils.formatYearMonthKey(dateKey / 10000, (dateKey / 100) % 100)

    /**
     * Correction of the calendar month's free money to the financial period of [todayDateKey] (month start
     * [startDay], e.g. payday on the 15th). Before the start day the period ends this month: Fixposten due from the
     * start day on already belong to the next period. From the start day on the period reaches into next month:
     * that month's Fixposten due before the start day are paid from today's money. 0 for a month start on the 1st.
     */
    internal fun financialPeriodFixedAdjustment(fixedItems: List<FixedItemEntity>, todayDateKey: Int, startDay: Int): Long {
        val start = startDay.coerceIn(1, 28)
        if (start == 1) return 0L
        val todayYm = yearMonthOfDateKey(todayDateKey)
        val today = todayDateKey % 100
        fun signed(item: FixedItemEntity): Long =
            if (item.type == FixedItemType.INCOME) item.monthlyEquivalentCents() else -item.monthlyEquivalentCents()
        return if (today < start) {
            -fixedItems.filter { FixedItemCalculations.isFixedItemActiveInMonth(it, todayYm) && it.dayOfMonth >= start }.sumOf(::signed)
        } else {
            val nextYm = DateUtils.addMonths(todayYm, 1)
            fixedItems.filter { FixedItemCalculations.isFixedItemActiveInMonth(it, nextYm) && it.dayOfMonth < start }.sumOf(::signed)
        }
    }
}
