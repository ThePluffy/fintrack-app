package com.example.viewmodel

import com.example.data.model.FixedItemEntity
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.PlannerCalculations
import com.example.domain.PlannerItem

/**
 * What-if planner sandbox of [FinanzKompassViewModel]: planner items, horizon and the computed projection.
 */
interface PlannerActions : ViewModelCore {

    // --- What-If Planner Sandbox ---

    fun initializePlannerFromCurrentData() {
        val state = uiState.value
        val items = mutableListOf<PlannerItem>()
        // The plan starts today: Fixposten active now or starting later (they count from their start month on);
        // ended ones are left out
        val activeYm = DateUtils.currentYearMonth()
        fun relevant(f: FixedItemEntity): Boolean =
            FixedItemCalculations.isFixedItemActiveInMonth(f, activeYm) ||
                (f.isActive && f.startYearMonth.isNotBlank() && f.startYearMonth > activeYm)
        state.fixedIncomeItems.filter { relevant(it) }.forEach { f ->
            items.add(
                PlannerItem(
                    id = "inc_${f.id}",
                    title = f.title,
                    amountCents = f.monthlyEquivalentCents(),
                    divisor = 1,
                    isIncome = true,
                    startYearMonth = f.startYearMonth,
                    endYearMonth = FixedItemCalculations.effectiveEndYearMonth(f).orEmpty()
                )
            )
        }
        state.fixedExpenseItems.filter { relevant(it) }.forEach { f ->
            items.add(
                PlannerItem(
                    id = "fix_${f.id}",
                    title = f.title,
                    amountCents = f.monthlyEquivalentCents(),
                    divisor = 1,
                    isIncome = false,
                    startYearMonth = f.startYearMonth,
                    endYearMonth = FixedItemCalculations.effectiveEndYearMonth(f).orEmpty()
                )
            )
        }
        // Budgets cover recurring monthly variable spending only (use baseLimitCents so one-off allocations don't skew permanent simulation)
        state.monthlyBudgets.forEach { bp ->
            if (bp.baseLimitCents > 0L) {
                items.add(PlannerItem(id = "bud_${bp.budget.id}", title = bp.budget.name, amountCents = bp.baseLimitCents, divisor = 1, isBudget = true))
            }
        }
        _baselinePlannerItems.value = items
        updatePlannerItems(items)
    }

    fun setPlannerHorizonMonths(months: Int) {
        val safe = months.coerceIn(1, 60)
        _plannerHorizonMonths.value = safe
        recomputePlannerOutputs(_plannerItems.value, _baselinePlannerItems.value, safe)
    }

    fun addPlannerItem(title: String, amountCents: Long, divisor: Int, isIncome: Boolean, isBudget: Boolean) {
        val newItem = PlannerItem(
            id = "custom_${System.currentTimeMillis()}",
            title = title.trim(),
            amountCents = amountCents.coerceAtLeast(100L),
            divisor = divisor.coerceIn(1, 12),
            isIncome = isIncome,
            isBudget = isBudget,
            isEnabled = true
        )
        updatePlannerItems(_plannerItems.value + newItem)
    }

    fun updatePlannerItem(updated: PlannerItem) {
        updatePlannerItems(_plannerItems.value.map { if (it.id == updated.id) updated else it })
    }

    fun removePlannerItem(id: String) {
        updatePlannerItems(_plannerItems.value.filterNot { it.id == id })
    }

    private fun updatePlannerItems(list: List<PlannerItem>) {
        _plannerItems.value = list
        recomputePlannerOutputs(list, _baselinePlannerItems.value, _plannerHorizonMonths.value)
    }

    private fun recomputePlannerOutputs(
        simulated: List<PlannerItem>,
        baseline: List<PlannerItem>,
        horizonMonths: Int
    ) {
        _plannerResult.value = PlannerCalculations.computePlannerResult(simulated, DateUtils.currentYearMonth())
        val currentState = uiState.value
        // Today's wealth is the start: the projection begins in the current month, not in the month shown
        _plannerProjection.value = PlannerCalculations.computePlannerProjection(
            startYearMonth = DateUtils.currentYearMonth(),
            startingWealthCents = currentState.totalWealthCents,
            simulatedItems = simulated,
            baselineItems = baseline,
            horizonMonths = horizonMonths
        )
    }
}
