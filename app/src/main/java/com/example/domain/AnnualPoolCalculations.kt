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
     * - net expenses in ANNUAL categories (e.g. Urlaub) across the selected year
     * - partial allocations already transferred onto specific budgets!
     * Saved amounts (MonthlySavingsEntity) are deliberately PROTECTED and NOT part of free annual money.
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
        val (frontedByExp, repaidByInc) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        val refundShares = BookingImpactCalculations.buildRefundShares(visibleTransactions)
        val annualCatIds = MonthlyTotalCalculations.annualScopedCategoryIds(categories, budgets)
        val monthlyBudgetCatIds = budgets
            .filter { it.period == BudgetPeriod.MONTHLY }
            .map { it.categoryId }
            .toSet()
        val annualBudgetedCatIds = budgets
            .filter { it.period == BudgetPeriod.ANNUAL }
            .map { it.categoryId }
            .toSet()

        val savingsByMonth = monthlySavings.associateBy { it.yearMonth }
        val currentYear = DateUtils.yearOf(currentYearMonth)
        // Completed past years accrue all active months in that year; the current year accrues only up to currentYearMonth
        // so future-dated bookings don't prematurely pull next month's planned salary surplus into today's free pool.
        val maxAccrualYm: String? = when {
            year < currentYear -> "$year-12"
            year == currentYear -> currentYearMonth
            else -> null
        }
        val activeMonthsInYear = mutableSetOf<String>()
        if (maxAccrualYm != null) {
            fun addIfEligible(ym: String) {
                if (ym.matches(BookingImpactCalculations.ymRegex) && DateUtils.yearOf(ym) == year && ym <= maxAccrualYm) {
                    activeMonthsInYear.add(ym)
                }
            }
            for (tx in visibleTransactions) {
                addIfEligible(tx.yearMonth)
                if (tx.type == TransactionType.REFUND) {
                    BookingImpactCalculations.refundEffectMonths(tx, BookingImpactCalculations.refundShareOf(tx, refundShares)).forEach(::addIfEligible)
                }
                BookingImpactCalculations.incomeSpread(tx)?.let { spread -> BookingImpactCalculations.spreadMonths(spread).forEach(::addIfEligible) }
                if (tx.type == TransactionType.EXPENSE &&
                    tx.allocationMode != ExpenseAllocationMode.SINGLE_MONTH &&
                    (tx.categoryId == null || tx.categoryId !in annualCatIds)
                ) {
                    val startYm = tx.spreadStartYearMonth.ifBlank { tx.yearMonth }
                    val count = if (tx.allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) {
                        12
                    } else {
                        tx.spreadMonthsCount.coerceIn(1, 60)
                    }
                    for (i in 0 until count) {
                        addIfEligible(DateUtils.addMonths(startYm, i))
                    }
                }
            }
            for (saving in monthlySavings) {
                if (saving.savedCents > 0L) {
                    addIfEligible(saving.yearMonth)
                }
            }
            if (year == currentYear) {
                activeMonthsInYear.add(currentYearMonth)
            }
        }

        var accumulatedSurplus = 0L
        var negativeBudgetCredits = 0L
        for (ym in activeMonthsInYear) {
            val income = MonthlyTotalCalculations.computeMonthlyIncomeCents(ym, fixedItems, transactions, categories, budgets, iouShares)
            val fixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents(ym, fixedItems, transactions)
            val monthlyNets = MonthlyTotalCalculations.computeMonthlyVariableCategoryNets(ym, visibleTransactions, categories, budgets, iouShares)
            val varNetExp = monthlyNets.values.sumOf { it.netExpenseCents }
            val excessRefunds = monthlyNets.values.sumOf { it.excessRefundCents }
            val saved = savingsByMonth[ym]?.savedCents ?: 0L

            if (ym < currentYearMonth && monthlyBudgetCatIds.isNotEmpty()) {
                // Completed month: any monthly budget that ended negative (refunds/credits > expenses)
                // transfers its credit directly into the yearly budget pool without double-counting.
                val budgetedNets = monthlyNets.filterKeys { it != null && it in monthlyBudgetCatIds }.values
                val budgetExcessRefunds = budgetedNets.sumOf { it.excessRefundCents }
                val budgetExcessIncome = budgetedNets.sumOf { it.netIncomeCents }
                val monthBudgetCredit = budgetExcessRefunds + budgetExcessIncome
                negativeBudgetCredits += monthBudgetCredit

                val regularIncome = (income - budgetExcessIncome).coerceAtLeast(0L)
                val unbudgetedExcessRefunds = excessRefunds - budgetExcessRefunds
                val monthNet = regularIncome - fixedExp - varNetExp + unbudgetedExcessRefunds
                accumulatedSurplus += monthNet - saved
            } else {
                val monthNet = income - fixedExp - varNetExp + excessRefunds
                accumulatedSurplus += monthNet - saved
            }
        }
        // A month in the red and saving more than was left over both use up money of the pool; the pool itself
        // never goes below zero
        accumulatedSurplus = accumulatedSurplus.coerceAtLeast(0L)

        // Per-category net offsetting across all ANNUAL-scoped categories in this year
        val annualExpByCat = mutableMapOf<Long, Long>()
        val annualRefByCat = mutableMapOf<Long, Long>()
        val annualIncByCat = mutableMapOf<Long, Long>()
        val annualActiveCats = mutableSetOf<Long>()
        var adHocAnnualIncome = 0L

        for (tx in visibleTransactions) {
            if (tx.fixedItemId != null) continue
            val catId = tx.categoryId
            if (catId != null && catId in annualCatIds) {
                when (tx.type) {
                    TransactionType.EXPENSE -> {
                        val impact = BookingImpactCalculations.expenseImpactForYear(tx, year, frontedByExp[tx.id] ?: 0L)
                        if (impact > 0L) {
                            annualActiveCats.add(catId)
                            annualExpByCat[catId] = (annualExpByCat[catId] ?: 0L) + impact
                        }
                    }
                    TransactionType.REFUND -> {
                        val impact = BookingImpactCalculations.refundImpactForYear(tx, year, BookingImpactCalculations.refundShareOf(tx, refundShares))
                        if (impact > 0L) {
                            annualActiveCats.add(catId)
                            annualRefByCat[catId] = (annualRefByCat[catId] ?: 0L) + impact
                        }
                    }
                    TransactionType.INCOME -> {
                        val ownInc = BookingImpactCalculations.incomeImpactForYear(tx, year, repaidByInc[tx.id] ?: 0L)
                        if (!BookingImpactCalculations.isAssignedToSavingsGoal(tx) && ownInc > 0L) {
                            annualActiveCats.add(catId)
                            annualIncByCat[catId] = (annualIncByCat[catId] ?: 0L) + ownInc
                        }
                    }
                }
            } else if (tx.type == TransactionType.INCOME &&
                !BookingImpactCalculations.isAssignedToSavingsGoal(tx) &&
                tx.incomeAllocationScope == IncomeAllocationScope.ANNUAL
            ) {
                adHocAnnualIncome += BookingImpactCalculations.incomeImpactForYear(tx, year, repaidByInc[tx.id] ?: 0L)
            }
        }

        val annualCatNets = annualActiveCats.associateWith { catId ->
            CategoryPeriodNet(
                categoryId = catId,
                grossExpenseCents = annualExpByCat[catId] ?: 0L,
                refundCents = annualRefByCat[catId] ?: 0L,
                variableIncomeCents = annualIncByCat[catId] ?: 0L
            )
        }

        val annualScopedVariableIncome = annualCatNets.values.sumOf { it.netIncomeCents } + adHocAnnualIncome
        val netAnnualCategoryExpenses = (
            annualCatNets.values.sumOf { it.netExpenseCents } -
                annualCatNets.values.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)

        val unbudgetedAnnualNets = annualCatNets.filterKeys { it !in annualBudgetedCatIds }.values
        val netUnbudgetedAnnual = (
            unbudgetedAnnualNets.sumOf { it.netExpenseCents } -
                unbudgetedAnnualNets.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)

        val transferredToBudgets = allocations
            .filter { it.year == year }
            .sumOf { it.amountCents }

        val freeYearMoney = (
            accumulatedSurplus +
                negativeBudgetCredits +
                annualScopedVariableIncome -
                netAnnualCategoryExpenses -
                transferredToBudgets
            ).coerceAtLeast(0L)

        return AnnualPoolBreakdown(
            freeYearMoneyCents = freeYearMoney,
            annualScopedIncomeCents = annualScopedVariableIncome,
            annualCategoryExpensesCents = netAnnualCategoryExpenses,
            unbudgetedAnnualExpensesCents = netUnbudgetedAnnual,
            negativeBudgetCreditsCents = negativeBudgetCredits
        )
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
