package com.example.domain

import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isProratedFixedShare
import com.example.domain.MonthlyTotalCalculations.CategoryPeriodNet
import kotlin.math.max

/**
 * Looking back and ahead: six-month trend, forecast for the next month and the year-to-date summary.
 * Builds on the month totals of [MonthlyTotalCalculations].
 */
object TrendAndForecastCalculations {

    fun computeTrends(
        selectedYearMonth: String,
        fixedItems: List<FixedItemEntity>,
        transactions: List<TransactionEntity>,
        categories: List<CategoryEntity> = emptyList(),
        budgets: List<BudgetEntity> = emptyList(),
        iouShares: List<IouShareEntity> = emptyList()
    ): List<MonthlyTrendPoint> {
        return (-5..0).map { offset ->
            val ym = DateUtils.addMonths(selectedYearMonth, offset)
            val income = MonthlyTotalCalculations.computeMonthlyIncomeCents(ym, fixedItems, transactions, categories, budgets, iouShares)
            val fixedExp = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents(ym, fixedItems, transactions, iouShares)
            val monthlyNets = MonthlyTotalCalculations.computeMonthlyVariableCategoryNets(ym, transactions, categories, budgets, iouShares)
            val varNetExp = monthlyNets.values.sumOf { it.netExpenseCents }
            val excessRefunds = monthlyNets.values.sumOf { it.excessRefundCents }
            MonthlyTrendPoint(
                yearMonth = ym,
                label = DateUtils.formatShortMonthGerman(DateUtils.monthOf(ym)),
                incomeCents = income,
                expenseCents = (fixedExp + varNetExp - excessRefunds).coerceAtLeast(0L)
            )
        }
    }

    /**
     * Forecast for the month after [selectedYearMonth]. Payments already known for that month replace the plan, exactly
     * like the Overview will count them: an inspection that cost 600 instead of 240 EUR stays at 50 EUR per month.
     * The same goes for incomes spread over several months and for refunds of spread expenses.
     */
    fun computeNextMonthForecast(
        selectedYearMonth: String,
        fixedItems: List<FixedItemEntity>,
        budgets: List<BudgetEntity>,
        transactions: List<TransactionEntity> = emptyList(),
        categories: List<CategoryEntity> = emptyList(),
        allocations: List<BudgetAllocationEntity> = emptyList(),
        iouShares: List<IouShareEntity> = emptyList()
    ): NextMonthForecast {
        val nextYm = DateUtils.addMonths(selectedYearMonth, 1)
        val fixedIncome = MonthlyTotalCalculations.computeMonthlyFixedIncomeCents(nextYm, fixedItems, transactions, iouShares)
        val expectedFixed = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents(nextYm, fixedItems, transactions, iouShares)

        // Shares of spread bookings are already known, netted per category like the Overview will do it
        val spreadNets = MonthlyTotalCalculations.computeMonthlyVariableCategoryNets(
            nextYm, transactions, categories, budgets, iouShares, spreadOnly = true
        )
        val expectedIncome = fixedIncome + spreadNets.values.sumOf { it.netIncomeCents }
        val monthlyBudgets = budgets.filter { it.period == BudgetPeriod.MONTHLY }
        val budgetedCategoryIds = monthlyBudgets.map { it.categoryId }.toSet()
        // Budgets cover variable spending only (Fixposten are already counted in expectedFixed)
        val expectedBudgets = monthlyBudgets.sumOf { budget ->
            val extraAllocated = allocations
                .filter { BudgetCalculations.allocationAppliesTo(it, budget, nextYm) }
                .sumOf { it.amountCents }
            max(budget.limitCents + extraAllocated, spreadNets[budget.categoryId]?.netExpenseCents ?: 0L)
        }
        // Spread costs in a budgeted category are part of that budget
        val (budgetedNets, unbudgetedNets) = spreadNets.values.partition { it.categoryId in budgetedCategoryIds }
        val expectedSpread = MonthlyTotalCalculations.signedNetExpenseCents(unbudgetedNets)
        val expectedFree = expectedIncome - expectedFixed - expectedBudgets - expectedSpread +
            budgetedNets.sumOf { it.excessRefundCents }
        return NextMonthForecast(
            nextYearMonth = nextYm,
            expectedIncomeCents = expectedIncome,
            expectedFixedExpensesCents = expectedFixed,
            expectedBudgetsCents = expectedBudgets,
            expectedFreeCents = expectedFree,
            expectedSpreadCents = expectedSpread.coerceAtLeast(0L)
        )
    }

    fun computeYearToDateSummary(
        year: Int,
        transactions: List<TransactionEntity>,
        iouShares: List<IouShareEntity> = emptyList()
    ): YearToDateSummary {
        val visibleTransactions = transactions.filter { !it.isHidden }
        val (frontedByExp, repaidByInc) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        val coverageKeys = FixedItemCalculations.realFixedCoverageKeys(visibleTransactions)
        val eligibleTx = visibleTransactions.filter {
            !it.isProratedFixedShare && !FixedItemCalculations.isSupersededAutoPlaceholder(it, coverageKeys)
        }
        val fixedCosts = eligibleTx
            .filter { it.type == TransactionType.EXPENSE && it.fixedItemId != null && DateUtils.yearOf(it.yearMonth) == year }
            .sumOf { BookingImpactCalculations.effectiveOwnExpenseCents(it, frontedByExp[it.id] ?: 0L) }
        val fixedIncome = eligibleTx
            .filter { it.type == TransactionType.INCOME && it.fixedItemId != null }
            .sumOf { BookingImpactCalculations.incomeImpactForYear(it, year, repaidByInc[it.id] ?: 0L) }
        val refundShares = BookingImpactCalculations.buildRefundShares(eligibleTx, iouShares)

        val varExpByCat = mutableMapOf<Long?, Long>()
        val varRefByCat = mutableMapOf<Long?, Long>()
        val varIncByCat = mutableMapOf<Long?, Long>()
        val varKeys = mutableSetOf<Long?>()
        for (tx in eligibleTx) {
            if (tx.fixedItemId != null) continue
            val catId = tx.categoryId
            when (tx.type) {
                TransactionType.EXPENSE -> {
                    val impact = BookingImpactCalculations.expenseImpactForYear(tx, year, frontedByExp[tx.id] ?: 0L)
                    if (impact > 0L) {
                        varKeys.add(catId)
                        varExpByCat[catId] = (varExpByCat[catId] ?: 0L) + impact
                    }
                }
                TransactionType.REFUND -> {
                    val share = BookingImpactCalculations.refundShareOf(tx, refundShares)
                    val impact = BookingImpactCalculations.refundImpactForYear(tx, year, share)
                    if (impact > 0L) {
                        varKeys.add(catId)
                        varRefByCat[catId] = (varRefByCat[catId] ?: 0L) + impact
                    }
                    val excess = BookingImpactCalculations.refundExcessForYear(tx, year, share)
                    if (excess > 0L) {
                        varKeys.add(null)
                        varIncByCat[null] = (varIncByCat[null] ?: 0L) + excess
                    }
                }
                TransactionType.INCOME -> {
                    val ownInc = BookingImpactCalculations.incomeImpactForYear(tx, year, repaidByInc[tx.id] ?: 0L)
                    if (ownInc > 0L) {
                        varKeys.add(catId)
                        varIncByCat[catId] = (varIncByCat[catId] ?: 0L) + ownInc
                    }
                }
            }
        }
        val varNets = varKeys.map { catId ->
            CategoryPeriodNet(
                categoryId = catId,
                grossExpenseCents = varExpByCat[catId] ?: 0L,
                refundCents = varRefByCat[catId] ?: 0L,
                variableIncomeCents = varIncByCat[catId] ?: 0L
            )
        }
        val ongoingExpenses = (
            varNets.sumOf { it.netExpenseCents } -
                varNets.sumOf { it.excessRefundCents }
            ).coerceAtLeast(0L)
        val ongoingIncome = varNets.sumOf { it.netIncomeCents }

        return YearToDateSummary(
            year = year,
            fixedCostsCents = fixedCosts,
            fixedIncomeCents = fixedIncome,
            ongoingExpensesCents = ongoingExpenses,
            ongoingIncomeCents = ongoingIncome
        )
    }
}
