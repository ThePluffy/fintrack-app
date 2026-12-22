// Sections under "Weitere Optionen" in TransactionEditDialog (TransactionEditSheet.kt): linked refunds,
// annual spread with Fixposten, Fixposten link, income back payment, income costs and splitting off part of a booking.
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.theme.LocalFinanceColors
import androidx.compose.foundation.layout.ColumnScope

/** Refunds linked to this expense and a button to record a new one. */
@Composable
internal fun LinkedRefundsSection(
    existing: TransactionEntity,
    allTransactions: List<TransactionEntity>,
    onCreateRefundClick: () -> Unit
) {
    val ext = LocalFinanceColors.current
    val linkedRefunds = allTransactions
        .filter { it.type == TransactionType.REFUND && it.linkedRefundTxId == existing.id && !it.isHidden }
        .sortedBy { it.dateKey }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Rückzahlungen", style = MaterialTheme.typography.labelLarge)
    if (linkedRefunds.isEmpty()) {
        Text(
            text = "Noch keine Rückzahlung mit dieser Ausgabe verknüpft.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        linkedRefunds.forEach { refund ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${refund.merchantName} · ${DateUtils.formatDateGerman(refund.dateKey)}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "+${CurrencyUtils.formatEuro(refund.amountCents)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = ext.positive
                )
            }
        }
        val refundedSum = linkedRefunds.sumOf { it.amountCents }
        Text(
            text = "${CurrencyUtils.formatEuro(minOf(refundedSum, existing.amountCents))} von ${CurrencyUtils.formatEuro(existing.amountCents)} erstattet" +
                if (refundedSum > existing.amountCents) {
                    " · ${CurrencyUtils.formatEuro(refundedSum - existing.amountCents)} darüber zählen als Einnahme"
                } else "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    OutlinedButton(
        onClick = onCreateRefundClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tx_create_refund_btn")
    ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Rückzahlung erfassen")
    }
}

/** An expense spread over 12 months: only spread, linked to an existing Fixposten or to a new annual one. */
@Composable
internal fun AnnualFixedSection(
    annualFixOption: AnnualFixOption,
    fixedExpenseItems: List<FixedItemEntity>,
    selectedFixedId: Long?,
    activeSelectedFixed: FixedItemEntity?,
    newFixedTitle: String,
    applyFixedRuleToAll: Boolean,
    onAnnualFixOptionSelect: (AnnualFixOption) -> Unit,
    onSelectedFixedIdChange: (Long?) -> Unit,
    onNewFixedTitleChange: (String) -> Unit,
    onToggleApplyFixedRule: () -> Unit,
    onApplyFixedRuleChange: (Boolean) -> Unit
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    ChoiceDropdown(
        label = "Jahresumlage mit Fixposten (optional)",
        options = buildList {
            add(DropdownOption(AnnualFixOption.WITHOUT_FIXED, "Nur aufs Jahr umlegen"))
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
                "Für alle Buchungen dieses Anbieters übernehmen",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

/** Link with a Fixposten (fixed expense or fixed income) and how the booking differs from its plan. */
@Composable
internal fun FixedLinkSection(
    txType: String,
    compatibleFixedItems: List<FixedItemEntity>,
    activeSelectedFixed: FixedItemEntity?,
    applyFixedRuleToAll: Boolean,
    parsedAmountCents: Long,
    selectedYearMonth: String,
    selectedDayOfMonth: Int,
    onFixedSelect: (FixedItemEntity?) -> Unit,
    onToggleApplyFixedRule: () -> Unit,
    onApplyFixedRuleChange: (Boolean) -> Unit
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text(
        text = if (txType == TransactionType.INCOME) {
            "Mit fester Einnahme verknüpfen (optional)"
        } else {
            "Mit Fixkosten verknüpfen (optional)"
        },
        style = MaterialTheme.typography.labelLarge
    )
    FixedItemDropdown(
        items = compatibleFixedItems,
        selected = activeSelectedFixed,
        allowNone = true,
        onSelect = onFixedSelect,
        fieldTestTag = "tx_fixed_link_dropdown"
    )

    if (activeSelectedFixed != null) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleApplyFixedRule() }
        ) {
            Checkbox(
                checked = applyFixedRuleToAll,
                onCheckedChange = onApplyFixedRuleChange,
                modifier = Modifier.testTag("tx_apply_fixed_rule_checkbox")
            )
            Text(
                text = "Für alle Buchungen dieses Anbieters übernehmen",
                style = MaterialTheme.typography.bodySmall
            )
        }

        val amountDiffers = parsedAmountCents > 0L && parsedAmountCents != activeSelectedFixed.amountCents
        val dayDiffers = selectedDayOfMonth != activeSelectedFixed.dayOfMonth
        if (amountDiffers || dayDiffers) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (amountDiffers) {
                        Text(
                            text = "${DateUtils.formatMonthYearGerman(selectedYearMonth)}: ${CurrencyUtils.formatEuro(parsedAmountCents)} zählt statt Planwert ${CurrencyUtils.formatEuro(activeSelectedFixed.amountCents)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    if (dayDiffers) {
                        Text(
                            text = "Plantag von „${activeSelectedFixed.title}“: ${activeSelectedFixed.dayOfMonth}. → ${selectedDayOfMonth}.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }
    }
}

/** Income back payment ("Nachzahlung"): number of months and the first month it counts in. */
@Composable
internal fun IncomeBackPaySection(
    incomeBackPay: Boolean,
    customSpreadMonths: String,
    spreadStartOverride: String?,
    selectedYearMonth: String,
    parsedAmountCents: Long,
    activeSelectedFixed: FixedItemEntity?,
    onToggleBackPay: () -> Unit,
    onBackPayChange: (Boolean) -> Unit,
    onCustomSpreadMonthsChange: (String) -> Unit,
    onBackPayStartChange: (String) -> Unit
) {
    val ext = LocalFinanceColors.current
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggleBackPay() }
            .testTag("tx_income_backpay_toggle")
    ) {
        Checkbox(checked = incomeBackPay, onCheckedChange = onBackPayChange)
        Column {
            Text("Nachzahlung – auf mehrere Monate verteilen", style = MaterialTheme.typography.bodyMedium)
            Text(
                "Zählt anteilig je Monat, auch rückwirkend",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (incomeBackPay) {
        val backPayCount = if (isValidBackPayMonths(customSpreadMonths)) {
            customSpreadMonths.toInt().coerceAtMost(60)
        } else {
            0
        }
        val backPayStart = spreadStartOverride ?: selectedYearMonth
        OutlinedTextField(
            value = customSpreadMonths,
            onValueChange = { onCustomSpreadMonthsChange(it.filter { ch -> ch.isDigit() }.take(2)) },
            label = { Text("Für wie viele Monate?") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            isError = backPayCount <= 0,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("tx_income_backpay_months")
        )
        Text("Erster Monat", style = MaterialTheme.typography.labelLarge)
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = {
                    onBackPayStartChange(DateUtils.addMonths(backPayStart, -1))
                },
                modifier = Modifier.testTag("tx_income_backpay_start_prev")
            ) { Text("−") }
            Text(
                text = DateUtils.formatMonthYearGerman(backPayStart),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .testTag("tx_income_backpay_start_label")
            )
            OutlinedButton(
                onClick = {
                    onBackPayStartChange(DateUtils.addMonths(backPayStart, 1))
                },
                modifier = Modifier.testTag("tx_income_backpay_start_next")
            ) { Text("+") }
        }
        if (backPayCount > 0 && parsedAmountCents > 0L) {
            val lastYm = DateUtils.addMonths(backPayStart, backPayCount - 1)
            val perMonth = parsedAmountCents / backPayCount
            Text(
                text = "Je ${CurrencyUtils.formatEuro(perMonth)} in " +
                    if (backPayCount == 1) DateUtils.formatMonthYearGerman(backPayStart)
                    else "${DateUtils.formatMonthYearGerman(backPayStart)} – ${DateUtils.formatMonthYearGerman(lastYm)}",
                style = MaterialTheme.typography.bodySmall,
                color = ext.accentText
            )
        }
        if (activeSelectedFixed != null) {
            Text(
                text = "Ersetzt den Planwert von „${activeSelectedFixed.title}“ (${CurrencyUtils.formatEuro(activeSelectedFixed.amountCents)})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            "Der Kontostand ändert sich am Buchungsdatum.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Expenses linked as costs of this income (e.g. shipping): list, net result and a button to link one more. */
@Composable
internal fun IncomeCostsSection(
    amountText: String,
    linkedCostIds: List<Long>,
    txById: Map<Long, TransactionEntity>,
    incomeScope: String,
    selectedSavingsGoalId: Long?,
    onRemoveCost: (Long) -> Unit,
    onAddCostClick: () -> Unit
) {
    val ext = LocalFinanceColors.current
    // Costs paid out of this income (shipping for a sale): it counts net, they not as own spending
    val incomeCents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
    val costTxs = linkedCostIds.mapNotNull { txById[it] }
    val costSum = costTxs.sumOf { it.amountCents }
    val goesToGoal = incomeScope == IncomeAllocationScope.SAVINGS_GOAL && selectedSavingsGoalId != null
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Text("Kosten abziehen (z. B. Versand)", style = MaterialTheme.typography.labelLarge)
    costTxs.forEach { cost ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${cost.merchantName} · ${DateUtils.formatDateGerman(cost.dateKey)}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "−${CurrencyUtils.formatEuro(cost.amountCents)}",
                style = MaterialTheme.typography.labelLarge
            )
            IconButton(
                onClick = { onRemoveCost(cost.id) },
                modifier = Modifier.testTag("tx_income_cost_remove_${cost.id}")
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Verknüpfung lösen", modifier = Modifier.size(18.dp))
            }
        }
    }
    if (costTxs.isEmpty()) {
        Text(
            text = if (goesToGoal) {
                "Verknüpfte Ausgaben mindern den Betrag fürs Sparziel"
            } else {
                "Verknüpfte Ausgaben mindern die Einnahme"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        val net = (incomeCents - costSum).coerceAtLeast(0L)
        Text(
            text = "${CurrencyUtils.formatEuro(incomeCents)} − ${CurrencyUtils.formatEuro(costSum)} Kosten = " +
                "${CurrencyUtils.formatEuro(net)} " + if (goesToGoal) "gehen ins Sparziel" else "zählen als Einnahme",
            style = MaterialTheme.typography.bodySmall,
            color = ext.accentText,
            modifier = Modifier.testTag("tx_income_cost_net")
        )
        if (costSum > incomeCents) {
            Text(
                text = "Kosten höher als Einnahme · Differenz zählt als Ausgabe",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
    OutlinedButton(
        onClick = onAddCostClick,
        enabled = incomeCents > costSum,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tx_income_cost_add_btn")
    ) {
        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(6.dp))
        Text("Ausgabe verknüpfen")
    }
}

/** Split off part of the booking ("Teil einer Buchung ändern / aufteilen"): toggle row and the collapsible form. */
@Composable
internal fun ColumnScope.SplitBookingSection(
    showSplitSection: Boolean,
    txType: String,
    accounts: List<AccountEntity>,
    accountId: Long?,
    existingCashAccount: AccountEntity?,
    cashOptionLabel: String,
    categories: List<CategoryEntity>,
    splitAmountText: String,
    splitAmountInvalid: Boolean,
    showValidationErrors: Boolean,
    parsedAmountCents: Long,
    parsedSplitCents: Long,
    splitType: String,
    splitTransferTargetId: Long?,
    splitCategoryId: Long?,
    splitMerchant: String,
    /** Only cash there: a transferred part has no possible other account and can't be saved. */
    secondAccountMissing: Boolean,
    isCashOption: (Long?) -> Boolean,
    onToggleSplitSection: () -> Unit,
    onCashWithdrawalPreset: () -> Unit,
    onSplitAmountTextChange: (String) -> Unit,
    onSplitTypeSelect: (String) -> Unit,
    onSplitTransferTargetChange: (Long) -> Unit,
    onOpenSplitCategoryPicker: () -> Unit,
    onSplitMerchantChange: (String) -> Unit
) {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggleSplitSection() }
            .padding(vertical = 4.dp)
            .testTag("tx_split_toggle_btn"),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Teil einer Buchung ändern / aufteilen",
                style = MaterialTheme.typography.labelLarge
            )
            Text(
                text = "z. B. Bargeld abgehoben oder zweite Kategorie",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Icon(
            if (showSplitSection) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            modifier = Modifier.size(20.dp)
        )
    }
    AnimatedVisibility(visible = showSplitSection) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (txType == TransactionType.EXPENSE && !isCashOption(accountId)) {
                    FilterChip(
                        selected = splitType == TransactionType.TRANSFER && isCashOption(splitTransferTargetId),
                        onClick = onCashWithdrawalPreset,
                        label = { Text("Davon Bargeld abgehoben (→ Bargeld)") },
                        modifier = Modifier.testTag("tx_split_preset_cash_withdrawal")
                    )
                }

                OutlinedTextField(
                    value = splitAmountText,
                    onValueChange = onSplitAmountTextChange,
                    label = { Text("Teilbetrag (€)") },
                    isError = showValidationErrors && splitAmountInvalid,
                    supportingText = when {
                        splitAmountInvalid && parsedAmountCents > 0L -> {
                            { Text("Teilbetrag muss größer 0 € und kleiner als ${CurrencyUtils.formatEuro(parsedAmountCents)} sein") }
                        }
                        parsedAmountCents > 0L && parsedSplitCents in 1L until parsedAmountCents -> {
                            {
                                Text(
                                    "Hauptbuchung neu: ${CurrencyUtils.formatEuro(parsedAmountCents - parsedSplitCents)} · " +
                                        "Abgetrennt: ${CurrencyUtils.formatEuro(parsedSplitCents)}"
                                )
                            }
                        }
                        else -> {
                            { Text("Leer lassen, wenn nichts abgetrennt werden soll") }
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tx_split_amount_input")
                )

                ChoiceDropdown(
                    label = "Typ des Teilbetrags",
                    options = listOf(
                        TransactionType.TRANSFER to "Umbuchung",
                        TransactionType.EXPENSE to "Ausgabe",
                        TransactionType.INCOME to "Einnahme",
                        TransactionType.REFUND to "Rückzahlung"
                    ).map { (typeVal, typeLabel) ->
                        DropdownOption(typeVal, typeLabel, "tx_split_type_${typeVal.lowercase()}")
                    },
                    selected = splitType,
                    onSelect = onSplitTypeSelect,
                    fieldTestTag = "tx_split_type_dropdown"
                )

                if (secondAccountMissing) {
                    Text(
                        text = SECOND_ACCOUNT_MISSING_TEXT,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                } else if (splitType == TransactionType.TRANSFER) {
                    val splitAccountOptions = buildList {
                        accounts.filter { it.id != accountId }.forEach { add(it.id to it.name) }
                        if (existingCashAccount == null && accountId != CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) {
                            add(CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID to cashOptionLabel)
                        }
                    }
                    val isIncomingMain = txType == TransactionType.INCOME || txType == TransactionType.REFUND
                    ChoiceDropdown(
                        label = if (isIncomingMain) "Teilbetrag stammt von Konto" else "Zielkonto des Teilbetrags",
                        placeholder = "Konto wählen",
                        options = splitAccountOptions.map { (optId, optName) ->
                            DropdownOption(optId, optName, "tx_split_target_account_$optId")
                        },
                        selected = splitTransferTargetId,
                        onSelect = onSplitTransferTargetChange,
                        fieldTestTag = "tx_split_target_dropdown"
                    )
                } else {
                    val splitCatObj = categories.firstOrNull { it.id == splitCategoryId }
                    Text("Kategorie des Teilbetrags", style = MaterialTheme.typography.labelMedium)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenSplitCategoryPicker() }
                            .testTag("tx_split_category_btn")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = splitCatObj?.name ?: "Kategorie auswählen",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = splitMerchant,
                    onValueChange = onSplitMerchantChange,
                    label = { Text("Bezeichnung des Teilbetrags (optional)") },
                    placeholder = { Text("Leer = automatisch (z. B. Geld abheben)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("tx_split_merchant_input")
                )
            }
        }
    }
}
