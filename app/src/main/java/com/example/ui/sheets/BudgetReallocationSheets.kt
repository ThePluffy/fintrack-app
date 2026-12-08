// Dialogs that move budget money around: BudgetReallocationDialog (lower one budget to raise another),
// AllocateFreeYearMoneyDialog (put part of the free annual money onto a budget) and MonthEndSavingsDialog
// (record what was saved at month end, optionally into a savings goal). All are opened from FinanzKompassApp.

package com.example.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.SavingsGoalEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors
import kotlin.math.roundToLong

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
                ChoiceDropdown(
                    label = "Ziel-Budget",
                    placeholder = "Budget wählen",
                    options = budgets.map { b -> DropdownOption(b.id, b.name) },
                    selected = selectedBudget?.id,
                    onSelect = { id -> selectedBudget = budgets.firstOrNull { it.id == id } }
                )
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
                    ChoiceDropdown(
                        label = "Auf Sparziel anrechnen (optional)",
                        options = listOf(DropdownOption<Long?>(null, "Kein Ziel")) +
                            savingsGoals.map { goal -> DropdownOption<Long?>(goal.id, goal.name) },
                        selected = selectedGoalId,
                        onSelect = { selectedGoalId = it }
                    )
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
