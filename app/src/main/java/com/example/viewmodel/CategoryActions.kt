package com.example.viewmodel

import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.BudgetCalculations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Categories of [FinanzKompassViewModel]: save (keeping budgets and bookings in sync), order and delete
 * with reassignment.
 */
class CategoryActions(private val core: ViewModelCore) {

    private val repository = core.repository

    // --- Save a category ---

    fun saveCategory(
        existing: CategoryEntity?,
        name: String,
        iconKey: String,
        colorHex: String,
        isIncome: Boolean,
        budgetPeriod: String,
        onSaved: ((Long) -> Unit)?
    ) {
        core.launchIo {
            val entity = CategoryEntity(
                id = existing?.id ?: 0L,
                name = name.trim(),
                iconKey = iconKey,
                colorHex = colorHex,
                isIncome = isIncome,
                isDefault = existing?.isDefault ?: false,
                budgetPeriod = if (budgetPeriod == BudgetPeriod.ANNUAL) BudgetPeriod.ANNUAL else BudgetPeriod.MONTHLY,
                sortOrder = sortOrderFor(existing, isIncome)
            )
            val id = repository.upsertCategory(entity)
            val followUps = if (existing == null) CategoryFollowUps() else syncWithEditedCategory(existing, entity)

            if (onSaved != null) {
                withContext(Dispatchers.Main) {
                    onSaved(id)
                }
            }

            core.pushUndo(saveCategoryLabel(existing, entity, followUps)) {
                if (existing == null) {
                    repository.deleteCategory(entity.copy(id = id))
                } else {
                    repository.upsertCategory(existing)
                    followUps.previousBudgets.forEach { repository.upsertBudget(it) }
                    followUps.previousAllocations.forEach { repository.upsertBudgetAllocation(it) }
                    followUps.previousIncomes.forEach { repository.upsertTransaction(it) }
                }
            }
        }
    }

    /** Budgets, allocations and incomes changed along with an edited category, in their state before the save. */
    private class CategoryFollowUps(
        val previousBudgets: List<BudgetEntity> = emptyList(),
        val previousAllocations: List<BudgetAllocationEntity> = emptyList(),
        val previousIncomes: List<TransactionEntity> = emptyList()
    )

    /** An edited category keeps its place; a new one (or one moved to the other group) goes to the end of its group. */
    private suspend fun sortOrderFor(existing: CategoryEntity?, isIncome: Boolean): Int {
        if (existing != null && existing.isIncome == isIncome) return existing.sortOrder
        val sameGroup = repository.getCategoriesOnce().filter { it.isIncome == isIncome }
        return sameGroup.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
    }

    /** Keeps the category's budgets and variable incomes in line with the edited category. */
    private suspend fun syncWithEditedCategory(existing: CategoryEntity, edited: CategoryEntity): CategoryFollowUps {
        val linkedBudgets = repository.getBudgetsOnce().filter { it.categoryId == existing.id }
        val (previousBudgets, previousAllocations) = if (existing.budgetPeriod != edited.budgetPeriod) {
            mergeBudgetsIntoNewPeriod(existing, edited, linkedBudgets)
        } else {
            syncBudgetLooks(existing, edited, linkedBudgets) to emptyList()
        }
        val previousIncomes = syncIncomeScopes(existing, edited)
        return CategoryFollowUps(previousBudgets, previousAllocations, previousIncomes)
    }

    /** A budget named like the category follows its new name; a budget with its own name keeps it. */
    private fun budgetName(budgetName: String, existing: CategoryEntity, edited: CategoryEntity): String =
        if (budgetName.equals(existing.name, ignoreCase = true)) edited.name else budgetName

    /**
     * The category's budgets switch to the new period. Several budgets are merged into the first one (limits added
     * up, allocations moved over), since two budgets of one period on the same category would count bookings twice.
     * Returns the budgets and moved allocations as they were.
     */
    private suspend fun mergeBudgetsIntoNewPeriod(
        existing: CategoryEntity,
        edited: CategoryEntity,
        linkedBudgets: List<BudgetEntity>
    ): Pair<List<BudgetEntity>, List<BudgetAllocationEntity>> {
        if (linkedBudgets.isEmpty()) return emptyList<BudgetEntity>() to emptyList()
        val primary = linkedBudgets.first()
        val extras = linkedBudgets.drop(1)
        repository.upsertBudget(
            primary.copy(
                name = budgetName(primary.name, existing, edited),
                iconKey = edited.iconKey,
                colorHex = edited.colorHex,
                period = edited.budgetPeriod,
                limitCents = linkedBudgets.sumOf { it.limitCents }
            )
        )
        if (extras.isEmpty()) return linkedBudgets to emptyList()

        val extraIds = extras.map { it.id }.toSet()
        val movedAllocations = repository.getBudgetAllocationsOnce().filter { it.budgetId in extraIds }
        movedAllocations.forEach { alloc -> repository.upsertBudgetAllocation(alloc.copy(budgetId = primary.id)) }
        extras.forEach { repository.deleteBudget(it) }
        return linkedBudgets to movedAllocations
    }

    /**
     * Same period: the linked budgets take over the new name (see [budgetName]), icon and colour. Returns the changed
     * ones as they were.
     */
    private suspend fun syncBudgetLooks(
        existing: CategoryEntity,
        edited: CategoryEntity,
        linkedBudgets: List<BudgetEntity>
    ): List<BudgetEntity> {
        val looksChanged = existing.name != edited.name ||
            existing.iconKey != edited.iconKey ||
            existing.colorHex != edited.colorHex
        if (!looksChanged) return emptyList()
        val previous = mutableListOf<BudgetEntity>()
        for (budget in linkedBudgets) {
            val updated = budget.copy(
                name = budgetName(budget.name, existing, edited),
                iconKey = edited.iconKey,
                colorHex = edited.colorHex
            )
            if (updated != budget) {
                previous.add(budget)
                repository.upsertBudget(updated)
            }
        }
        return previous
    }

    /**
     * Variable incomes (no Fixposten, no savings goal) of the category follow a changed period or income flag: annual
     * for an annual income category, else monthly. Returns the changed incomes as they were.
     */
    private suspend fun syncIncomeScopes(existing: CategoryEntity, edited: CategoryEntity): List<TransactionEntity> {
        val periodOrKindChanged = existing.budgetPeriod != edited.budgetPeriod || existing.isIncome != edited.isIncome
        if (!periodOrKindChanged || !(edited.isIncome || existing.isIncome)) return emptyList()
        val targetScope = if (edited.isIncome && edited.budgetPeriod == BudgetPeriod.ANNUAL) {
            IncomeAllocationScope.ANNUAL
        } else {
            IncomeAllocationScope.MONTHLY
        }
        val matchingIncomes = repository.getAllTransactionsOnce().filter { tx ->
            tx.categoryId == existing.id &&
                tx.type == TransactionType.INCOME &&
                tx.fixedItemId == null &&
                tx.savingsGoalId == null &&
                tx.incomeAllocationScope != targetScope
        }
        matchingIncomes.forEach { tx -> repository.upsertTransaction(tx.copy(incomeAllocationScope = targetScope)) }
        return matchingIncomes
    }

    private fun saveCategoryLabel(
        existing: CategoryEntity?,
        entity: CategoryEntity,
        followUps: CategoryFollowUps
    ): String {
        val periodLabel = if (entity.budgetPeriod == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"
        if (existing == null) return "Kategorie „${entity.name}“ ($periodLabel) erstellt"
        val budgets = followUps.previousBudgets.size
        val incomes = followUps.previousIncomes.size
        val budgetsText = "$budgets Budget${if (budgets == 1) "" else "s"}"
        return buildString {
            if (existing.budgetPeriod != entity.budgetPeriod) {
                append("„${entity.name}“ auf $periodLabel umgestellt")
                if (budgets > 0) append(" · $budgetsText angepasst")
                if (incomes > 0) append(" · $incomes Einnahme${if (incomes == 1) "" else "n"} angepasst")
            } else {
                append("Kategorie „${entity.name}“ aktualisiert")
                if (budgets > 0) append(" · $budgetsText synchronisiert")
                if (incomes > 0) append(" · $incomes Buchung${if (incomes == 1) "" else "en"} angepasst")
            }
        }
    }

    // --- Order and delete ---

    fun moveCategoryOrder(category: CategoryEntity, direction: Int) {
        if (direction == 0) return
        core.launchIo {
            val sameGroup = repository.getCategoriesOnce()
                .filter { it.isIncome == category.isIncome }
                .sortedWith(compareBy<CategoryEntity> { it.sortOrder }.thenBy { it.name.lowercase() })
            val currentIdx = sameGroup.indexOfFirst { it.id == category.id }
            if (currentIdx == -1) return@launchIo
            val targetIdx = (currentIdx + direction).coerceIn(0, sameGroup.lastIndex)
            if (targetIdx == currentIdx) return@launchIo

            val snapshot = sameGroup
            val reordered = sameGroup.toMutableList()
            val moved = reordered.removeAt(currentIdx)
            reordered.add(targetIdx, moved)
            val normalized = reordered.mapIndexed { idx, cat -> cat.copy(sortOrder = idx) }
            repository.upsertCategories(normalized)

            core.pushUndo("Reihenfolge von „${category.name}“ geändert") {
                repository.upsertCategories(snapshot)
            }
        }
    }

    fun sortCategoriesByUsage() {
        core.launchIo {
            val currentCategories = repository.getCategoriesOnce()
            if (currentCategories.size <= 1) return@launchIo
            val transactions = repository.getAllTransactionsOnce()
            val sorted = BudgetCalculations.sortCategoriesByUsage(currentCategories, transactions)
            if (sorted == currentCategories) {
                core.emitMessage("Kategorien sind bereits nach Häufigkeit sortiert.")
                return@launchIo
            }
            repository.upsertCategories(sorted)
            core.pushUndo("Kategorien nach Häufigkeit sortiert") {
                repository.upsertCategories(currentCategories)
            }
        }
    }

    fun deleteCategoryAndReassign(category: CategoryEntity, targetCategoryId: Long) {
        core.launchIo {
            val allCategories = repository.getCategoriesOnce()
            if (allCategories.size <= 1) {
                core.emitMessage("Die letzte Kategorie kann nicht gelöscht werden.")
                return@launchIo
            }
            val targetCategory = allCategories.firstOrNull { it.id == targetCategoryId && it.id != category.id }
            if (targetCategory == null) {
                core.emitMessage("Bitte wähle eine gültige Ziel-Kategorie aus.")
                return@launchIo
            }

            // Capture complete Undo snapshot before atomic migration!
            val affectedTxs = repository.getAllTransactionsOnce().filter { it.categoryId == category.id }
            val affectedFixed = repository.getFixedItemsOnce().filter { it.categoryId == category.id }
            val affectedRules = repository.getMerchantRulesOnce().filter { it.categoryId == category.id }
            val allBudgetsBefore = repository.getBudgetsOnce()
            val affectedBudgets = allBudgetsBefore.filter { it.categoryId == category.id || it.categoryId == targetCategoryId }
            val affectedBudgetIds = affectedBudgets.map { it.id }.toSet()
            val affectedAllocations = repository.getBudgetAllocationsOnce().filter { it.budgetId in affectedBudgetIds }

            repository.deleteCategoryAndReassign(category, targetCategoryId)

            val label = buildString {
                append("„${category.name}“ gelöscht")
                if (affectedTxs.isNotEmpty()) {
                    append(" · ${affectedTxs.size} Buchungen → „${targetCategory.name}“")
                } else {
                    append(" → „${targetCategory.name}“")
                }
            }
            core.pushUndo(label) {
                repository.upsertCategory(category)
                affectedTxs.forEach { repository.upsertTransaction(it) }
                affectedFixed.forEach { repository.upsertFixedItem(it) }
                affectedRules.forEach { repository.upsertMerchantRule(it) }
                affectedBudgets.forEach { repository.upsertBudget(it) }
                affectedAllocations.forEach { repository.upsertBudgetAllocation(it) }
            }
        }
    }
}
