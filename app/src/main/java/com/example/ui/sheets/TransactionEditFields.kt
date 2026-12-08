// Sections of TransactionEditDialog (TransactionEditSheet.kt) shown above "Weitere Optionen": date, category,
// accounts, expense distribution, income scope, original purpose text, plus the hide/delete rows at the end.
// They only display values; all state and its changes stay in TransactionEditDialog.

package com.example.ui.sheets

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.AiAuxiliaryState
import androidx.compose.foundation.layout.ColumnScope

/** Booking date row; tapping it opens the date picker. */
@Composable
internal fun TransactionDateField(
    selectedYearMonth: String,
    selectedDayOfMonth: Int,
    onClick: () -> Unit
) {
    val ext = LocalFinanceColors.current
    val formattedDate = DateUtils.formatDateGerman(
        DateUtils.makeDateKey(selectedYearMonth, selectedDayOfMonth)
    )
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .testTag("tx_date_picker_btn")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.CalendarToday,
                contentDescription = "Datum wählen",
                tint = ext.accentText,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Buchungsdatum",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = formattedDate,
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Text(
                text = "Ändern",
                style = MaterialTheme.typography.labelMedium,
                color = ext.accentText,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

/** Category part of the dialog: AI lookup, category selector, hints and the "remember for this merchant" checkbox. */
@Composable
internal fun TransactionCategorySection(
    txType: String,
    merchant: String,
    rawPurpose: String,
    selectedCatObj: CategoryEntity?,
    existing: TransactionEntity?,
    rememberRule: Boolean,
    aiState: AiAuxiliaryState,
    aiEnabled: Boolean,
    webSearchEnabled: Boolean,
    onAutoCategorizeClick: () -> Unit,
    onCreateCategoryClick: () -> Unit,
    onOpenCategoryPicker: () -> Unit,
    onToggleRememberRule: () -> Unit,
    onRememberRuleChange: (Boolean) -> Unit
) {
    val ext = LocalFinanceColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (aiEnabled) OutlinedButton(
            onClick = onAutoCategorizeClick,
            enabled = (merchant.isNotBlank() || rawPurpose.isNotBlank()) && !aiState.isCategorizingMerchant,
            modifier = Modifier.testTag("tx_ai_categorize_btn")
        ) {
            if (aiState.isCategorizingMerchant) {
                CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (webSearchEnabled) "Suche online…" else "KI prüft…")
            } else {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (webSearchEnabled) "Online erkennen (Google)" else "Mit KI erkennen")
            }
        }
        TextButton(
            onClick = onCreateCategoryClick,
            modifier = Modifier.testTag("tx_create_category_btn")
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text("Neue Kategorie")
        }
    }

    aiState.merchantAiSuggestion?.let { sug ->
        val isManual = sug.needsManualInput && sug.matchedCategoryId == null
        val tint = if (isManual) ext.warning else ext.positive
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = tint.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, tint.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (isManual) {
                    "Nicht eindeutig erkannt – bitte Kategorie auswählen (${sug.reason})."
                } else {
                    "Erkannt: ${sug.suggestedCategoryName}${if (sug.reason.isNotBlank()) " · ${sug.reason}" else ""}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = tint,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
    }
    aiState.merchantAiError?.let { err ->
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = ext.negative.copy(alpha = 0.12f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                err,
                style = MaterialTheme.typography.bodySmall,
                color = ext.negative,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
    }

    // Prominent Category Selector Row (opens full CategoryPickerDialog with ALL categories!)
    Text("Kategorie", style = MaterialTheme.typography.labelLarge)
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(
            1.dp,
            if (selectedCatObj == null) ext.warning.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenCategoryPicker() }
            .testTag("tx_category_selector_btn")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selectedCatObj != null) {
                CategoryIconBadge(
                    iconKey = selectedCatObj.iconKey,
                    colorHex = selectedCatObj.colorHex,
                    size = 30.dp,
                    iconSize = 16.dp
                )
                Spacer(Modifier.width(10.dp))
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = selectedCatObj.name,
                        style = MaterialTheme.typography.titleSmall
                    )
                    if (selectedCatObj.budgetPeriod == BudgetPeriod.ANNUAL) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Text(
                                text = "Jahresbudget",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
            } else {
                Text(
                    text = "Kategorie auswählen (alle anzeigen)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ext.warning,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
            }
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Alle Kategorien öffnen",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (txType == TransactionType.REFUND) {
        Text(
            text = "Rückzahlung wird mit der gewählten Kategorie verrechnet (optional mit Original-Ausgabe & Kaufmonat verknüpfbar).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else if (selectedCatObj != null &&
        ((txType == TransactionType.EXPENSE && selectedCatObj.isIncome) ||
            (txType == TransactionType.INCOME && !selectedCatObj.isIncome))
    ) {
        Text(
            text = "Gegenteilige Buchung in „${selectedCatObj.name}“ – wird automatisch netto mit den Buchungen dieser Kategorie verrechnet.",
            style = MaterialTheme.typography.bodySmall,
            color = ext.accentText
        )
    }

    if (existing?.isCategoryManual == true && existing.categoryId != null && !rememberRule) {
        Text(
            text = "Manuell zugewiesen – bleibt erhalten, auch wenn die gelernte Händler-Kategorie geändert wird.",
            style = MaterialTheme.typography.bodySmall,
            color = ext.accentText
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.clickable { onToggleRememberRule() }
    ) {
        Checkbox(checked = rememberRule, onCheckedChange = onRememberRuleChange)
        Column {
            Text("Kategorie für diesen Anbieter merken", style = MaterialTheme.typography.bodySmall)
            Text(
                text = if (rememberRule) {
                    "Aktualisiert auch andere nicht-manuelle Buchungen dieses Anbieters"
                } else {
                    "Nur für diese Buchung speichern (geschützt vor Händler-Regeln)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** Account selection: source and target account for a transfer, otherwise the booking account (+ cash deposit option). */
@Composable
internal fun TransactionAccountSection(
    txType: String,
    existing: TransactionEntity?,
    accounts: List<AccountEntity>,
    existingCashAccount: AccountEntity?,
    cashOptionLabel: String,
    accountId: Long,
    transferAccountId: Long?,
    isManualCashDeposit: Boolean,
    isCashOption: (Long?) -> Boolean,
    onSourceAccountSelect: (Long) -> Unit,
    onTargetAccountSelect: (Long) -> Unit,
    onAccountSelect: (Long) -> Unit,
    onToggleManualCashDeposit: () -> Unit,
    onManualCashDepositChange: (Boolean) -> Unit
) {
    if (txType == TransactionType.TRANSFER) {
        val allSourceOptions = buildList {
            accounts.forEach { add(it.id to it.name) }
            if (existingCashAccount == null) {
                add(CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID to cashOptionLabel)
            }
        }
        ChoiceDropdown(
            label = "Von Konto",
            placeholder = "Konto wählen",
            options = allSourceOptions.map { (optId, optName) ->
                DropdownOption(optId, optName, "tx_source_account_$optId")
            },
            selected = accountId,
            onSelect = onSourceAccountSelect,
            fieldTestTag = "tx_source_account_dropdown"
        )

        val targetOptions = allSourceOptions.filter { it.first != accountId }
        ChoiceDropdown(
            label = "Auf Zielkonto",
            placeholder = "Zielkonto wählen",
            options = targetOptions.map { (optId, optName) ->
                DropdownOption(optId, optName, "tx_target_account_$optId")
            },
            selected = transferAccountId,
            onSelect = onTargetAccountSelect,
            fieldTestTag = "tx_target_account_dropdown"
        )
        if (existing?.isTransferCounterpart == true && transferAccountId == null) {
            Text(
                text = "Eingangsseite einer Umbuchung auf diesem Konto (wähle nur dann ein Zielkonto, wenn du die Richtung ändern möchtest).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                text = "Zieht den Betrag vom Quellkonto ab und schreibt ihn dem Zielkonto gut (neutral für Einkommen & Ausgaben).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else {
        ChoiceDropdown(
            label = "Konto",
            placeholder = "Konto wählen",
            options = accounts.map { acc -> DropdownOption(acc.id, acc.name, "tx_account_${acc.id}") },
            selected = accountId,
            onSelect = onAccountSelect,
            fieldTestTag = "tx_account_dropdown"
        )

        if (txType == TransactionType.INCOME &&
            existing?.externalHash.isNullOrBlank() &&
            !isCashOption(accountId)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleManualCashDeposit() }
            ) {
                Checkbox(
                    checked = isManualCashDeposit,
                    onCheckedChange = onManualCashDepositChange,
                    modifier = Modifier.testTag("tx_manual_cash_deposit_checkbox")
                )
                Column {
                    Text(
                        text = "Aus Bargeld eingezahlt (mit Bargeld-Konto verrechnen)",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Zieht vorhandenes Bargeld automatisch ab – auch ohne „Bargeld“ im Titel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/** Expense distribution: this month, spread over the year (with or without Fixposten) or a variable period. */
@Composable
internal fun ExpenseAllocationSection(
    allocationMode: String,
    customSpreadMonths: String,
    showValidationErrors: Boolean,
    annualFixOption: AnnualFixOption,
    fixedExpenseItems: List<FixedItemEntity>,
    selectedFixedId: Long?,
    activeSelectedFixed: FixedItemEntity?,
    newFixedTitle: String,
    applyFixedRuleToAll: Boolean,
    onAllocationModeChange: (String) -> Unit,
    onCustomSpreadMonthsChange: (String) -> Unit,
    onAnnualFixOptionSelect: (AnnualFixOption) -> Unit,
    onSelectedFixedIdChange: (Long?) -> Unit,
    onNewFixedTitleChange: (String) -> Unit,
    onToggleApplyFixedRule: () -> Unit,
    onApplyFixedRuleChange: (Boolean) -> Unit
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    ChoiceDropdown(
        label = "Kostenverteilung (jederzeit änderbar)",
        options = listOf(
            DropdownOption(ExpenseAllocationMode.SINGLE_MONTH, "Diesen Monat"),
            DropdownOption(ExpenseAllocationMode.ANNUAL_SPREAD, "Aufs Jahr"),
            DropdownOption(ExpenseAllocationMode.CUSTOM_RANGE, "Variabler Zeitraum")
        ),
        selected = allocationMode,
        onSelect = onAllocationModeChange,
        fieldTestTag = "tx_allocation_dropdown"
    )

    if (allocationMode == ExpenseAllocationMode.CUSTOM_RANGE) {
        OutlinedTextField(
            value = customSpreadMonths,
            onValueChange = { onCustomSpreadMonthsChange(it.filter { ch -> ch.isDigit() }.take(3)) },
            label = { Text("Auf wie viele Monate verteilen? (z. B. 3 oder 6)") },
            isError = showValidationErrors && !isValidSpreadMonths(customSpreadMonths),
            supportingText = if (showValidationErrors && !isValidSpreadMonths(customSpreadMonths)) {
                { Text("Bitte 2 bis 60 Monate angeben") }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
    }

    if (allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD) {
        ChoiceDropdown(
            label = "Jahresumlage",
            options = buildList {
                add(DropdownOption(AnnualFixOption.WITHOUT_FIXED, "Nur aufs Jahr umlegen (ohne Fixposten, z. B. Urlaub)"))
                if (fixedExpenseItems.isNotEmpty()) {
                    add(DropdownOption(AnnualFixOption.EXISTING_FIXED, "Bestehenden Fixposten auswählen"))
                }
                add(DropdownOption(AnnualFixOption.NEW_FIXED, "Neuen Jahres-Fixposten erstellen"))
            },
            selected = annualFixOption,
            onSelect = onAnnualFixOptionSelect,
            fieldTestTag = "tx_annual_option_dropdown"
        )

        if (annualFixOption == AnnualFixOption.EXISTING_FIXED && fixedExpenseItems.isNotEmpty()) {
            FixedItemDropdown(
                items = fixedExpenseItems,
                selected = fixedExpenseItems.firstOrNull { it.id == selectedFixedId },
                allowNone = false,
                onSelect = { fix -> onSelectedFixedIdChange(fix?.id) },
                fieldTestTag = "tx_annual_fixed_dropdown"
            )
        }

        if (annualFixOption == AnnualFixOption.NEW_FIXED) {
            OutlinedTextField(
                value = newFixedTitle,
                onValueChange = onNewFixedTitleChange,
                label = { Text("Name des neuen Jahres-Fixpostens") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if ((annualFixOption == AnnualFixOption.EXISTING_FIXED && activeSelectedFixed != null) ||
            annualFixOption == AnnualFixOption.NEW_FIXED
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable { onToggleApplyFixedRule() }
            ) {
                Checkbox(
                    checked = applyFixedRuleToAll,
                    onCheckedChange = onApplyFixedRuleChange,
                    modifier = Modifier.testTag("tx_apply_fixed_rule_annual_checkbox")
                )
                Text(
                    "Für alle regelmäßigen Buchungen dieses Anbieters übernehmen",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

/** Where a variable income counts: monthly budget, annual budget or a savings goal. */
@Composable
internal fun IncomeScopeSection(
    incomeScope: String,
    savingsGoals: List<SavingsGoalEntity>,
    selectedSavingsGoalId: Long?,
    onIncomeScopeSelect: (String) -> Unit,
    onSavingsGoalSelect: (Long) -> Unit
) {
    val ext = LocalFinanceColors.current
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    ChoiceDropdown(
        label = "Einkommen zuordnen auf",
        options = buildList {
            add(DropdownOption(IncomeAllocationScope.MONTHLY, "Monatsbudget", "tx_income_scope_monthly"))
            add(DropdownOption(IncomeAllocationScope.ANNUAL, "Jahresbudget (Freies Geld)", "tx_income_scope_annual"))
            if (savingsGoals.isNotEmpty()) {
                add(DropdownOption(IncomeAllocationScope.SAVINGS_GOAL, "Sparziel", "tx_income_scope_savings_goal"))
            }
        },
        selected = incomeScope,
        onSelect = onIncomeScopeSelect,
        fieldTestTag = "tx_income_scope_dropdown"
    )
    if (incomeScope == IncomeAllocationScope.SAVINGS_GOAL && savingsGoals.isNotEmpty()) {
        ChoiceDropdown(
            label = "Ziel-Sparziel",
            placeholder = "Sparziel wählen",
            options = savingsGoals.map { goal ->
                DropdownOption(
                    goal.id,
                    "${goal.name} (${CurrencyUtils.formatEuroCompact(goal.currentCents)} / ${CurrencyUtils.formatEuroCompact(goal.targetCents)})",
                    "tx_savings_goal_chip_${goal.id}"
                )
            },
            selected = selectedSavingsGoalId,
            onSelect = onSavingsGoalSelect,
            fieldTestTag = "tx_savings_goal_dropdown"
        )
        Text(
            text = "Erhöht direkt dein gewähltes Sparziel und den Kontostand, fließt aber nicht ins freie Ausgabebudget.",
            style = MaterialTheme.typography.bodySmall,
            color = ext.accentText
        )
    }
}

/** Collapsible original bank purpose text. */
@Composable
internal fun ColumnScope.RawPurposeSection(
    rawPurpose: String,
    showRawPurpose: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggle() }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Original-Überweisungstext anzeigen",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Icon(
            if (showRawPurpose) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
        )
    }
    AnimatedVisibility(visible = showRawPurpose) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        ) {
            Text(
                text = rawPurpose,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(10.dp)
            )
        }
    }
}

/** "Buchung verstecken" and "Buchung löschen" rows at the end of the dialog; a null callback hides its row. */
@Composable
internal fun HideAndDeleteActions(
    onHideClick: (() -> Unit)?,
    onDeleteClick: (() -> Unit)?
) {
    val ext = LocalFinanceColors.current
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    if (onHideClick != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onHideClick() }
                .padding(vertical = 10.dp)
                .testTag("tx_hide_btn"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.VisibilityOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Buchung verstecken (zählt nicht zum Saldo)",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (onDeleteClick != null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onDeleteClick() }
                .padding(vertical = 10.dp)
                .testTag("tx_delete_btn"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = ext.negative,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Buchung löschen",
                style = MaterialTheme.typography.labelLarge,
                color = ext.negative
            )
        }
    }
}
