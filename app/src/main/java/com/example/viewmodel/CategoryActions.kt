package com.example.viewmodel

import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.FinanceCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Categories of [FinanzKompassViewModel]: save (keeping budgets and bookings in sync), order and delete
 * with reassignment.
 */
class CategoryActions(private val core: ViewModelCore) {

    private val repository = core.repository

    // --- Categories, Accounts, Merchant Rules, Insurance & Life Profile ---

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
            val normalizedPeriod = if (budgetPeriod == BudgetPeriod.ANNUAL) BudgetPeriod.ANNUAL else BudgetPeriod.MONTHLY
            val allExisting = repository.getCategoriesOnce()
            val resolvedSortOrder = if (existing != null && existing.isIncome == isIncome) {
                existing.sortOrder
            } else {
                allExisting.filter { it.isIncome == isIncome }.maxOfOrNull { it.sortOrder }?.plus(1) ?: 0
            }
            val entity = CategoryEntity(
                id = existing?.id ?: 0L,
                name = name.trim(),
                iconKey = iconKey,
                colorHex = colorHex,
                isIncome = isIncome,
                isDefault = existing?.isDefault ?: false,
                budgetPeriod = normalizedPeriod,
                sortOrder = resolvedSortOrder
            )
            val id = repository.upsertCategory(entity)

            val previousBudgets = mutableListOf<BudgetEntity>()
            val previousAllocations = mutableListOf<BudgetAllocationEntity>()
            val previousIncomeTxs = mutableListOf<TransactionEntity>()

            if (existing != null) {
                val linkedBudgets = repository.getBudgetsOnce().filter { it.categoryId == existing.id }
                if (existing.budgetPeriod != normalizedPeriod) {
                    // 1. Automatically switch existing budgets of this category to the new period (merging safely if >1 existed)
                    if (linkedBudgets.isNotEmpty()) {
                        previousBudgets.addAll(linkedBudgets)
                        val primary = linkedBudgets.first()
                        val extras = linkedBudgets.drop(1)
                        val mergedLimit = linkedBudgets.sumOf { it.limitCents }
                        val updatedName = if (primary.name.equals(existing.name, ignoreCase = true)) entity.name else primary.name
                        repository.upsertBudget(
                            primary.copy(
                                name = updatedName,
                                iconKey = entity.iconKey,
                                colorHex = entity.colorHex,
                                period = normalizedPeriod,
                                limitCents = mergedLimit
                            )
                        )
                        if (extras.isNotEmpty()) {
                            val extraIds = extras.map { it.id }.toSet()
                            val affectedAllocs = repository.getBudgetAllocationsOnce().filter { it.budgetId in extraIds }
                            previousAllocations.addAll(affectedAllocs)
                            affectedAllocs.forEach { alloc ->
                                repository.upsertBudgetAllocation(alloc.copy(budgetId = primary.id))
                            }
                            extras.forEach { repository.deleteBudget(it) }
                        }
                    }
                } else if (linkedBudgets.isNotEmpty() &&
                    (existing.name != entity.name || existing.iconKey != entity.iconKey || existing.colorHex != entity.colorHex)
                ) {
                    // Keep linked budget visual metadata and matching names in sync with the edited category
                    for (b in linkedBudgets) {
                        val updatedName = if (b.name.equals(existing.name, ignoreCase = true)) entity.name else b.name
                        if (b.name != updatedName || b.iconKey != entity.iconKey || b.colorHex != entity.colorHex) {
                            previousBudgets.add(b)
                            repository.upsertBudget(
                                b.copy(
                                    name = updatedName,
                                    iconKey = entity.iconKey,
                                    colorHex = entity.colorHex
                                )
                            )
                        }
                    }
                }

                // 2. Sync existing variable income transactions in this category whenever period or income flag changes
                if ((existing.budgetPeriod != normalizedPeriod || existing.isIncome != isIncome) && (isIncome || existing.isIncome)) {
                    val targetScope = if (isIncome && normalizedPeriod == BudgetPeriod.ANNUAL) {
                        IncomeAllocationScope.ANNUAL
                    } else {
                        IncomeAllocationScope.MONTHLY
                    }
                    val matchingIncomeTxs = repository.getAllTransactionsOnce().filter { tx ->
                        tx.categoryId == existing.id &&
                            tx.type == TransactionType.INCOME &&
                            tx.fixedItemId == null &&
                            tx.savingsGoalId == null &&
                            tx.incomeAllocationScope != targetScope
                    }
                    matchingIncomeTxs.forEach { tx ->
                        previousIncomeTxs.add(tx)
                        repository.upsertTransaction(tx.copy(incomeAllocationScope = targetScope))
                    }
                }
            }

            if (onSaved != null) {
                withContext(Dispatchers.Main) {
                    onSaved(id)
                }
            }

            val periodLabel = if (normalizedPeriod == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"
            val label = buildString {
                if (existing == null) {
                    append("Kategorie „${entity.name}“ ($periodLabel) erstellt")
                } else if (existing.budgetPeriod != normalizedPeriod) {
                    append("„${entity.name}“ auf $periodLabel umgestellt")
                    if (previousBudgets.isNotEmpty()) {
                        append(" · ${previousBudgets.size} Budget${if (previousBudgets.size == 1) "" else "s"} angepasst")
                    }
                    if (previousIncomeTxs.isNotEmpty()) {
                        append(" · ${previousIncomeTxs.size} Einnahme${if (previousIncomeTxs.size == 1) "" else "n"} angepasst")
                    }
                } else {
                    append("Kategorie „${entity.name}“ aktualisiert")
                    if (previousBudgets.isNotEmpty()) {
                        append(" · ${previousBudgets.size} Budget${if (previousBudgets.size == 1) "" else "s"} synchronisiert")
                    }
                    if (previousIncomeTxs.isNotEmpty()) {
                        append(" · ${previousIncomeTxs.size} Buchung${if (previousIncomeTxs.size == 1) "" else "en"} angepasst")
                    }
                }
            }

            core.pushUndo(label) {
                if (existing == null) {
                    repository.deleteCategory(entity.copy(id = id))
                } else {
                    repository.upsertCategory(existing)
                    previousBudgets.forEach { repository.upsertBudget(it) }
                    previousAllocations.forEach { repository.upsertBudgetAllocation(it) }
                    previousIncomeTxs.forEach { repository.upsertTransaction(it) }
                }
            }
        }
    }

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
            val sorted = FinanceCalculator.sortCategoriesByUsage(currentCategories, transactions)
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
