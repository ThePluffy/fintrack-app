// BudgetEditDialog: create or edit a monthly/annual budget, incl. its allocations.
// Opened from FinanzKompassApp when a budget is added or tapped in the budget overview.

package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.IconAndColorPickerSection
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BudgetEditDialog(
    existing: BudgetEntity?,
    initialName: String = existing?.name.orEmpty(),
    initialLimitCents: Long = existing?.limitCents ?: 0L,
    initialPeriod: String = existing?.period ?: BudgetPeriod.MONTHLY,
    initialCategoryId: Long? = existing?.categoryId,
    initialIconKey: String? = null,
    initialColorHex: String? = null,
    categories: List<CategoryEntity>,
    otherBudgets: List<BudgetEntity> = emptyList(),
    activeAllocations: List<BudgetAllocationEntity> = emptyList(),
    onRemoveAllocation: ((BudgetAllocationEntity) -> Unit)? = null,
    onDismiss: () -> Unit,
    onDelete: ((BudgetEntity) -> Unit)? = null,
    onSave: (name: String, categoryId: Long?, limitCents: Long, period: String, iconKey: String, colorHex: String) -> Unit
) {
    val ext = LocalFinanceColors.current
    val expenseCats = remember(categories) { categories.filter { !it.isIncome }.ifEmpty { categories } }
    var name by remember { mutableStateOf(initialName) }
    var limitText by remember { mutableStateOf(if (initialLimitCents > 0L) CurrencyUtils.centsToEditText(initialLimitCents) else "") }
    var period by remember { mutableStateOf(initialPeriod) }
    var showValidationErrors by remember { mutableStateOf(false) }
    // When creating a brand-new budget without an explicit initialCategoryId, default to creating a new category (null)
    var categoryId by remember {
        mutableStateOf<Long?>(
            if (existing != null) existing.categoryId else initialCategoryId
        )
    }
    var categoryDropdownExpanded by remember { mutableStateOf(false) }
    var iconKey by remember {
        mutableStateOf(
            existing?.iconKey
                ?: initialIconKey
                ?: expenseCats.firstOrNull { it.id == categoryId }?.iconKey
                ?: "pie_chart"
        )
    }
    var colorHex by remember {
        mutableStateOf(
            existing?.colorHex
                ?: initialColorHex
                ?: expenseCats.firstOrNull { it.id == categoryId }?.colorHex
                ?: "#857AF5"
        )
    }
    val budgetedCategoryIds = remember(otherBudgets, existing?.id) {
        otherBudgets.filter { it.id != existing?.id }.map { it.categoryId }.toSet()
    }
    val freeExpenseCats = remember(expenseCats, budgetedCategoryIds) {
        expenseCats.filter { it.id !in budgetedCategoryIds }
    }
    val budgetedExpenseCats = remember(expenseCats, budgetedCategoryIds) {
        expenseCats.filter { it.id in budgetedCategoryIds }
    }
    val matchedExistingByName = remember(expenseCats, name) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) null else expenseCats.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
    }
    val effectiveConflictCategoryId = categoryId ?: matchedExistingByName?.id
    // Another budget with the same category & period would count the same bookings twice
    val conflictingBudget = otherBudgets.firstOrNull {
        it.id != existing?.id && effectiveConflictCategoryId != null && it.categoryId == effectiveConflictCategoryId && it.period == period
    }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("budget_edit_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    if (existing == null) "Budget anlegen / anpassen" else "Budget bearbeiten",
                    style = MaterialTheme.typography.titleLarge
                )
                ChoiceDropdown(
                    label = "Budgetart",
                    options = listOf(
                        DropdownOption(BudgetPeriod.MONTHLY, "Monatsbudget"),
                        DropdownOption(BudgetPeriod.ANNUAL, "Jahresbudget")
                    ),
                    selected = period,
                    onSelect = { period = it }
                )
                val nameInvalid = showValidationErrors && name.isBlank()
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = {
                        Text(
                            if (categoryId == null) "Name für neues Budget & Kategorie (z. B. Hobby, Urlaub)"
                            else "Budget-Name (z. B. Lebensmittel, Urlaub)"
                        )
                    },
                    isError = nameInvalid,
                    supportingText = if (nameInvalid) {
                        { Text("Bitte einen Namen eingeben") }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("budget_name_input")
                )
                val limitInvalid = showValidationErrors && (CurrencyUtils.parseEuroInputToCents(limitText) ?: 0L) <= 0L
                OutlinedTextField(
                    value = limitText,
                    onValueChange = { limitText = it },
                    label = { Text("Limit (€)") },
                    isError = limitInvalid,
                    supportingText = if (limitInvalid) {
                        { Text("Bitte ein Limit größer 0 eingeben") }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("budget_limit_input")
                )
                val selectedCat = expenseCats.firstOrNull { it.id == categoryId }
                Text("Kategorie", style = MaterialTheme.typography.labelLarge)
                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { categoryDropdownExpanded = true }
                            .testTag("budget_category_dropdown")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (selectedCat == null) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Neue Kategorie erstellen",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (matchedExistingByName != null) {
                                            "Übernimmt bestehende Kategorie „${matchedExistingByName.name}“"
                                        } else {
                                            "Erstellt automatisch eine Kategorie mit dem Budget-Namen"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                CategoryIconBadge(
                                    iconKey = selectedCat.iconKey,
                                    colorHex = selectedCat.colorHex,
                                    size = 32.dp,
                                    iconSize = 17.dp
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = selectedCat.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = if (selectedCat.id in budgetedCategoryIds) {
                                            "Bestehende Kategorie · hat bereits ein Budget"
                                        } else {
                                            "Bestehende Kategorie"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Icon(
                                imageVector = if (categoryDropdownExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Kategorie auswählen",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = categoryDropdownExpanded,
                        onDismissRequest = { categoryDropdownExpanded = false },
                        modifier = Modifier.heightIn(max = 320.dp)
                    ) {
                        if (existing == null) {
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("Neue Kategorie erstellen", fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "Primär · legt Kategorie automatisch an",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Add, contentDescription = null, tint = ext.accentText)
                                },
                                trailingIcon = if (categoryId == null) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = ext.accentText) }
                                } else null,
                                onClick = {
                                    val prevCat = expenseCats.firstOrNull { it.id == categoryId }
                                    if (prevCat != null && name.equals(prevCat.name, ignoreCase = true)) {
                                        name = ""
                                    }
                                    categoryId = null
                                    categoryDropdownExpanded = false
                                },
                                modifier = Modifier.testTag("budget_category_new_option")
                            )
                            if (expenseCats.isNotEmpty()) {
                                HorizontalDivider()
                            }
                        }

                        fun selectExistingCategory(cat: CategoryEntity) {
                            val prevCat = expenseCats.firstOrNull { it.id == categoryId }
                            val targetPeriod = if (existing == null) cat.budgetPeriod else period
                            val existingForCat = if (existing == null) {
                                otherBudgets.firstOrNull { it.categoryId == cat.id && it.period == targetPeriod }
                            } else null
                            categoryId = cat.id
                            if (existing == null) period = targetPeriod
                            if (existingForCat != null) {
                                name = existingForCat.name
                                iconKey = existingForCat.iconKey
                                colorHex = existingForCat.colorHex
                            } else {
                                if (name.isBlank() || (prevCat != null && name.equals(prevCat.name, ignoreCase = true))) {
                                    name = cat.name
                                }
                                iconKey = cat.iconKey
                                colorHex = cat.colorHex
                            }
                            categoryDropdownExpanded = false
                        }

                        freeExpenseCats.forEach { cat ->
                            val label = if (cat.budgetPeriod == BudgetPeriod.ANNUAL) "${cat.name} · Jahr" else cat.name
                            DropdownMenuItem(
                                text = { Text(label) },
                                leadingIcon = {
                                    CategoryIconBadge(
                                        iconKey = cat.iconKey,
                                        colorHex = cat.colorHex,
                                        size = 26.dp,
                                        iconSize = 14.dp
                                    )
                                },
                                trailingIcon = if (categoryId == cat.id) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = ext.accentText) }
                                } else null,
                                onClick = { selectExistingCategory(cat) },
                                modifier = Modifier.testTag("budget_category_option_${cat.id}")
                            )
                        }

                        if (freeExpenseCats.isNotEmpty() && budgetedExpenseCats.isNotEmpty()) {
                            HorizontalDivider()
                        }

                        budgetedExpenseCats.forEach { cat ->
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text("${cat.name} (hat bereits ein Budget)")
                                    }
                                },
                                leadingIcon = {
                                    CategoryIconBadge(
                                        iconKey = cat.iconKey,
                                        colorHex = cat.colorHex,
                                        size = 26.dp,
                                        iconSize = 14.dp
                                    )
                                },
                                trailingIcon = if (categoryId == cat.id) {
                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = ext.accentText) }
                                } else null,
                                onClick = { selectExistingCategory(cat) },
                                modifier = Modifier.testTag("budget_category_option_${cat.id}")
                            )
                        }
                    }
                }
                if (conflictingBudget != null) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ext.warning.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (existing == null) {
                                "Für diese Kategorie gibt es bereits das ${if (period == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"} „${conflictingBudget.name}“ (${CurrencyUtils.formatEuro(conflictingBudget.limitCents)}). Speichern aktualisiert dieses Budget, statt ein zweites anzulegen – sonst würden Ausgaben doppelt gezählt."
                            } else {
                                "Für diese Kategorie gibt es bereits das Budget „${conflictingBudget.name}“. Bitte eine andere Kategorie wählen oder das bestehende Budget anpassen."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.warning,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }
                if (selectedCat != null && selectedCat.budgetPeriod != period) {
                    Text(
                        text = "Hinweis: Die Kategorie „${selectedCat.name}“ wird beim Speichern automatisch auf ${if (period == BudgetPeriod.ANNUAL) "Jahresbudget" else "Monatsbudget"} umgestellt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.accentText
                    )
                }
                if (existing != null && activeAllocations.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "Umgelegtes freies Geld (+${CurrencyUtils.formatEuro(activeAllocations.sumOf { it.amountCents })})",
                                style = MaterialTheme.typography.labelLarge,
                                color = ext.freeMoney
                            )
                            activeAllocations.forEach { alloc ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    val scopeLabel = if (alloc.targetYearMonth.isNotBlank()) {
                                        DateUtils.formatMonthYearGerman(alloc.targetYearMonth)
                                    } else {
                                        "Jahr ${alloc.year}"
                                    }
                                    Text(
                                        text = "+${CurrencyUtils.formatEuro(alloc.amountCents)} ($scopeLabel)",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (onRemoveAllocation != null) {
                                        IconButton(onClick = { onRemoveAllocation(alloc) }) {
                                            Icon(
                                                imageVector = Icons.Rounded.DeleteOutline,
                                                contentDescription = "Umlage entfernen",
                                                tint = ext.negative
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                IconAndColorPickerSection(
                    selectedIconKey = iconKey,
                    onIconSelected = { iconKey = it },
                    selectedColorHex = colorHex,
                    onColorSelected = { colorHex = it }
                )
                Spacer(Modifier.height(28.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (existing != null && onDelete != null) {
                    TextButton(
                        onClick = { onDelete(existing) },
                        colors = ButtonDefaults.textButtonColors(contentColor = ext.negative)
                    ) { Text("Löschen") }
                } else Spacer(Modifier.width(1.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Button(
                        // Editing an existing budget onto an already budgeted category is not allowed
                        enabled = existing == null || conflictingBudget == null,
                        onClick = {
                            val cents = CurrencyUtils.parseEuroInputToCents(limitText) ?: 0L
                            if (name.isNotBlank() && cents > 0L) {
                                onSave(name, categoryId, cents, period, iconKey, colorHex)
                            } else {
                                showValidationErrors = true
                            }
                        }
                    ) { Text("Speichern") }
                }
            }
        }
    }
}
