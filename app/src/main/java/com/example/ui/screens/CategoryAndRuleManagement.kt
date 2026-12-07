package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.MerchantRuleEntity
import com.example.domain.CsvBankImporter
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.FinanceCard
import com.example.ui.components.SafeAppDialog
import com.example.ui.sheets.CategoryPickerDialog
import com.example.ui.sheets.QuickCategoryDialog
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.FinanzKompassUiState

@Composable
internal fun CategoriesSubscreen(
    modifier: Modifier,
    state: FinanzKompassUiState,
    onSaveCategory: (CategoryEntity?, String, String, String, Boolean, String) -> Unit,
    onDeleteCategoryAndReassign: (CategoryEntity, Long) -> Unit,
    onMoveCategoryOrder: (CategoryEntity, Int) -> Unit = { _, _ -> },
    onSortCategoriesByUsage: () -> Unit = {}
) {
    var search by remember { mutableStateOf("") }
    var periodFilter by remember { mutableStateOf<String?>(null) }
    var editingCategory by remember { mutableStateOf<CategoryEntity?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var deletingCategory by remember { mutableStateOf<CategoryEntity?>(null) }

    val allBudgets = remember(state.monthlyBudgets, state.annualBudgets) {
        (state.monthlyBudgets + state.annualBudgets).map { it.budget }
    }
    val allFixedItems = remember(state.fixedIncomeItems, state.fixedExpenseItems) {
        state.fixedIncomeItems + state.fixedExpenseItems
    }

    val txCountByCat = remember(state.allTransactions) {
        state.allTransactions.groupingBy { it.categoryId }.eachCount()
    }
    val budgetCountByCat = remember(allBudgets) {
        allBudgets.groupingBy { it.categoryId }.eachCount()
    }
    val fixedCountByCat = remember(allFixedItems) {
        allFixedItems.groupingBy { it.categoryId }.eachCount()
    }
    val ruleCountByCat = remember(state.merchantRules) {
        state.merchantRules.groupingBy { it.categoryId }.eachCount()
    }

    val filtered = remember(state.categories, search, periodFilter) {
        val q = search.trim().lowercase()
        state.categories.filter { cat ->
            val matchesSearch = q.isEmpty() || cat.name.lowercase().contains(q)
            val matchesPeriod = periodFilter == null || cat.budgetPeriod == periodFilter
            matchesSearch && matchesPeriod
        }
    }
    val expenseCategories = remember(filtered) { filtered.filter { !it.isIncome } }
    val incomeCategories = remember(filtered) { filtered.filter { it.isIncome } }
    val canDeleteAny = state.categories.size > 1
    val canReorder = search.isBlank() && periodFilter == null

    LazyColumn(
        modifier = modifier
            .fillMaxWidth()
            .testTag("categories_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                placeholder = { Text("Kategorie suchen…") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("categories_search_input")
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = periodFilter == null,
                    onClick = { periodFilter = null },
                    label = { Text("Alle") },
                    modifier = Modifier.testTag("categories_filter_all")
                )
                FilterChip(
                    selected = periodFilter == BudgetPeriod.MONTHLY,
                    onClick = { periodFilter = BudgetPeriod.MONTHLY },
                    label = { Text("Monatsbudget") },
                    modifier = Modifier.testTag("categories_filter_monthly")
                )
                FilterChip(
                    selected = periodFilter == BudgetPeriod.ANNUAL,
                    onClick = { periodFilter = BudgetPeriod.ANNUAL },
                    label = { Text("Jahresbudget") },
                    modifier = Modifier.testTag("categories_filter_annual")
                )
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("categories_create_btn")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Neue Kategorie anlegen")
                }

                FilledTonalButton(
                    onClick = onSortCategoriesByUsage,
                    enabled = state.categories.size > 1,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("categories_sort_by_usage_btn")
                ) {
                    Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Meistbenutzt nach oben")
                }

                Text(
                    text = if (canReorder) {
                        "Reihenfolge gilt überall (Auswahl, Buchung, CSV & Budgets). Nutze die Pfeile zum manuellen Verschieben."
                    } else {
                        "Filter oder Suche leeren, um Kategorien manuell zu verschieben."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (filtered.isEmpty()) {
            item {
                FinanceCard {
                    Text(
                        text = if (search.isNotBlank()) "Keine Kategorie für „$search“ gefunden."
                        else "Keine Kategorien in diesem Filter vorhanden.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            if (expenseCategories.isNotEmpty()) {
                item {
                    Text(
                        text = "Ausgabe-Kategorien (${expenseCategories.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                itemsIndexed(expenseCategories, key = { _, cat -> cat.id }) { index, cat ->
                    CategoryManagementRow(
                        category = cat,
                        txCount = txCountByCat[cat.id] ?: 0,
                        budgetCount = budgetCountByCat[cat.id] ?: 0,
                        fixedCount = fixedCountByCat[cat.id] ?: 0,
                        ruleCount = ruleCountByCat[cat.id] ?: 0,
                        canDelete = canDeleteAny,
                        showReorderControls = canReorder && expenseCategories.size > 1,
                        canMoveUp = index > 0,
                        canMoveDown = index < expenseCategories.lastIndex,
                        onMoveUp = { onMoveCategoryOrder(cat, -1) },
                        onMoveDown = { onMoveCategoryOrder(cat, 1) },
                        onEdit = { editingCategory = cat },
                        onDelete = { deletingCategory = cat }
                    )
                }
            }

            if (incomeCategories.isNotEmpty()) {
                item {
                    Text(
                        text = "Einnahme-Kategorien (${incomeCategories.size})",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                itemsIndexed(incomeCategories, key = { _, cat -> cat.id }) { index, cat ->
                    CategoryManagementRow(
                        category = cat,
                        txCount = txCountByCat[cat.id] ?: 0,
                        budgetCount = budgetCountByCat[cat.id] ?: 0,
                        fixedCount = fixedCountByCat[cat.id] ?: 0,
                        ruleCount = ruleCountByCat[cat.id] ?: 0,
                        canDelete = canDeleteAny,
                        showReorderControls = canReorder && incomeCategories.size > 1,
                        canMoveUp = index > 0,
                        canMoveDown = index < incomeCategories.lastIndex,
                        onMoveUp = { onMoveCategoryOrder(cat, -1) },
                        onMoveDown = { onMoveCategoryOrder(cat, 1) },
                        onEdit = { editingCategory = cat },
                        onDelete = { deletingCategory = cat }
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        QuickCategoryDialog(
            isIncome = false,
            existing = null,
            onDismiss = { showCreateDialog = false },
            onSave = { name, icon, color, isInc, budgetPeriod ->
                onSaveCategory(null, name, icon, color, isInc, budgetPeriod)
                showCreateDialog = false
            }
        )
    }

    editingCategory?.let { cat ->
        QuickCategoryDialog(
            isIncome = cat.isIncome,
            existing = cat,
            onDismiss = { editingCategory = null },
            onSave = { name, icon, color, isInc, budgetPeriod ->
                onSaveCategory(cat, name, icon, color, isInc, budgetPeriod)
                editingCategory = null
            }
        )
    }

    deletingCategory?.let { cat ->
        DeleteCategoryReassignDialog(
            category = cat,
            allCategories = state.categories,
            allBudgets = allBudgets,
            affectedTxCount = txCountByCat[cat.id] ?: 0,
            affectedBudgetCount = budgetCountByCat[cat.id] ?: 0,
            affectedFixedCount = fixedCountByCat[cat.id] ?: 0,
            affectedRuleCount = ruleCountByCat[cat.id] ?: 0,
            onConfirmDelete = { targetCategoryId ->
                onDeleteCategoryAndReassign(cat, targetCategoryId)
                deletingCategory = null
            },
            onDismiss = { deletingCategory = null }
        )
    }
}

@Composable
private fun CategoryManagementRow(
    category: CategoryEntity,
    txCount: Int,
    budgetCount: Int,
    fixedCount: Int,
    ruleCount: Int,
    canDelete: Boolean,
    showReorderControls: Boolean = false,
    canMoveUp: Boolean = false,
    canMoveDown: Boolean = false,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val usageSummary = buildList {
        if (txCount > 0) add("$txCount Buchung${if (txCount == 1) "" else "en"}")
        if (budgetCount > 0) add("$budgetCount Budget${if (budgetCount == 1) "" else "s"}")
        if (fixedCount > 0) add("$fixedCount Fixposten")
        if (ruleCount > 0) add("$ruleCount Regel${if (ruleCount == 1) "" else "n"}")
    }.ifEmpty { listOf("Noch nicht verwendet") }.joinToString(" · ")

    FinanceCard(
        onClick = onEdit,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CategoryIconBadge(
                    iconKey = category.iconKey,
                    colorHex = category.colorHex,
                    size = 40.dp,
                    iconSize = 20.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val isAnnual = category.budgetPeriod == BudgetPeriod.ANNUAL
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = category.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = if (isAnnual) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.secondaryContainer
                            }
                        ) {
                            Text(
                                text = if (isAnnual) "Jahr" else "Monat",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isAnnual) {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                },
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                    Text(
                        text = usageSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (showReorderControls) {
                    IconButton(
                        onClick = onMoveUp,
                        enabled = canMoveUp,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("category_move_up_${category.id}")
                    ) {
                        Icon(
                            Icons.Rounded.KeyboardArrowUp,
                            contentDescription = "Kategorie nach oben verschieben",
                            tint = if (canMoveUp) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            }
                        )
                    }
                    IconButton(
                        onClick = onMoveDown,
                        enabled = canMoveDown,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("category_move_down_${category.id}")
                    ) {
                        Icon(
                            Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Kategorie nach unten verschieben",
                            tint = if (canMoveDown) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            }
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("category_edit_btn_${category.id}")
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = "Kategorie bearbeiten")
                }
                IconButton(
                    onClick = onDelete,
                    enabled = canDelete,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("category_delete_btn_${category.id}")
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = "Kategorie löschen",
                        tint = if (canDelete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    )
                }
            }
        }
    }
}

@Composable
internal fun DeleteCategoryReassignDialog(
    category: CategoryEntity,
    allCategories: List<CategoryEntity>,
    allBudgets: List<BudgetEntity>,
    affectedTxCount: Int,
    affectedBudgetCount: Int,
    affectedFixedCount: Int,
    affectedRuleCount: Int,
    onConfirmDelete: (targetCategoryId: Long) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalFinanceColors.current
    val candidates = remember(allCategories, category.id) {
        val others = allCategories.filter { it.id != category.id }
        // Prioritize same type (expense vs income), then user sortOrder, then alphabetical
        others.sortedWith(
            compareByDescending<CategoryEntity> { it.isIncome == category.isIncome }
                .thenBy { it.sortOrder }
                .thenBy { it.name.lowercase() }
        )
    }

    val defaultTargetId = remember(candidates, category) {
        val preferredName = if (category.isIncome) "Einkommen" else "Sonstiges"
        candidates.firstOrNull { it.name.equals(preferredName, ignoreCase = true) }?.id
            ?: candidates.firstOrNull { it.isIncome == category.isIncome }?.id
            ?: candidates.firstOrNull()?.id
    }

    var selectedTargetId by remember(category.id, defaultTargetId) { mutableStateOf(defaultTargetId) }
    var search by remember { mutableStateOf("") }

    val filteredCandidates = remember(candidates, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) candidates
        else candidates.filter { it.name.lowercase().contains(q) }
    }

    val willMergeBudget = remember(allBudgets, allCategories, category.id, selectedTargetId) {
        val targetId = selectedTargetId ?: return@remember false
        val targetPeriod = allCategories.firstOrNull { it.id == targetId }?.budgetPeriod ?: BudgetPeriod.MONTHLY
        val hasSourceBudget = allBudgets.any { it.categoryId == category.id }
        hasSourceBudget && allBudgets.any { it.categoryId == targetId && it.period == targetPeriod }
    }

    val affectedSummary = buildList {
        if (affectedTxCount > 0) add("$affectedTxCount Buchung${if (affectedTxCount == 1) "" else "en"}")
        if (affectedBudgetCount > 0) add("$affectedBudgetCount Budget${if (affectedBudgetCount == 1) "" else "s"}")
        if (affectedFixedCount > 0) add("$affectedFixedCount Fixposten")
        if (affectedRuleCount > 0) add("$affectedRuleCount Händler-Regel${if (affectedRuleCount == 1) "" else "n"}")
    }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        horizontalPadding = 16.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
                Text(
                    text = "„${category.name}“ löschen",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Wähle die Ziel-Kategorie, auf die alle verknüpften Einträge automatisch umgezogen werden:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (affectedSummary.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Info,
                                contentDescription = null,
                                tint = ext.accentText,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Betroffen: ${affectedSummary.joinToString(" · ")}",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }
                }

                if (willMergeBudget) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = ext.warning.copy(alpha = 0.16f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.WarningAmber,
                                contentDescription = null,
                                tint = ext.warning,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Die Ziel-Kategorie hat bereits ein Budget im selben Zeitraum – die Budget-Limits werden automatisch zusammengeführt.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.warning
                            )
                        }
                    }
                }

                if (candidates.size > 6) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Ziel-Kategorie suchen…") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    contentPadding = PaddingValues(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredCandidates, key = { it.id }) { target ->
                        val isSelected = target.id == selectedTargetId
                        Surface(
                            onClick = { selectedTargetId = target.id },
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            },
                            border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("reassign_target_cat_${target.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CategoryIconBadge(
                                    iconKey = target.iconKey,
                                    colorHex = target.colorHex,
                                    size = 34.dp,
                                    iconSize = 18.dp
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = target.name,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                    Text(
                                        text = "${if (target.isIncome) "Einnahme" else "Ausgabe"} · ${if (target.budgetPeriod == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = "Ausgewählt",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { selectedTargetId?.let(onConfirmDelete) },
                        enabled = selectedTargetId != null,
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.testTag("confirm_delete_category_btn")
                    ) {
                        Text("Umziehen & löschen")
                    }
                }
            }
        }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MerchantRuleEditDialog(
    existing: MerchantRuleEntity?,
    categories: List<CategoryEntity>,
    fixedItems: List<FixedItemEntity> = emptyList(),
    onDismiss: () -> Unit,
    onSave: (
        pattern: String,
        displayName: String,
        categoryId: Long,
        applyToExisting: Boolean,
        linkedFixedItemId: Long?
    ) -> Unit
) {
    var pattern by remember(existing) { mutableStateOf(existing?.pattern.orEmpty()) }
    // Optional: empty keeps the bank's merchant name, a text renames matching bookings to it
    var displayName by remember(existing) { mutableStateOf(existing?.displayNameOverride.orEmpty()) }
    var displayNameEdited by remember(existing) { mutableStateOf(false) }
    var selectedCatId by remember(existing, categories) {
        mutableLongStateOf(
            existing?.categoryId?.takeIf { id -> categories.any { it.id == id } }
                ?: categories.firstOrNull { !it.isIncome }?.id
                ?: categories.firstOrNull()?.id
                ?: 0L
        )
    }
    var selectedFixedItemId by remember(existing) { mutableStateOf(existing?.linkedFixedItemId) }
    var applyToExisting by remember(existing) { mutableStateOf(true) }
    var showCategoryPicker by remember { mutableStateOf(false) }

    val selectedCat = remember(categories, selectedCatId) {
        categories.firstOrNull { it.id == selectedCatId }
    }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        horizontalPadding = 16.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
                Text(
                    text = if (existing == null) "Neue Händler-Regel" else "Händler-Regel bearbeiten",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = pattern,
                        onValueChange = { pattern = it },
                        label = { Text("Enthält Text / Händlername") },
                        placeholder = { Text("z. B. REWE oder Deichmann") },
                        supportingText = if (pattern.isNotBlank() && !CsvBankImporter.isValidRulePattern(pattern)) {
                            { Text("Mindestens 2 Zeichen") }
                        } else null,
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("merchant_rule_pattern_input")
                    )
                    OutlinedTextField(
                        value = displayName,
                        onValueChange = {
                            displayName = it
                            displayNameEdited = true
                        },
                        label = { Text("Anzeigename (optional)") },
                        placeholder = { Text("leer = Name aus der Buchung behalten") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("merchant_rule_display_name_input")
                    )

                    Text(
                            text = "Ziel-Kategorie",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Surface(
                            onClick = { showCategoryPicker = true },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("merchant_rule_category_picker_btn")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (selectedCat != null) {
                                    CategoryIconBadge(
                                        iconKey = selectedCat.iconKey,
                                        colorHex = selectedCat.colorHex,
                                        size = 34.dp,
                                        iconSize = 18.dp
                                    )
                                    Spacer(Modifier.width(12.dp))
                                }
                                Text(
                                    text = selectedCat?.name ?: "Kategorie auswählen",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "Kategorie ändern",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (fixedItems.isNotEmpty()) {
                            Text(
                                text = "Mit Fixposten verknüpfen (optional)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = selectedFixedItemId == null,
                                    onClick = { selectedFixedItemId = null },
                                    label = { Text("Kein Fixposten") },
                                    modifier = Modifier.testTag("merchant_rule_fixed_none")
                                )
                                fixedItems.forEach { fix ->
                                    val prefix = if (fix.type == FixedItemType.INCOME) "+" else ""
                                    FilterChip(
                                        selected = selectedFixedItemId == fix.id,
                                        onClick = {
                                            selectedFixedItemId = fix.id
                                            if (fix.categoryId != null) {
                                                selectedCatId = fix.categoryId
                                            }
                                        },
                                        label = { Text("$prefix${fix.title}") },
                                        modifier = Modifier.testTag("merchant_rule_fixed_${fix.id}")
                                    )
                                }
                            }
                        }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { applyToExisting = !applyToExisting }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = applyToExisting,
                            onCheckedChange = { applyToExisting = it },
                            modifier = Modifier.testTag("merchant_rule_apply_existing_checkbox")
                        )
                        Column {
                            Text(
                                text = "Sofort auf bestehende Buchungen anwenden",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Aktualisiert passende Buchungen & Fixposten (manuell zugewiesene Kategorien bleiben erhalten)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(28.dp))
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (CsvBankImporter.isValidRulePattern(pattern)) {
                                val trimmed = pattern.trim()
                                onSave(
                                    trimmed,
                                    when {
                                        displayNameEdited -> displayName.trim()
                                        existing != null -> CsvBankImporter.ruleDisplayNameOnSave(existing, trimmed)
                                        else -> ""
                                    },
                                    selectedCatId,
                                    applyToExisting,
                                    selectedFixedItemId
                                )
                            }
                        },
                        enabled = CsvBankImporter.isValidRulePattern(pattern) && (selectedCatId > 0L || selectedFixedItemId != null),
                        modifier = Modifier.testTag("merchant_rule_save_btn")
                    ) {
                        Text("Speichern")
                    }
                }
            }
        }

    if (showCategoryPicker) {
        CategoryPickerDialog(
            title = "Ziel-Kategorie wählen",
            subtitle = pattern.takeIf { it.isNotBlank() },
            categories = categories,
            selectedCategoryId = selectedCatId,
            showRememberToggle = false,
            onSelect = { catId, _ ->
                selectedCatId = catId
                showCategoryPicker = false
            },
            onDismiss = { showCategoryPicker = false }
        )
    }
}
