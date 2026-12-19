package com.example.viewmodel

import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MonthSettingEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.SavingsGoalEntity
import com.example.domain.BookingImpactCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.IouAndLinkedCostCalculations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow

/**
 * Budgets, free-year-money allocations, monthly savings, savings goals and the AI budget suggestions
 * of [FinanzKompassViewModel].
 */
class BudgetActions(
    private val core: ViewModelCore,
    private val uiState: StateFlow<FinanzKompassUiState>
) {
    private val repository = core.repository
    private val aiService = core.aiService

    // --- Budgets, Partial Free-Year-Money Allocation, Monthly Savings, Savings Goals ---

    fun saveBudget(
        existing: BudgetEntity?,
        name: String,
        categoryId: Long?,
        limitCents: Long,
        period: String,
        iconKey: String,
        colorHex: String
    ) {
        core.launchIo {
            val trimmedName = name.trim()
            if (trimmedName.isBlank()) return@launchIo
            val normalizedPeriod = if (period == BudgetPeriod.ANNUAL) BudgetPeriod.ANNUAL else BudgetPeriod.MONTHLY
            val allCategories = repository.getCategoriesOnce()

            var createdCategory: CategoryEntity? = null
            val resolvedCategoryId: Long = if (categoryId != null) {
                categoryId
            } else {
                val existingByName = allCategories.firstOrNull {
                    !it.isIncome && it.name.trim().equals(trimmedName, ignoreCase = true)
                }
                if (existingByName != null) {
                    existingByName.id
                } else {
                    val nextOrder = allCategories
                        .filter { !it.isIncome }
                        .maxOfOrNull { it.sortOrder }
                        ?.plus(1) ?: 0
                    val newCat = CategoryEntity(
                        id = 0L,
                        name = trimmedName,
                        iconKey = iconKey,
                        colorHex = colorHex,
                        isIncome = false,
                        budgetPeriod = normalizedPeriod,
                        sortOrder = nextOrder
                    )
                    val newCatId = repository.upsertCategory(newCat)
                    createdCategory = newCat.copy(id = newCatId)
                    newCatId
                }
            }

            // Two budgets of the same period on the same category would count every booking twice
            // (Overview "Budgets" segment, overdrawn total). A new one therefore updates the existing budget.
            val allBudgets = repository.getBudgetsOnce()
            val conflicting = allBudgets.firstOrNull {
                it.id != existing?.id && it.categoryId == resolvedCategoryId && it.period == normalizedPeriod
            }
            if (existing != null && conflicting != null) {
                core.emitMessage("Für diese Kategorie gibt es bereits das Budget „${conflicting.name}“ – bitte dort anpassen.")
                return@launchIo
            }
            val baseBudget = existing ?: conflicting
            val entity = BudgetEntity(
                id = baseBudget?.id ?: 0L,
                name = trimmedName,
                categoryId = resolvedCategoryId,
                limitCents = limitCents.coerceAtLeast(100L),
                period = normalizedPeriod,
                iconKey = iconKey,
                colorHex = colorHex
            )
            val savedId = repository.upsertBudget(entity)

            // Keep linked category's budgetPeriod consistent with the budget period
            val linkedCat = if (createdCategory != null) {
                createdCategory
            } else {
                repository.getCategoriesOnce().firstOrNull { it.id == resolvedCategoryId }
            }
            var previousCategorySnapshot: CategoryEntity? = null
            if (createdCategory == null && linkedCat != null && linkedCat.budgetPeriod != normalizedPeriod) {
                previousCategorySnapshot = linkedCat
                repository.upsertCategory(linkedCat.copy(budgetPeriod = normalizedPeriod))
            }

            val periodLabel = if (normalizedPeriod == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"
            val label = buildString {
                append(
                    when {
                        existing != null -> "Budget „${entity.name}“ geändert"
                        baseBudget != null -> "Bestehendes Budget „${baseBudget.name}“ aktualisiert"
                        createdCategory != null -> "Budget & Kategorie „${entity.name}“ erstellt"
                        else -> "Budget „${entity.name}“ erstellt"
                    }
                )
                if (previousCategorySnapshot != null) {
                    append(" · Kategorie auf $periodLabel umgestellt")
                }
            }
            core.pushUndo(label) {
                if (baseBudget == null) repository.deleteBudget(entity.copy(id = savedId))
                else repository.upsertBudget(baseBudget)
                previousCategorySnapshot?.let { repository.upsertCategory(it) }
                createdCategory?.let { repository.deleteCategory(it) }
            }
        }
    }

    /**
     * Atomically lowers [reduceBudget] to [newReduceLimitCents] and raises/creates the target budget at
     * [newIncreaseLimitCents] while strictly preserving existing budget names, icons, and colors.
     */
    fun saveBudgetReallocation(
        reduceBudget: BudgetEntity,
        newReduceLimitCents: Long,
        increaseCategoryId: Long,
        newIncreaseLimitCents: Long,
        period: String
    ) {
        core.launchIo {
            val allBudgets = repository.getBudgetsOnce()
            val currentReduce = allBudgets.firstOrNull { it.id == reduceBudget.id } ?: return@launchIo
            if (currentReduce.categoryId == increaseCategoryId && currentReduce.period == period) return@launchIo

            val existingTarget = allBudgets.firstOrNull {
                it.categoryId == increaseCategoryId && it.period == period
            }
            val categories = repository.getCategoriesOnce()
            val targetCat = categories.firstOrNull { it.id == increaseCategoryId }

            val updatedReduce = currentReduce.copy(limitCents = newReduceLimitCents.coerceAtLeast(100L))
            val targetEntity = BudgetEntity(
                id = existingTarget?.id ?: 0L,
                name = existingTarget?.name ?: targetCat?.name ?: "Budget",
                categoryId = increaseCategoryId,
                limitCents = newIncreaseLimitCents.coerceAtLeast(100L),
                period = period,
                iconKey = existingTarget?.iconKey ?: targetCat?.iconKey ?: "pie_chart",
                colorHex = existingTarget?.colorHex ?: targetCat?.colorHex ?: "#857AF5"
            )

            repository.upsertBudget(updatedReduce)
            val savedTargetId = repository.upsertBudget(targetEntity)

            var previousCatSnapshot: CategoryEntity? = null
            if (targetCat != null && targetCat.budgetPeriod != period) {
                previousCatSnapshot = targetCat
                repository.upsertCategory(targetCat.copy(budgetPeriod = period))
            }

            core.pushUndo("Umschichtung: „${updatedReduce.name}“ gesenkt & „${targetEntity.name}“ erhöht") {
                repository.upsertBudget(currentReduce)
                if (existingTarget == null) {
                    repository.deleteBudget(targetEntity.copy(id = savedTargetId))
                } else {
                    repository.upsertBudget(existingTarget)
                }
                previousCatSnapshot?.let { repository.upsertCategory(it) }
            }
        }
    }

    fun deleteBudget(budget: BudgetEntity) {
        core.launchIo {
            // Allocations of a deleted budget would otherwise keep reducing "Freies Geld dieses Jahr" invisibly
            val linkedAllocations = repository.getBudgetAllocationsOnce().filter { it.budgetId == budget.id }
            linkedAllocations.forEach { repository.deleteBudgetAllocation(it) }
            repository.deleteBudget(budget)
            core.pushUndo("Budget „${budget.name}“ gelöscht") {
                repository.upsertBudget(budget)
                linkedAllocations.forEach { repository.upsertBudgetAllocation(it) }
            }
        }
    }

    fun allocateFreeYearMoneyToBudget(budget: BudgetEntity, partAmountCents: Long, note: String) {
        if (partAmountCents <= 0L) return
        core.launchIo {
            val ym = uiState.value.selectedYearMonth
            val year = DateUtils.yearOf(ym)
            val allocation = BudgetAllocationEntity(
                year = year,
                targetYearMonth = if (budget.period == BudgetPeriod.MONTHLY) ym else "",
                budgetId = budget.id,
                amountCents = partAmountCents,
                note = note.trim()
            )
            val id = repository.upsertBudgetAllocation(allocation)
            core.pushUndo("${CurrencyUtils.formatEuro(partAmountCents)} auf „${budget.name}“ umgelegt") {
                repository.deleteBudgetAllocation(allocation.copy(id = id))
            }
        }
    }

    fun removeBudgetAllocation(allocation: BudgetAllocationEntity) {
        core.launchIo {
            val budgetName = repository.getBudgetsOnce().firstOrNull { it.id == allocation.budgetId }?.name ?: "Budget"
            repository.deleteBudgetAllocation(allocation)
            core.pushUndo("Umlage (${CurrencyUtils.formatEuro(allocation.amountCents)}) von „$budgetName“ entfernt") {
                repository.upsertBudgetAllocation(allocation)
            }
        }
    }

    /** Whether [yearMonth] takes over the minus of the month before. */
    fun setCarryDeficit(yearMonth: String, enabled: Boolean) {
        core.launchIo { repository.upsertMonthSetting(MonthSettingEntity(yearMonth = yearMonth, carryDeficit = enabled)) }
    }

    fun saveMonthlySavingsDecision(yearMonth: String, savedCents: Long, targetGoalId: Long?) {
        core.launchIo {
            val prev = repository.getMonthlySavingsOnce().firstOrNull { it.yearMonth == yearMonth }
            val safeCents = savedCents.coerceAtLeast(0L)
            if (safeCents == 0L) {
                repository.deleteMonthlySavings(yearMonth)
            } else {
                val newEntry = MonthlySavingsEntity(
                    yearMonth = yearMonth,
                    savedCents = safeCents,
                    targetGoalId = targetGoalId
                )
                repository.upsertMonthlySavings(newEntry)
            }

            // Book the change onto the savings goal(s). If the target goal changed, the previously credited
            // amount is removed from the old goal and the full new amount is credited to the new goal.
            val prevGoalId = prev?.targetGoalId
            val prevSaved = prev?.savedCents ?: 0L
            val goalDeltas = mutableMapOf<Long, Long>()
            if (prevGoalId != null) goalDeltas[prevGoalId] = (goalDeltas[prevGoalId] ?: 0L) - prevSaved
            if (targetGoalId != null && safeCents > 0L) {
                goalDeltas[targetGoalId] = (goalDeltas[targetGoalId] ?: 0L) + safeCents
            }
            val goalSnapshots = mutableListOf<SavingsGoalEntity>()
            val allGoals = repository.getSavingsGoalsOnce()
            for ((goalId, delta) in goalDeltas) {
                if (delta == 0L) continue
                val goal = allGoals.firstOrNull { it.id == goalId } ?: continue
                goalSnapshots.add(goal)
                repository.upsertSavingsGoal(
                    goal.copy(currentCents = (goal.currentCents + delta).coerceAtLeast(0L))
                )
            }

            val undoLabel = if (safeCents == 0L) {
                "Ersparnis für ${DateUtils.formatMonthYearGerman(yearMonth)} zurückgesetzt"
            } else {
                "Ersparnis (${CurrencyUtils.formatEuro(safeCents)}) für ${DateUtils.formatMonthYearGerman(yearMonth)} gespeichert"
            }
            core.pushUndo(undoLabel) {
                if (prev == null) repository.deleteMonthlySavings(yearMonth)
                else repository.upsertMonthlySavings(prev)
                goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
            }
        }
    }

    fun saveSavingsGoal(existing: SavingsGoalEntity?, name: String, targetCents: Long, currentCents: Long, iconKey: String, colorHex: String) {
        core.launchIo {
            val entity = SavingsGoalEntity(
                id = existing?.id ?: 0L,
                name = name.trim(),
                targetCents = targetCents.coerceAtLeast(100L),
                currentCents = currentCents.coerceAtLeast(0L),
                iconKey = iconKey,
                colorHex = colorHex
            )
            val id = repository.upsertSavingsGoal(entity)
            core.pushUndo(if (existing == null) "Sparziel „${entity.name}“ angelegt" else "Sparziel aktualisiert") {
                if (existing == null) repository.deleteSavingsGoal(entity.copy(id = id))
                else repository.upsertSavingsGoal(existing)
            }
        }
    }

    fun deleteSavingsGoal(goal: SavingsGoalEntity) {
        core.launchIo {
            val linkedTxs = repository.getAllTransactionsOnce().filter { it.savingsGoalId == goal.id }
            val linkedMonthlySavings = repository.getMonthlySavingsOnce().filter { it.targetGoalId == goal.id }
            val catMap = repository.getCategoriesOnce().associateBy { it.id }
            linkedTxs.forEach { tx ->
                val fallbackScope = if (catMap[tx.categoryId]?.budgetPeriod == BudgetPeriod.ANNUAL) {
                    IncomeAllocationScope.ANNUAL
                } else {
                    IncomeAllocationScope.MONTHLY
                }
                repository.upsertTransaction(
                    tx.copy(
                        savingsGoalId = null,
                        incomeAllocationScope = if (tx.incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL) {
                            fallbackScope
                        } else {
                            tx.incomeAllocationScope
                        }
                    )
                )
            }
            linkedMonthlySavings.forEach { ms ->
                repository.upsertMonthlySavings(ms.copy(targetGoalId = null))
            }
            repository.deleteSavingsGoal(goal)
            core.pushUndo("Sparziel „${goal.name}“ gelöscht") {
                repository.upsertSavingsGoal(goal)
                linkedTxs.forEach { repository.upsertTransaction(it) }
                linkedMonthlySavings.forEach { repository.upsertMonthlySavings(it) }
            }
        }
    }

    // --- Budget Suggestions (in Settings, editable before saving) ---

    fun loadBudgetSuggestions() {
        core.scope.launch {
            core.aiState.value = core.aiState.value.copy(
                isLoadingBudgetSuggestions = true,
                budgetSuggestionsError = null
            )
            val state = uiState.value
            val existingMonthlySum = state.monthlyBudgets.sumOf { it.budget.limitCents }
            val unallocatedMonthlyIncome = state.overview.totalMonthlyIncomeCents -
                state.overview.fixedExpensesCents -
                existingMonthlySum
            val summary = buildString {
                appendLine("Monatseinkommen: ${CurrencyUtils.formatEuro(state.overview.totalMonthlyIncomeCents)}")
                appendLine("Fixkosten/Monat: ${CurrencyUtils.formatEuro(state.overview.fixedExpensesCents)}")
                appendLine("Summe bestehender Monatsbudgets: ${CurrencyUtils.formatEuro(existingMonthlySum)}")
                appendLine("Verbleibender unbudgetierter Einkommens-Spielraum im Monat: ${CurrencyUtils.formatEuro(unallocatedMonthlyIncome)}")
                appendLine("Freies Jahresgeld: ${CurrencyUtils.formatEuro(state.annualPoolBreakdown.distributableCents)}")
                appendLine("Bestehende Monatsbudgets: ${state.monthlyBudgets.joinToString { "${it.budget.name} (Kategorie: ${it.category?.name ?: it.budget.name}, Limit: ${CurrencyUtils.formatEuro(it.effectiveLimitCents)}, verbraucht ${it.percentInt}%)" }.ifBlank { "keine" }}")
                appendLine("Bestehende Jahresbudgets: ${state.annualBudgets.joinToString { "${it.budget.name} (Kategorie: ${it.category?.name ?: it.budget.name}, Limit: ${CurrencyUtils.formatEuro(it.effectiveLimitCents)})" }.ifBlank { "keine" }}")
                val refundShares = BookingImpactCalculations.buildRefundShares(state.allTransactions, state.iouShares)
                val lentByExpense = IouAndLinkedCostCalculations.buildExclusionMaps(state.iouShares, state.allTransactions).first
                val topSpending = state.transactionsForMonth
                    .filter { it.fixedItemId == null }
                    .groupBy { tx -> state.categories.firstOrNull { it.id == tx.categoryId }?.name ?: "Sonstiges" }
                    .mapValues { (_, list) ->
                        // Only this month's share of own spread costs, minus refunds that belong to this month
                        list.sumOf { BookingImpactCalculations.expenseImpactForMonth(it, state.selectedYearMonth, lentByExpense[it.id] ?: 0L) } -
                            list.sumOf {
                                BookingImpactCalculations.refundImpactForMonth(
                                    it,
                                    state.selectedYearMonth,
                                    BookingImpactCalculations.refundShareOf(it, refundShares)
                                )
                            }
                    }
                    .filterValues { it > 0L }
                if (topSpending.isNotEmpty()) {
                    appendLine("Variable Ausgaben diesen Monat: ${topSpending.entries.joinToString { "${it.key}: ${CurrencyUtils.formatEuro(it.value)}" }}")
                }
                val monthlyCats = state.categories.filter { !it.isIncome && it.budgetPeriod != BudgetPeriod.ANNUAL }.map { it.name }
                val annualCats = state.categories.filter { !it.isIncome && it.budgetPeriod == BudgetPeriod.ANNUAL }.map { it.name }
                if (monthlyCats.isNotEmpty()) {
                    appendLine("Monatsbudget-Kategorien: ${monthlyCats.joinToString()}")
                }
                if (annualCats.isNotEmpty()) {
                    appendLine("Jahresbudget-Kategorien: ${annualCats.joinToString()}")
                }
            }
            val expenseCats = state.categories.filter { !it.isIncome }.map { it.name }
            val result = withContext(Dispatchers.IO) {
                aiService.generateBudgetSuggestions(summary, expenseCats)
            }
            result.onSuccess { list ->
                val allExistingBudgets = (state.monthlyBudgets + state.annualBudgets).map { it.budget }
                val validList = BudgetCalculations.filterValidBudgetSuggestions(
                    suggestions = list,
                    categories = state.categories,
                    existingBudgets = allExistingBudgets,
                    monthlyIncomeCents = state.overview.totalMonthlyIncomeCents,
                    monthlyFixedExpensesCents = state.overview.fixedExpensesCents,
                    freeYearMoneyCents = state.annualPoolBreakdown.distributableCents
                )
                core.aiState.value = core.aiState.value.copy(
                    isLoadingBudgetSuggestions = false,
                    budgetSuggestions = validList
                )
                if (validList.isEmpty()) {
                    core.emitMessage("Aktuell sind keine Budget-Anpassungen erforderlich.")
                }
            }.onFailure { err ->
                core.aiState.value = core.aiState.value.copy(
                    isLoadingBudgetSuggestions = false,
                    budgetSuggestionsError = err.localizedMessage ?: "Vorschläge konnten nicht geladen werden."
                )
            }
        }
    }
}
