package com.example.domain

import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.IouShareEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.BookingImpactCalculations.RefundShare
import com.example.domain.MonthlyTotalCalculations.CategoryPeriodNet

/**
 * The annual pool ("Freies Geld dieses Jahr") and its breakdown, plus the total saved in a year.
 * Builds on the month totals of [MonthlyTotalCalculations].
 */
object AnnualPoolCalculations {

    /**
     * Computes "Freies Geld dieses Jahr" and its transparent annual breakdown:
     * = Sum of monthly surpluses in the selected year (Monthly Income - Fixed - Monthly Variable Expenses + Monthly Refunds - Saved Amount)
     * + net variable incomes allocated to ANNUAL scope or an ANNUAL category (e.g. Zinsen, Verkäufe (Jahr))
     * - net expenses in ANNUAL categories (e.g. Urlaub) across the selected year, except savings categories: money put
     *   into a savings plan is not spent
     * - partial allocations already transferred onto specific budgets!
     * Saved amounts (MonthlySavingsEntity) are deliberately PROTECTED and NOT part of free annual money.
     * The result is negative when the year cost more than it brought in.
     */
    fun computeAnnualPoolBreakdown(
        year: Int,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        monthlySavings: List<MonthlySavingsEntity>,
        allocations: List<BudgetAllocationEntity>,
        categories: List<CategoryEntity> = emptyList(),
        budgets: List<BudgetEntity> = emptyList(),
        currentYearMonth: String = DateUtils.currentYearMonth(),
        iouShares: List<IouShareEntity> = emptyList()
    ): AnnualPoolBreakdown {
        val visibleTransactions = transactions.filter { !it.isHidden }
        val annualCatIds = MonthlyTotalCalculations.annualScopedCategoryIds(categories, budgets)
        val monthlyBudgetCatIds = budgets.filter { it.period == BudgetPeriod.MONTHLY }.map { it.categoryId }.toSet()
        val annualBudgetedCatIds = budgets.filter { it.period == BudgetPeriod.ANNUAL }.map { it.categoryId }.toSet()
        val savingsByMonth = monthlySavings.associateBy { it.yearMonth }

        var accumulatedSurplus = 0L
        var negativeBudgetCredits = 0L
        for (ym in accrualMonths(year, currentYearMonth, visibleTransactions, monthlySavings, annualCatIds, iouShares)) {
            // Income and fixed costs need the hidden bookings too: a removed auto-booking means nothing is due
            val income = MonthlyTotalCalculations.computeMonthlyIncomeCents(
                ym, fixedItems, transactions, categories, budgets, iouShares
            )
            val fixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents(ym, fixedItems, transactions, iouShares)
            val monthlyNets = MonthlyTotalCalculations.computeMonthlyVariableCategoryNets(
                ym, visibleTransactions, categories, budgets, iouShares
            )
            val credit = if (ym < currentYearMonth && monthlyBudgetCatIds.isNotEmpty()) {
                budgetCredit(monthlyNets, monthlyBudgetCatIds)
            } else {
                null
            }
            negativeBudgetCredits += credit?.totalCents ?: 0L
            accumulatedSurplus += monthSurplus(income, fixedExp, monthlyNets, credit) - (savingsByMonth[ym]?.savedCents ?: 0L)
        }

        // Per-category net offsetting across all ANNUAL-scoped categories in this year
        val annualCatNets = MonthlyTotalCalculations.annualCategoryNets(
            MonthlyTotalCalculations.Period.Year(year), transactions, iouShares, annualCatIds
        )
        val annualScopedVariableIncome = annualCatNets.values.sumOf { it.netIncomeCents } +
            annualScopedIncomeOutsideAnnualCategories(year, transactions, iouShares, annualCatIds)
        val savingsCatIds = MonthlyTotalCalculations.savingsCategoryIds(categories)
        val (savingsNets, expenseNets) = annualCatNets.entries.partition { it.key in savingsCatIds }
        val investedSavings = MonthlyTotalCalculations.signedNetExpenseCents(savingsNets.map { it.value })
        val netAnnualCategoryExpenses = MonthlyTotalCalculations.signedNetExpenseCents(expenseNets.map { it.value })
        val netUnbudgetedAnnual = MonthlyTotalCalculations.signedNetExpenseCents(
            expenseNets.filter { it.key !in annualBudgetedCatIds }.map { it.value }
        )
        val transferredToBudgets = allocations.filter { it.year == year }.sumOf { it.amountCents }

        val freeYearMoney = accumulatedSurplus +
            negativeBudgetCredits +
            annualScopedVariableIncome -
            netAnnualCategoryExpenses -
            transferredToBudgets

        return AnnualPoolBreakdown(
            freeYearMoneyCents = freeYearMoney,
            annualScopedIncomeCents = annualScopedVariableIncome,
            annualCategoryExpensesCents = netAnnualCategoryExpenses,
            unbudgetedAnnualExpensesCents = netUnbudgetedAnnual,
            negativeBudgetCreditsCents = negativeBudgetCredits,
            investedSavingsCents = investedSavings,
            transferredToBudgetsCents = transferredToBudgets
        )
    }

    /**
     * Months of [year] whose surplus goes into the pool: months with a booking or with an effect of one (refund
     * months, spread incomes, spread expenses outside annual categories), months with a saved amount, and the
     * current month. Completed past years accrue all active months in that year; the current year accrues only up to
     * [currentYearMonth] so future-dated bookings don't prematurely pull next month's planned salary surplus into
     * today's free pool. Future years accrue nothing.
     */
    private fun accrualMonths(
        year: Int,
        currentYearMonth: String,
        visibleTransactions: List<TransactionEntity>,
        monthlySavings: List<MonthlySavingsEntity>,
        annualCatIds: Set<Long>,
        iouShares: List<IouShareEntity>
    ): Set<String> {
        val currentYear = DateUtils.yearOf(currentYearMonth)
        val maxAccrualYm = when {
            year < currentYear -> "$year-12"
            year == currentYear -> currentYearMonth
            else -> return emptySet()
        }
        val refundShares = BookingImpactCalculations.buildRefundShares(visibleTransactions, iouShares)
        val touchedMonths = visibleTransactions.flatMap { monthsWithEffect(it, refundShares, annualCatIds) } +
            monthlySavings.filter { it.savedCents > 0L }.map { it.yearMonth }
        val months = touchedMonths.filterTo(linkedSetOf()) {
            it.matches(BookingImpactCalculations.ymRegex) && DateUtils.yearOf(it) == year && it <= maxAccrualYm
        }
        if (year == currentYear) months.add(currentYearMonth)
        return months
    }

    /** The booking month of [tx] and every other month it affects. */
    private fun monthsWithEffect(
        tx: TransactionEntity,
        refundShares: Map<Long, RefundShare>,
        annualCatIds: Set<Long>
    ): List<String> {
        val months = mutableListOf(tx.yearMonth)
        if (tx.type == TransactionType.REFUND) {
            val share = BookingImpactCalculations.refundShareOf(tx, refundShares)
            months += BookingImpactCalculations.refundEffectMonths(tx, share)
        }
        BookingImpactCalculations.incomeSpread(tx)?.let { months += BookingImpactCalculations.spreadMonths(it) }
        // Spread expenses in annual categories belong to the year, not to the months they are spread over
        if (tx.type == TransactionType.EXPENSE &&
            tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH &&
            tx.categoryId !in annualCatIds
        ) {
            val startYm = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
            val count = if (tx.allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) 12 else tx.spreadMonthsCount.coerceIn(1, 60)
            months += BookingImpactCalculations.spreadMonths(startYm to count)
        }
        return months
    }

    /** Credit of the monthly budgets in a completed month: what refunds and income brought in beyond the expenses. */
    private class BudgetCredit(val excessRefundCents: Long, val excessIncomeCents: Long) {
        val totalCents: Long get() = excessRefundCents + excessIncomeCents
    }

    /**
     * Completed month: any monthly budget that ended negative (refunds/credits > expenses) transfers its credit
     * directly into the yearly budget pool without double-counting.
     */
    private fun budgetCredit(monthlyNets: Map<Long?, CategoryPeriodNet>, monthlyBudgetCatIds: Set<Long>): BudgetCredit {
        val budgetedNets = monthlyNets.filterKeys { it != null && it in monthlyBudgetCatIds }.values
        return BudgetCredit(
            excessRefundCents = budgetedNets.sumOf { it.excessRefundCents },
            excessIncomeCents = budgetedNets.sumOf { it.netIncomeCents }
        )
    }

    /**
     * What a month leaves over before saving: income - fixed costs - net variable expenses + refunds beyond expenses.
     * The [credit] of its budgets (completed months only) is counted separately, so it is taken out here.
     */
    private fun monthSurplus(
        income: Long,
        fixedExp: Long,
        monthlyNets: Map<Long?, CategoryPeriodNet>,
        credit: BudgetCredit?
    ): Long {
        val variableExpenses = monthlyNets.values.sumOf { it.netExpenseCents }
        val excessRefunds = monthlyNets.values.sumOf { it.excessRefundCents }
        if (credit == null) return income - fixedExp - variableExpenses + excessRefunds
        val regularIncome = (income - credit.excessIncomeCents).coerceAtLeast(0L)
        return regularIncome - fixedExp - variableExpenses + (excessRefunds - credit.excessRefundCents)
    }

    /**
     * Variable income outside of annual categories that the user assigned to the whole year (ANNUAL scope), without
     * income for savings goals.
     */
    private fun annualScopedIncomeOutsideAnnualCategories(
        year: Int,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity>,
        annualCatIds: Set<Long>
    ): Long {
        val repaidByInc = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions).second
        return transactions
            .filter {
                !it.isHidden && it.fixedItemId == null && it.type == TransactionType.INCOME &&
                    it.categoryId !in annualCatIds &&
                    !BookingImpactCalculations.isAssignedToSavingsGoal(it) &&
                    it.incomeAllocationScope == IncomeAllocationScope.ANNUAL
            }
            .sumOf { BookingImpactCalculations.incomeImpactForYear(it, year, repaidByInc[it.id] ?: 0L) }
    }

    fun computeFreeYearMoneyCents(
        year: Int,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        monthlySavings: List<MonthlySavingsEntity>,
        allocations: List<BudgetAllocationEntity>,
        categories: List<CategoryEntity> = emptyList(),
        budgets: List<BudgetEntity> = emptyList(),
        currentYearMonth: String = DateUtils.currentYearMonth(),
        iouShares: List<IouShareEntity> = emptyList()
    ): Long {
        return computeAnnualPoolBreakdown(
            year = year,
            fixedItems = fixedItems,
            transactions = transactions,
            monthlySavings = monthlySavings,
            allocations = allocations,
            categories = categories,
            budgets = budgets,
            currentYearMonth = currentYearMonth,
            iouShares = iouShares
        ).freeYearMoneyCents
    }

    fun computeTotalSavedInYearCents(
        year: Int,
        monthlySavings: List<MonthlySavingsEntity>,
        transactions: List<TransactionEntity> = emptyList()
    ): Long {
        val fromMonthly = monthlySavings
            .filter { DateUtils.yearOf(it.yearMonth) == year }
            .sumOf { it.savedCents }
        val costByIncome = IouAndLinkedCostCalculations.buildLinkedCostMaps(transactions).costByIncome
        val fromGoalIncomes = transactions
            .filter {
                !it.isHidden &&
                    BookingImpactCalculations.isAssignedToSavingsGoal(it) &&
                    DateUtils.yearOf(it.yearMonth) == year &&
                    it.amountCents > 0L
            }
            .sumOf { IouAndLinkedCostCalculations.netGoalCreditCents(it, costByIncome) }
        return fromMonthly + fromGoalIncomes
    }
}
