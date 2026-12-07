package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.example.ai.UploadedContractAnalysis
import com.example.data.model.AccountEntity
import com.example.viewmodel.BalanceTakeoverState
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.AccountType
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.SavingsGoalEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.IndividualTariff
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.IconAndColorPickerSection
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors
import kotlin.math.roundToLong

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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = period == BudgetPeriod.MONTHLY,
                        onClick = { period = BudgetPeriod.MONTHLY },
                        label = { Text("Monatsbudget") }
                    )
                    FilterChip(
                        selected = period == BudgetPeriod.ANNUAL,
                        onClick = { period = BudgetPeriod.ANNUAL },
                        label = { Text("Jahresbudget") }
                    )
                }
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

@Composable
fun BudgetReallocationDialog(
    reduceBudget: BudgetEntity,
    suggestedReduceLimitCents: Long,
    targetBudgetName: String,
    existingTargetLimitCents: Long?,
    suggestedTargetLimitCents: Long,
    period: String,
    reason: String,
    maxAllowedNetIncreaseCents: Long,
    onDismiss: () -> Unit,
    onConfirm: (newReduceLimitCents: Long, newIncreaseLimitCents: Long) -> Unit
) {
    val ext = LocalFinanceColors.current
    val periodUnit = if (period == BudgetPeriod.ANNUAL) "/Jahr" else "/Monat"
    var reduceText by remember(reduceBudget.id, suggestedReduceLimitCents) {
        mutableStateOf(CurrencyUtils.centsToEditText(suggestedReduceLimitCents))
    }
    var targetText by remember(targetBudgetName, suggestedTargetLimitCents) {
        mutableStateOf(CurrencyUtils.centsToEditText(suggestedTargetLimitCents))
    }

    val parsedReduce = CurrencyUtils.parseEuroInputToCents(reduceText) ?: 0L
    val parsedTarget = CurrencyUtils.parseEuroInputToCents(targetText) ?: 0L
    val baseTarget = existingTargetLimitCents ?: 0L
    val freedCents = reduceBudget.limitCents - parsedReduce
    val addedCents = parsedTarget - baseTarget
    val netDeltaCents = addedCents - freedCents

    val isReduceValid = parsedReduce in 100L until reduceBudget.limitCents
    val isTargetValid = parsedTarget > baseTarget && parsedTarget >= 100L
    val exceedsIncome = netDeltaCents > 0L && netDeltaCents > maxAllowedNetIncreaseCents
    val canSave = isReduceValid && isTargetValid && !exceedsIncome

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("budget_reallocation_dialog")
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
                Text("Budgets gleichzeitig umschichten", style = MaterialTheme.typography.titleLarge)
                if (reason.isNotBlank()) {
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "1. Senken: ${reduceBudget.name}",
                            style = MaterialTheme.typography.titleSmall,
                            color = ext.positive
                        )
                        Text(
                            text = "Aktuelles Limit: ${CurrencyUtils.formatEuro(reduceBudget.limitCents)}$periodUnit",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = reduceText,
                            onValueChange = { reduceText = it },
                            label = { Text("Neues niedrigeres Limit (€)") },
                            isError = reduceText.isNotBlank() && !isReduceValid,
                            supportingText = if (reduceText.isNotBlank() && !isReduceValid) {
                                { Text("Muss größer 0 € und kleiner als ${CurrencyUtils.formatEuro(reduceBudget.limitCents)} sein") }
                            } else null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "2. Erhöhen: $targetBudgetName",
                            style = MaterialTheme.typography.titleSmall,
                            color = ext.accentText
                        )
                        Text(
                            text = if (existingTargetLimitCents != null) {
                                "Aktuelles Limit: ${CurrencyUtils.formatEuro(existingTargetLimitCents)}$periodUnit"
                            } else {
                                "Neues Budget ($periodUnit)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = targetText,
                            onValueChange = { targetText = it },
                            label = { Text("Neues höheres Limit (€)") },
                            isError = targetText.isNotBlank() && !isTargetValid,
                            supportingText = if (targetText.isNotBlank() && !isTargetValid) {
                                { Text("Muss über ${CurrencyUtils.formatEuro(baseTarget)} liegen") }
                            } else null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                val netColor = when {
                    exceedsIncome -> ext.negative
                    netDeltaCents <= 0L -> ext.positive
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Text(
                    text = if (exceedsIncome) {
                        "Einnahmen reichen nicht für +${CurrencyUtils.formatEuro(netDeltaCents)} Netto-Erhöhung (max. ${CurrencyUtils.formatEuro(maxAllowedNetIncreaseCents.coerceAtLeast(0L))} frei)."
                    } else {
                        "Gesamtauswirkung auf deine Budgets: ${CurrencyUtils.formatEuro(netDeltaCents, showPlus = true)}$periodUnit (Budgetnamen bleiben unverändert)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = netColor,
                    fontWeight = if (exceedsIncome) FontWeight.SemiBold else FontWeight.Normal
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = canSave,
                    onClick = { onConfirm(parsedReduce, parsedTarget) }
                ) {
                    Text("Beide übernehmen")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AllocateFreeYearMoneyDialog(
    freeYearMoneyCents: Long,
    budgets: List<BudgetEntity>,
    onDismiss: () -> Unit,
    onConfirm: (budget: BudgetEntity, partCents: Long) -> Unit
) {
    var selectedBudget by remember { mutableStateOf(budgets.firstOrNull()) }
    var amountText by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Teilbetrag auf Budget umlegen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Verfügbares freies Jahresgeld: ${CurrencyUtils.formatEuro(freeYearMoneyCents)}",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text("Ziel-Budget wählen:", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    budgets.forEach { b ->
                        FilterChip(
                            selected = selectedBudget?.id == b.id,
                            onClick = { selectedBudget = b },
                            label = { Text(b.name) }
                        )
                    }
                }
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Teilbetrag (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(25, 50, 75).forEach { pct ->
                        OutlinedButton(
                            onClick = {
                                val part = (freeYearMoneyCents * pct / 100.0).roundToLong()
                                amountText = CurrencyUtils.centsToEditText(part)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("$pct %") }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cents = (CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L)
                        .coerceAtMost(freeYearMoneyCents)
                    val target = selectedBudget
                    if (target != null && cents > 0L) {
                        onConfirm(target, cents)
                    }
                }
            ) { Text("Umlegen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MonthEndSavingsDialog(
    yearMonth: String,
    currentAvailableCents: Long,
    existingSavedCents: Long,
    savingsGoalsEnabled: Boolean,
    savingsGoals: List<SavingsGoalEntity>,
    onDismiss: () -> Unit,
    onConfirm: (savedCents: Long, targetGoalId: Long?) -> Unit,
    hasExistingEntry: Boolean = false,
    existingGoalId: Long? = null
) {
    var amountText by remember {
        mutableStateOf(if (existingSavedCents > 0L) CurrencyUtils.centsToEditText(existingSavedCents) else "")
    }
    // When editing an existing month entry, keep its previous goal preselected instead of the first goal
    var selectedGoalId by remember {
        mutableStateOf(
            if (hasExistingEntry) existingGoalId?.takeIf { id -> savingsGoals.any { it.id == id } }
            else savingsGoals.firstOrNull()?.id
        )
    }

    val ext = LocalFinanceColors.current
    val maxSuggestedCents = (currentAvailableCents + existingSavedCents).coerceAtLeast(0L)
    val enteredCents = (CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L).coerceAtLeast(0L)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Monatsende: Wie viel sparen?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Für ${DateUtils.formatMonthYearGerman(yearMonth)} sind ca. ${CurrencyUtils.formatEuro(currentAvailableCents.coerceAtLeast(0L))} frei.\n" +
                        "Der gesparte Betrag wird geschützt zurückgelegt und fließt NICHT ins freie Jahresgeld – der Rest landet automatisch im freien Jahresgeld.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Sparbetrag (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (enteredCents > maxSuggestedCents && enteredCents > 0L) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = ext.warning.copy(alpha = 0.14f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "Hinweis: Der Betrag liegt über dem Monatsüberschuss (${CurrencyUtils.formatEuro(maxSuggestedCents)}).",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.warning,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }
                if (hasExistingEntry && existingSavedCents > 0L) {
                    TextButton(
                        onClick = { onConfirm(0L, null) }
                    ) {
                        Text("Gespeicherten Sparbetrag zurücksetzen (0 €)", color = ext.negative)
                    }
                }
                if (savingsGoalsEnabled && savingsGoals.isNotEmpty()) {
                    Text("Auf Sparziel anrechnen (optional):", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = selectedGoalId == null,
                            onClick = { selectedGoalId = null },
                            label = { Text("Kein Ziel") }
                        )
                        savingsGoals.forEach { goal ->
                            FilterChip(
                                selected = selectedGoalId == goal.id,
                                onClick = { selectedGoalId = goal.id },
                                label = { Text(goal.name) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cents = (CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L).coerceAtLeast(0L)
                    onConfirm(cents, if (savingsGoalsEnabled) selectedGoalId else null)
                }
            ) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FixedItemEditDialog(
    existing: FixedItemEntity?,
    prefillFromContract: UploadedContractAnalysis? = null,
    initialType: String = existing?.type ?: FixedItemType.EXPENSE,
    categories: List<CategoryEntity>,
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onDelete: ((FixedItemEntity) -> Unit)? = null,
    onSave: (
        title: String,
        type: String,
        amountCents: Long,
        interval: String,
        dayOfMonth: Int,
        categoryId: Long?,
        accountId: Long?,
        isContract: Boolean,
        providerName: String,
        cancellationDays: Int,
        cancellationMonths: Int,
        contractEndDate: String,
        startYearMonthInput: String,
        tariffDetails: String,
        switchDisadvantages: String,
        isBestTariff: Boolean
    ) -> Unit
) {
    val ext = LocalFinanceColors.current
    val initialCatId = remember(existing, prefillFromContract, categories) {
        existing?.categoryId ?: prefillFromContract?.suggestedCategoryName?.takeIf { it.isNotBlank() }?.let { sugName ->
            categories.firstOrNull {
                it.name.equals(sugName, ignoreCase = true) ||
                    it.name.contains(sugName, ignoreCase = true) ||
                    sugName.contains(it.name, ignoreCase = true)
            }?.id
        }
    }
    var title by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.title ?: prefillFromContract?.title.orEmpty())
    }
    var type by remember(existing, prefillFromContract) { mutableStateOf(initialType) }
    var amountText by remember(existing, prefillFromContract) {
        val cents = existing?.amountCents ?: prefillFromContract?.amountCents ?: 0L
        mutableStateOf(if (cents > 0L) CurrencyUtils.centsToEditText(cents) else "")
    }
    var interval by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.interval ?: prefillFromContract?.interval ?: BillingInterval.MONTHLY)
    }
    var dayText by remember(existing, prefillFromContract) {
        mutableStateOf((existing?.dayOfMonth ?: prefillFromContract?.dayOfMonth ?: 1).toString())
    }
    var categoryId by remember(initialCatId) { mutableStateOf(initialCatId) }
    var accountId by remember(existing, accounts) { mutableStateOf(existing?.accountId ?: accounts.firstOrNull()?.id) }
    var isContract by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.isContract ?: (prefillFromContract != null || initialType == FixedItemType.EXPENSE))
    }
    var provider by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.providerName ?: prefillFromContract?.providerName.orEmpty())
    }
    // Notice period in months ("3 Monate zum Laufzeitende") or in days; the same field holds the number
    var noticeInMonths by remember(existing, prefillFromContract) { mutableStateOf((existing?.cancellationNoticeMonths ?: 0) > 0) }
    var noticeDaysText by remember(existing, prefillFromContract) {
        mutableStateOf(
            (existing?.cancellationNoticeMonths?.takeIf { it > 0 }
                ?: existing?.cancellationNoticeDays ?: prefillFromContract?.cancellationNoticeDays ?: 30).toString()
        )
    }
    var endDate by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.contractEndDate ?: prefillFromContract?.contractEndDate.orEmpty())
    }
    var tariffDetails by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.tariffDetails ?: prefillFromContract?.individualDetails.orEmpty())
    }
    var switchDisadvantages by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.switchDisadvantages ?: prefillFromContract?.switchDisadvantages.orEmpty())
    }
    var isBestTariff by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.let { IndividualTariff.isConfirmedBest(it) } ?: false)
    }
    var startText by remember(existing, prefillFromContract) {
        mutableStateOf(
            // Existing items show their stored start (empty = no restriction); new items default to this month
            DateUtils.formatYearMonthForInput(existing?.startYearMonth ?: DateUtils.currentYearMonth())
        )
    }
    val startInvalid = startText.isNotBlank() && DateUtils.parseFlexibleYearMonth(startText) == null
    // Only a warning (not blocking): e.g. AI prefill "unbefristet" is simply ignored for planning
    val endInvalid = endDate.isNotBlank() && DateUtils.parseFlexibleYearMonth(endDate) == null

    val parsedCents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
    val monthlyEq = BillingInterval.monthlyEquivalent(parsedCents, interval)
    var showValidationErrors by remember { mutableStateOf(false) }
    val titleInvalid = showValidationErrors && title.isBlank()
    val amountInvalid = showValidationErrors && parsedCents <= 0L

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("fixed_item_edit_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                    Text(
                        text = when {
                            prefillFromContract != null -> "Vertrag aus Dokument übernehmen"
                            existing == null -> "Neuer Fixposten"
                            else -> "Fixposten bearbeiten"
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                    if (prefillFromContract != null &&
                        prefillFromContract.hasCheaperOption &&
                        prefillFromContract.estimatedMonthlySavingsCents > 0L &&
                        prefillFromContract.assessmentSummary.isNotBlank()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("KI-Vertragsauswertung", style = MaterialTheme.typography.labelLarge, color = ext.accentText)
                                Text(prefillFromContract.assessmentSummary, style = MaterialTheme.typography.bodySmall)
                                if (prefillFromContract.hasCheaperOption && prefillFromContract.estimatedMonthlySavingsCents > 0L) {
                                    Text(
                                        "Geschätztes Sparpotenzial: ca. ${CurrencyUtils.formatEuro(prefillFromContract.estimatedMonthlySavingsCents)}/Monat",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ext.positive
                                    )
                                }
                            }
                        }
                    }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = type == FixedItemType.EXPENSE,
                        onClick = { type = FixedItemType.EXPENSE },
                        label = { Text("Ausgabe") }
                    )
                    FilterChip(
                        selected = type == FixedItemType.INCOME,
                        onClick = { type = FixedItemType.INCOME },
                        label = { Text("Einnahme") }
                    )
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Bezeichnung (z. B. Miete, Gehalt, Versicherung)") },
                    isError = titleInvalid,
                    supportingText = if (titleInvalid) {
                        { Text("Bitte eine Bezeichnung eingeben") }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Betrag pro Intervall (€)") },
                    isError = amountInvalid,
                    supportingText = if (amountInvalid) {
                        { Text("Bitte einen Betrag größer 0 eingeben") }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Intervall", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        BillingInterval.MONTHLY,
                        BillingInterval.QUARTERLY,
                        BillingInterval.SEMI_ANNUAL,
                        BillingInterval.ANNUAL
                    ).forEach { iv ->
                        FilterChip(
                            selected = interval == iv,
                            onClick = { interval = iv },
                            label = { Text(BillingInterval.labelGerman(iv)) }
                        )
                    }
                }
                if (interval != BillingInterval.MONTHLY && parsedCents > 0L) {
                    Text(
                        "Auf den Monat heruntergerechnet: ${CurrencyUtils.formatEuro(monthlyEq)}/Monat",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.accentText
                    )
                }
                OutlinedTextField(
                    value = dayText,
                    onValueChange = { dayText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Fälligkeitstag im Monat (1–31)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it },
                    label = { Text("Gültig ab (Monat)") },
                    placeholder = { Text("z. B. 01.2026") },
                    isError = startInvalid,
                    supportingText = {
                        Text(
                            when {
                                startInvalid -> "Bitte als MM.JJJJ eingeben"
                                startText.isBlank() -> "Leer = ohne Einschränkung."
                                else -> "Automatische Buchungen entstehen erst ab diesem Monat."
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Konto", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    accounts.forEach { acc ->
                        FilterChip(
                            selected = accountId == acc.id,
                            onClick = { accountId = acc.id },
                            label = { Text(acc.name) }
                        )
                    }
                }

                val orderedCats = remember(categories, type) {
                    val targetIncome = type == FixedItemType.INCOME
                    categories.filter { it.isIncome == targetIncome } + categories.filter { it.isIncome != targetIncome }
                }
                Text("Kategorie", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    orderedCats.forEach { cat ->
                        FilterChip(
                            selected = categoryId == cat.id,
                            onClick = { categoryId = cat.id },
                            label = { Text(cat.name) }
                        )
                    }
                }

                if (type == FixedItemType.EXPENSE) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isContract, onCheckedChange = { isContract = it })
                        Text("Vertrag / Abo (im monatlichen Tarif-Check prüfen)", style = MaterialTheme.typography.bodySmall)
                    }
                    if (isContract) {
                        OutlinedTextField(
                            value = provider,
                            onValueChange = { provider = it },
                            label = { Text("Anbieter (optional, z. B. Telekom, Allianz)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = noticeDaysText,
                                onValueChange = { noticeDaysText = it.filter { ch -> ch.isDigit() } },
                                label = { Text(if (noticeInMonths) "Kündigungsfrist (Monate)" else "Kündigungsfrist (Tage)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = endDate,
                                onValueChange = { endDate = it },
                                label = { Text("Laufzeit bis") },
                                placeholder = { Text("z. B. 12.2027") },
                                isError = endInvalid,
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !noticeInMonths,
                                onClick = { noticeInMonths = false },
                                label = { Text("Frist in Tagen") }
                            )
                            FilterChip(
                                selected = noticeInMonths,
                                onClick = { noticeInMonths = true },
                                label = { Text("Frist in Monaten") },
                                modifier = Modifier.testTag("fixed_notice_months_chip")
                            )
                        }
                        Text(
                            text = if (endInvalid) {
                                "„Laufzeit bis“ nicht als Datum erkannt – wird bei der Planung ignoriert (Format MM.JJJJ)."
                            } else {
                                "„Laufzeit bis“ ist das Ende der aktuellen Laufzeit, daraus berechnet der Kündigungswecker die Frist. " +
                                    "Ohne Kündigung läuft der Vertrag danach weiter und bleibt eingeplant."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (endInvalid) ext.negative else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = tariffDetails,
                            onValueChange = { tariffDetails = it },
                            label = { Text("Deine individuellen Tarifdaten") },
                            placeholder = { Text("z. B. SF 10 / 40 %, jüngster Fahrer 1990, 12.000 km") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth().testTag("fixed_tariff_details")
                        )
                        OutlinedTextField(
                            value = switchDisadvantages,
                            onValueChange = { switchDisadvantages = it },
                            label = { Text("Entfällt bei einem Wechsel") },
                            placeholder = { Text("z. B. Young-Driver-Hochstufung") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth().testTag("fixed_switch_disadvantages")
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = isBestTariff,
                                onCheckedChange = { isBestTariff = it },
                                modifier = Modifier.testTag("fixed_best_tariff")
                            )
                            Text(
                                "Günstigster Tarif für mich – ein Jahr lang keinen Wechsel vorschlagen",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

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
                        onClick = {
                            val cents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
                            if (title.isNotBlank() && cents > 0L && !startInvalid) {
                                onSave(
                                    title,
                                    type,
                                    cents,
                                    interval,
                                    dayText.toIntOrNull()?.coerceIn(1, 31) ?: 1,
                                    categoryId,
                                    accountId,
                                    isContract,
                                    provider,
                                    if (noticeInMonths) 0 else noticeDaysText.toIntOrNull() ?: 30,
                                    if (noticeInMonths) (noticeDaysText.toIntOrNull() ?: 0).coerceIn(0, 36) else 0,
                                    // "Laufzeit bis" only applies to contracts
                                    if (type == FixedItemType.EXPENSE && isContract) endDate else "",
                                    startText,
                                    tariffDetails,
                                    switchDisadvantages,
                                    type == FixedItemType.EXPENSE && isContract && isBestTariff
                                )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountEditDialog(
    existing: AccountEntity?,
    currentBalanceCents: Long = existing?.initialBalanceCents ?: 0L,
    onDismiss: () -> Unit,
    onDelete: ((account: AccountEntity, moveBookingsToAccountId: Long?) -> Unit)? = null,
    onSave: (name: String, accountType: String, targetCurrentBalanceCents: Long?, iconKey: String, colorHex: String) -> Unit,
    otherAccounts: List<AccountEntity> = emptyList(),
    linkedBookingsCount: Int = 0
) {
    val ext = LocalFinanceColors.current
    var showMoveBookingsDialog by remember { mutableStateOf(false) }
    if (showMoveBookingsDialog && existing != null && onDelete != null) {
        DeleteAccountWithBookingsDialog(
            account = existing,
            bookingsCount = linkedBookingsCount,
            otherAccounts = otherAccounts,
            onDismiss = { showMoveBookingsDialog = false },
            onConfirm = { targetId ->
                showMoveBookingsDialog = false
                onDelete(existing, targetId)
            }
        )
    }
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var accountType by remember { mutableStateOf(existing?.accountType ?: AccountType.CHECKING) }
    val initialBalanceText = remember(existing?.id, currentBalanceCents) {
        if (existing != null) CurrencyUtils.centsToSignedEditText(currentBalanceCents) else ""
    }
    var balanceText by remember(existing?.id) { mutableStateOf(initialBalanceText) }
    var iconKey by remember { mutableStateOf(existing?.iconKey ?: "account_balance") }
    var colorHex by remember { mutableStateOf(existing?.colorHex ?: "#00A89D") }
    var showValidationErrors by remember { mutableStateOf(false) }

    val bookingsDeltaCents = if (existing == null) 0L else currentBalanceCents - existing.initialBalanceCents
    val parsedBalanceCents = if (balanceText.isBlank()) 0L else CurrencyUtils.parseEuroInputToCents(balanceText)
    val balanceInvalid = balanceText.isNotBlank() && parsedBalanceCents == null
    val isNegativeInput = balanceText.trim().startsWith("-")
    val nameInvalid = showValidationErrors && name.isBlank()

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("account_edit_dialog")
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
                Text(if (existing == null) "Neues Konto" else "Konto bearbeiten", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Kontoname (z. B. Girokonto, Tagesgeld, PayPal)") },
                    isError = nameInvalid,
                    supportingText = if (nameInvalid) {
                        { Text("Bitte einen Kontonamen eingeben") }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("account_name_field")
                )
                OutlinedTextField(
                    value = balanceText,
                    onValueChange = { balanceText = it },
                    label = { Text("Aktueller Kontostand (€)") },
                    placeholder = { Text("0,00") },
                    isError = balanceInvalid && (showValidationErrors || balanceText.trim() != "-"),
                    trailingIcon = {
                        TextButton(
                            onClick = {
                                val trimmed = balanceText.trim()
                                balanceText = when {
                                    trimmed.startsWith("-") -> trimmed.removePrefix("-")
                                    trimmed.isEmpty() || trimmed == "0" -> "-"
                                    else -> "-$trimmed"
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.testTag("account_balance_sign_toggle")
                        ) {
                            Text(
                                text = "+/−",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isNegativeInput) ext.negative else MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    supportingText = {
                        when {
                            balanceInvalid && (showValidationErrors || balanceText.trim() != "-") -> {
                                Text("Bitte gültigen Betrag eingeben (z. B. 1250,50 oder -200)")
                            }
                            existing == null -> {
                                Text("Neue Buchungen auf diesem Konto rechnen ab diesem Stand weiter.")
                            }
                            existing.balanceAnchorCents != null -> {
                                Text(
                                    "Echter Kontostand ${BalanceAnchorSource.labelGerman(existing.balanceAnchorSource)} " +
                                        "vom ${DateUtils.formatDateGerman(existing.balanceAnchorDateKey)}: " +
                                        "${CurrencyUtils.formatEuro(existing.balanceAnchorCents)}, spätere Buchungen kommen dazu."
                                )
                            }
                            bookingsDeltaCents != 0L && parsedBalanceCents != null -> {
                                val resultingInitial = parsedBalanceCents - bookingsDeltaCents
                                Text(
                                    "Enthält Buchungen (${CurrencyUtils.formatEuro(bookingsDeltaCents, showPlus = true)}) · " +
                                        "Startsaldo: ${CurrencyUtils.formatEuro(resultingInitial)}"
                                )
                            }
                            else -> {
                                Text("Künftige Buchungen auf diesem Konto rechnen ab diesem Stand weiter.")
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("account_balance_field")
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        AccountType.CHECKING,
                        AccountType.SAVINGS_DEPOT,
                        AccountType.WALLET,
                        AccountType.CASH
                    ).forEach { typeKey ->
                        FilterChip(
                            selected = accountType == typeKey,
                            onClick = { accountType = typeKey },
                            label = { Text(AccountType.labelGerman(typeKey)) }
                        )
                    }
                }
                IconAndColorPickerSection(iconKey, { iconKey = it }, colorHex, { colorHex = it })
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
                        onClick = {
                            if (linkedBookingsCount > 0) showMoveBookingsDialog = true
                            else onDelete(existing, null)
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = ext.negative)
                    ) { Text("Löschen") }
                } else Spacer(Modifier.width(1.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Button(
                        onClick = {
                            showValidationErrors = true
                            if (name.isNotBlank() && parsedBalanceCents != null) {
                                val balanceToSave = if (existing != null && balanceText == initialBalanceText) {
                                    null
                                } else {
                                    parsedBalanceCents
                                }
                                onSave(name, accountType, balanceToSave, iconKey, colorHex)
                            }
                        },
                        modifier = Modifier.testTag("account_save_btn")
                    ) { Text("Speichern") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeleteAccountWithBookingsDialog(
    account: AccountEntity,
    bookingsCount: Int,
    otherAccounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onConfirm: (targetAccountId: Long) -> Unit
) {
    val ext = LocalFinanceColors.current
    var targetId by remember { mutableStateOf(otherAccounts.firstOrNull()?.id) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Konto „${account.name}“ löschen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Das Konto hat noch $bookingsCount Buchung${if (bookingsCount == 1) "" else "en"}. " +
                        "Sie werden auf das gewählte Konto umgebucht, der Kontostand wird übernommen " +
                        "– dein Gesamtvermögen bleibt gleich.",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (otherAccounts.isEmpty()) {
                    Text("Lege zuerst ein weiteres Konto an.", color = ext.negative)
                } else {
                    Text("Umbuchen auf:", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        otherAccounts.forEach { acc ->
                            FilterChip(
                                selected = targetId == acc.id,
                                onClick = { targetId = acc.id },
                                label = { Text(acc.name) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { targetId?.let(onConfirm) },
                enabled = targetId != null,
                colors = ButtonDefaults.buttonColors(containerColor = ext.negative)
            ) { Text("Umbuchen & löschen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@Composable
fun SavingsGoalEditDialog(
    existing: SavingsGoalEntity?,
    onDismiss: () -> Unit,
    onDelete: ((SavingsGoalEntity) -> Unit)? = null,
    onSave: (name: String, targetCents: Long, currentCents: Long, iconKey: String, colorHex: String) -> Unit
) {
    val ext = LocalFinanceColors.current
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var targetText by remember { mutableStateOf(existing?.let { CurrencyUtils.centsToEditText(it.targetCents) }.orEmpty()) }
    var currentText by remember { mutableStateOf(existing?.let { CurrencyUtils.centsToEditText(it.currentCents) } ?: "0") }
    var iconKey by remember { mutableStateOf(existing?.iconKey ?: "savings") }
    var colorHex by remember { mutableStateOf(existing?.colorHex ?: "#34D3C5") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Neues Sparziel" else "Sparziel bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Zielname (z. B. Notgroschen, Urlaub)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetText,
                    onValueChange = { targetText = it },
                    label = { Text("Zielbetrag (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = currentText,
                    onValueChange = { currentText = it },
                    label = { Text("Aktuell angespart (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (existing != null && onDelete != null) {
                    TextButton(
                        onClick = { onDelete(existing) },
                        colors = ButtonDefaults.textButtonColors(contentColor = ext.negative)
                    ) { Text("Löschen") }
                }
                Button(onClick = {
                    val target = CurrencyUtils.parseEuroInputToCents(targetText) ?: 0L
                    val current = CurrencyUtils.parseEuroInputToCents(currentText) ?: 0L
                    if (name.isNotBlank() && target > 0L) onSave(name, target, current, iconKey, colorHex)
                }) { Text("Speichern") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InsuranceAdoptDialog(
    insurance: InsuranceCheckEntity,
    fixedExpenseItems: List<FixedItemEntity>,
    onDismiss: () -> Unit,
    onAdoptAsNew: (amountCents: Long, interval: String, provider: String) -> Unit,
    onLinkExisting: (fixedItemId: Long) -> Unit,
    onMarkNotNeeded: () -> Unit
) {
    var mode by remember { mutableStateOf("NEW") } // "NEW" or "LINK"
    var amountText by remember { mutableStateOf("") }
    var interval by remember { mutableStateOf(BillingInterval.ANNUAL) }
    var provider by remember { mutableStateOf("") }
    var selectedFixedId by remember { mutableStateOf(fixedExpenseItems.firstOrNull()?.id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(insurance.insuranceType) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mode == "NEW", onClick = { mode = "NEW" }, label = { Text("Neu anlegen") })
                    if (fixedExpenseItems.isNotEmpty()) {
                        FilterChip(selected = mode == "LINK", onClick = { mode = "LINK" }, label = { Text("Koppeln") })
                    }
                }
                if (mode == "NEW") {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("Beitrag (€)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = provider,
                        onValueChange = { provider = it },
                        label = { Text("Anbieter (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(BillingInterval.MONTHLY, BillingInterval.QUARTERLY, BillingInterval.ANNUAL).forEach { iv ->
                            FilterChip(
                                selected = interval == iv,
                                onClick = { interval = iv },
                                label = { Text(BillingInterval.labelGerman(iv)) }
                            )
                        }
                    }
                } else {
                    Text("Mit bestehendem Fixposten verknüpfen:", style = MaterialTheme.typography.labelMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        fixedExpenseItems.forEach { fix ->
                            FilterChip(
                                selected = selectedFixedId == fix.id,
                                onClick = { selectedFixedId = fix.id },
                                label = { Text(fix.title) }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onMarkNotNeeded) { Text("Nicht nötig") }
                Button(onClick = {
                    if (mode == "NEW") {
                        val cents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
                        if (cents > 0L) onAdoptAsNew(cents, interval, provider)
                    } else {
                        selectedFixedId?.let(onLinkExisting)
                    }
                }) { Text("Übernehmen") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

@Composable
fun QuickCategoryDialog(
    isIncome: Boolean,
    existing: CategoryEntity? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, iconKey: String, colorHex: String, isIncome: Boolean, budgetPeriod: String) -> Unit
) {
    val ext = LocalFinanceColors.current
    var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
    var incomeFlag by remember(existing, isIncome) { mutableStateOf(existing?.isIncome ?: isIncome) }
    var budgetPeriod by remember(existing) { mutableStateOf(existing?.budgetPeriod ?: BudgetPeriod.MONTHLY) }
    var iconKey by remember(existing, isIncome) {
        mutableStateOf(existing?.iconKey ?: if (isIncome) "payments" else "shopping_bag")
    }
    var colorHex by remember(existing) { mutableStateOf(existing?.colorHex ?: "#857AF5") }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("quick_category_dialog")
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
                    text = if (existing == null) "Neue Kategorie" else "Kategorie bearbeiten",
                    style = MaterialTheme.typography.titleLarge
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !incomeFlag,
                            onClick = { incomeFlag = false },
                            label = { Text("Ausgabe") }
                        )
                        FilterChip(
                            selected = incomeFlag,
                            onClick = { incomeFlag = true },
                            label = { Text("Einnahme") }
                        )
                    }
                    Text(
                        text = "Haupttyp – gegenteilige Buchungen (z. B. Versandkosten bei Verkäufen) sind ebenfalls möglich und werden automatisch netto verrechnet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Budget-Zuordnung",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = budgetPeriod == BudgetPeriod.MONTHLY,
                            onClick = { budgetPeriod = BudgetPeriod.MONTHLY },
                            label = { Text(if (incomeFlag) "Monatseinnahme" else "Monatsbudget") },
                            modifier = Modifier.testTag("category_period_monthly")
                        )
                        FilterChip(
                            selected = budgetPeriod == BudgetPeriod.ANNUAL,
                            onClick = { budgetPeriod = BudgetPeriod.ANNUAL },
                            label = { Text("Jahresbudget") },
                            modifier = Modifier.testTag("category_period_annual")
                        )
                    }
                    Text(
                        text = when {
                            incomeFlag && budgetPeriod == BudgetPeriod.ANNUAL ->
                                "Fließt direkt ins Freie Geld dieses Jahr (z. B. Zinsen, Bonus) statt ins Monatsbudget."
                            incomeFlag ->
                                "Erhöht direkt dein verfügbares Monatsbudget im jeweiligen Monat."
                            budgetPeriod == BudgetPeriod.ANNUAL ->
                                "Wird nicht vom Monatsbudget abgezogen, sondern im Jahresbudget und freien Jahresgeld gezählt."
                            else ->
                                "Zählt direkt im laufenden Monatsbudget und in der Monatsübersicht."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (budgetPeriod == BudgetPeriod.ANNUAL) ext.accentText else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Kategoriename") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("category_name_input")
                )
                IconAndColorPickerSection(iconKey, { iconKey = it }, colorHex, { colorHex = it })
                Spacer(Modifier.height(28.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (name.isNotBlank()) {
                            onSave(name.trim(), iconKey, colorHex, incomeFlag, budgetPeriod)
                        }
                    },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.testTag("category_save_btn")
                ) {
                    Text(if (existing == null) "Erstellen" else "Speichern")
                }
            }
        }
    }
}

/**
 * "Kontostände übernehmen": shows per account the real balance from the bank or the last statement plus the bookings
 * that came after it, or a field to type the balance for accounts without such a source (Trade Republic, cash).
 */
@Composable
fun BalanceTakeoverDialog(
    state: BalanceTakeoverState,
    onDismiss: () -> Unit,
    onApply: (fromSourceIds: Set<Long>, typedCents: Map<Long, Long>) -> Unit
) {
    val ext = LocalFinanceColors.current
    var selectedSourceIds by remember(state.rows) {
        mutableStateOf(state.rows.filter { it.proposedCents != null && it.proposedCents != it.appBalanceCents }.map { it.account.id }.toSet())
    }
    var typedTexts by remember(state.rows) { mutableStateOf(mapOf<Long, String>()) }
    val typedCents = typedTexts.mapNotNull { (id, text) ->
        if (text.isBlank()) null else CurrencyUtils.parseEuroInputToCents(text)?.let { id to it }
    }.toMap()
    val hasInvalidInput = typedTexts.any { (_, text) -> text.isNotBlank() && CurrencyUtils.parseEuroInputToCents(text) == null }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("balance_takeover_dialog")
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
                Text("Kontostände übernehmen", style = MaterialTheme.typography.titleLarge)
                if (state.isLoading) {
                    Text(
                        "Kontostände werden bei der Bank abgefragt …",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "Der echte Kontostand wird übernommen. Buchungen, die danach dazugekommen sind, rechnet die App automatisch ein.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.notice.isNotBlank()) {
                        Text(state.notice, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                    }
                    state.rows.forEach { row ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(row.account.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "In der App: ${CurrencyUtils.formatEuro(row.appBalanceCents)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (row.proposedCents != null) {
                                Checkbox(
                                    checked = row.account.id in selectedSourceIds,
                                    onCheckedChange = { checked ->
                                        selectedSourceIds = if (checked) selectedSourceIds + row.account.id else selectedSourceIds - row.account.id
                                    },
                                    modifier = Modifier.testTag("balance_takeover_check_${row.account.id}")
                                )
                            }
                        }
                        val proposed = row.proposedCents
                        if (proposed != null && row.sourceCents != null) {
                            Text(
                                "${BalanceAnchorSource.labelGerman(row.source)} am ${DateUtils.formatDateGerman(row.sourceDateKey)}: " +
                                    CurrencyUtils.formatEuro(row.sourceCents),
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (row.newBookingsCount > 0) {
                                Text(
                                    "+ ${row.newBookingsCount} neue Buchung${if (row.newBookingsCount == 1) "" else "en"} seitdem " +
                                        "(${CurrencyUtils.formatEuro(row.newBookingsSumCents, showPlus = true)})",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Text(
                                "Neuer Kontostand: ${CurrencyUtils.formatEuro(proposed)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (proposed < 0L) ext.negative else MaterialTheme.colorScheme.onSurface
                            )
                        } else {
                            val text = typedTexts[row.account.id].orEmpty()
                            val invalid = text.isNotBlank() && CurrencyUtils.parseEuroInputToCents(text) == null
                            OutlinedTextField(
                                value = text,
                                onValueChange = { typedTexts = typedTexts + (row.account.id to it) },
                                label = { Text("Echter Kontostand jetzt (€)") },
                                placeholder = { Text(CurrencyUtils.centsToSignedEditText(row.appBalanceCents)) },
                                isError = invalid,
                                supportingText = {
                                    Text(
                                        if (invalid) "Bitte gültigen Betrag eingeben (z. B. 1250,50 oder -200)"
                                        else "Keine automatische Quelle – leer lassen, um nichts zu ändern."
                                    )
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("balance_takeover_input_${row.account.id}")
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onApply(selectedSourceIds, typedCents) },
                    enabled = !state.isLoading && !hasInvalidInput && (selectedSourceIds.isNotEmpty() || typedCents.isNotEmpty()),
                    modifier = Modifier.testTag("balance_takeover_apply_btn")
                ) { Text("Übernehmen") }
            }
        }
    }
}
