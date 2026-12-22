// Sections of TransactionEditDialog (TransactionEditSheet.kt) shown above "Weitere Optionen": date, category,
// accounts, expense distribution, income scope, original purpose text, plus the hide/delete rows at the end.
// They only display values; all state and its changes stay in TransactionEditDialog.

package com.example.ui.sheets

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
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
import com.example.ui.theme.BookingExpenseDark
import com.example.ui.theme.BookingExpenseLight
import com.example.ui.theme.BookingIncomeDark
import com.example.ui.theme.BookingIncomeLight
import com.example.ui.theme.BookingOnChipDark
import com.example.ui.theme.BookingOnChipLight
import com.example.ui.theme.BookingRefundDark
import com.example.ui.theme.BookingRefundLight
import com.example.ui.theme.BookingTransferDark
import com.example.ui.theme.BookingTransferLight
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.AiAuxiliaryState
import androidx.compose.foundation.layout.ColumnScope

/** Subtly tinted card that groups one part of the booking form. */
@Composable
internal fun FormSectionCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val ext = LocalFinanceColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = ext.accentText.copy(alpha = if (ext.isDark) 0.07f else 0.045f),
        border = BorderStroke(1.dp, ext.accentText.copy(alpha = if (ext.isDark) 0.18f else 0.14f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

/** Colour of a booking type: filled chip and amount. Contrast-checked in Color.kt. */
internal fun bookingTypeColor(type: String, isDark: Boolean): Color = when (type) {
    TransactionType.INCOME -> if (isDark) BookingIncomeDark else BookingIncomeLight
    TransactionType.TRANSFER -> if (isDark) BookingTransferDark else BookingTransferLight
    TransactionType.REFUND -> if (isDark) BookingRefundDark else BookingRefundLight
    else -> if (isDark) BookingExpenseDark else BookingExpenseLight
}

/** "Art der Buchung" as four coloured chips, two per row; the chosen one is filled. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookingTypeChips(
    selected: String,
    onSelect: (String) -> Unit
) {
    val ext = LocalFinanceColors.current
    val onChip = if (ext.isDark) BookingOnChipDark else BookingOnChipLight
    val options = listOf(
        Triple(TransactionType.EXPENSE, "Ausgabe", "tx_type_expense"),
        Triple(TransactionType.INCOME, "Einnahme", "tx_type_income"),
        Triple(TransactionType.REFUND, "Rückzahlung", "tx_type_refund"),
        Triple(TransactionType.TRANSFER, "Umbuchung", "tx_type_transfer")
    )
    Text("Art der Buchung", style = MaterialTheme.typography.labelLarge)
    FlowRow(
        maxItemsInEachRow = 2,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tx_type_chips")
    ) {
        options.forEach { (type, label, tag) ->
            val color = bookingTypeColor(type, ext.isDark)
            val isSelected = selected == type
            FilterChip(
                selected = isSelected,
                onClick = { onSelect(type) },
                label = {
                    Text(
                        text = label,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                leadingIcon = if (isSelected) {
                    { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                } else null,
                colors = FilterChipDefaults.filterChipColors(
                    labelColor = color,
                    selectedContainerColor = color,
                    selectedLabelColor = onChip,
                    selectedLeadingIconColor = onChip
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = isSelected,
                    borderColor = color.copy(alpha = 0.5f),
                    selectedBorderColor = color
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag(tag)
            )
        }
    }
}

/** Filled look of a chosen choice chip (accounts, cost spread): strong accent fill, readable label. */
@Composable
internal fun accentChipColors() = FilterChipDefaults.filterChipColors(
    labelColor = MaterialTheme.colorScheme.onSurface,
    selectedContainerColor = LocalFinanceColors.current.accentText,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimary
)

/** Border of [accentChipColors] chips; red while [isError]. */
@Composable
internal fun accentChipBorder(selected: Boolean, isError: Boolean = false) = FilterChipDefaults.filterChipBorder(
    enabled = true,
    selected = selected,
    borderColor = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    },
    selectedBorderColor = LocalFinanceColors.current.accentText
)

/** Check mark shown in a chosen chip, so the choice does not rest on colour alone. */
@Composable
internal fun ChipCheckIcon() {
    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
}

/** Up to this many accounts are shown as chips, more as a dropdown. */
internal const val MAX_ACCOUNT_CHIPS = 4

/**
 * One account choice: chips when [useChips], otherwise a dropdown. Option tags are "$optionTagPrefix<id>" in both;
 * the chip row is tagged "${optionTagPrefix}chips", the dropdown field [dropdownTag]. [errorText] shows under it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AccountChoice(
    label: String,
    placeholder: String,
    options: List<Pair<Long, String>>,
    selected: Long?,
    useChips: Boolean,
    optionTagPrefix: String,
    dropdownTag: String,
    errorText: String?,
    onSelect: (Long) -> Unit
) {
    if (useChips) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("${optionTagPrefix}chips")
        ) {
            options.forEach { (id, name) ->
                val isSelected = selected == id
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelect(id) },
                    label = {
                        Text(
                            text = name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                    },
                    leadingIcon = if (isSelected) {
                        { ChipCheckIcon() }
                    } else null,
                    colors = accentChipColors(),
                    border = accentChipBorder(isSelected, isError = errorText != null),
                    modifier = Modifier.testTag("$optionTagPrefix$id")
                )
            }
        }
    } else {
        ChoiceDropdown(
            label = label,
            placeholder = placeholder,
            options = options.map { (id, name) -> DropdownOption(id, name, "$optionTagPrefix$id") },
            selected = selected,
            onSelect = onSelect,
            fieldTestTag = dropdownTag
        )
    }
    if (errorText != null) {
        Text(
            text = errorText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("${optionTagPrefix}error")
        )
    }
}

/** Booking date with a calendar button; [trailing] sits on the same line (the online lookup). */
@Composable
internal fun TransactionDateField(
    selectedYearMonth: String,
    selectedDayOfMonth: Int,
    onClick: () -> Unit,
    trailing: (@Composable () -> Unit)? = null
) {
    val ext = LocalFinanceColors.current
    val formattedDate = DateUtils.formatDateGerman(
        DateUtils.makeDateKey(selectedYearMonth, selectedDayOfMonth)
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .weight(1f)
                .clickable { onClick() }
                .testTag("tx_date_picker_btn")
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Buchungsdatum",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    Text(
                        text = formattedDate,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1
                    )
                }
                IconButton(onClick = onClick, modifier = Modifier.testTag("tx_date_change_icon")) {
                    Icon(
                        imageVector = Icons.Rounded.CalendarToday,
                        contentDescription = "Datum ändern",
                        tint = ext.accentText,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        trailing?.invoke()
    }
}

/** Looks the merchant up online (or with the AI only) and suggests a category. */
@Composable
internal fun AiCategorizeButton(
    merchant: String,
    rawPurpose: String,
    aiState: AiAuxiliaryState,
    webSearchEnabled: Boolean,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = (merchant.isNotBlank() || rawPurpose.isNotBlank()) && !aiState.isCategorizingMerchant,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        modifier = Modifier.testTag("tx_ai_categorize_btn")
    ) {
        if (aiState.isCategorizingMerchant) {
            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(6.dp))
            Text(if (webSearchEnabled) "Suche online…" else "KI prüft…")
        } else {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            if (webSearchEnabled) {
                Column {
                    Text("Online erkennen", style = MaterialTheme.typography.labelLarge)
                    Text("mit Google", style = MaterialTheme.typography.labelSmall)
                }
            } else {
                Text("Mit KI erkennen")
            }
        }
    }
}

/** Category part of the dialog: AI result, category selector, hints and the "remember for this merchant" checkbox. */
@Composable
internal fun TransactionCategorySection(
    txType: String,
    selectedCatObj: CategoryEntity?,
    existing: TransactionEntity?,
    rememberRule: Boolean,
    aiState: AiAuxiliaryState,
    onOpenCategoryPicker: () -> Unit,
    onRememberRuleChange: (Boolean) -> Unit
) {
    val ext = LocalFinanceColors.current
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
                    "Nicht eindeutig erkannt · bitte Kategorie wählen (${sug.reason})"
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
            text = "Wird mit der Kategorie verrechnet",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else if (selectedCatObj != null &&
        ((txType == TransactionType.EXPENSE && selectedCatObj.isIncome) ||
            (txType == TransactionType.INCOME && !selectedCatObj.isIncome))
    ) {
        Text(
            text = "Wird mit „${selectedCatObj.name}“ verrechnet",
            style = MaterialTheme.typography.bodySmall,
            color = ext.accentText
        )
    }

    if (existing?.isCategoryManual == true && existing.categoryId != null && !rememberRule) {
        Text(
            text = "Manuell zugewiesen",
            style = MaterialTheme.typography.bodySmall,
            color = ext.accentText
        )
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = rememberRule, role = Role.Checkbox, onValueChange = onRememberRuleChange)
            .padding(vertical = 4.dp)
            .testTag("tx_remember_rule_row")
    ) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            Checkbox(checked = rememberRule, onCheckedChange = null)
        }
        Text("Kategorie für diesen Anbieter merken", style = MaterialTheme.typography.bodySmall)
    }
}

/** Shown instead of saving a transfer while there is only one (cash) account. */
internal const val SECOND_ACCOUNT_MISSING_TEXT = "Lege zuerst im Tab „Prognose“ ein weiteres Konto an."

/** Account selection: source and target account for a transfer, otherwise the booking account (+ cash deposit option). */
@Composable
internal fun TransactionAccountSection(
    txType: String,
    existing: TransactionEntity?,
    accounts: List<AccountEntity>,
    existingCashAccount: AccountEntity?,
    cashOptionLabel: String,
    accountId: Long?,
    transferAccountId: Long?,
    isManualCashDeposit: Boolean,
    /** No account chosen yet and saving was tried: the choice is marked red. */
    accountMissing: Boolean,
    /** Only cash there: this transfer has no possible target and can't be saved. */
    secondAccountMissing: Boolean,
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
        // Decided on the full list (the cash option counts), so both sides look the same
        val useChips = allSourceOptions.size <= MAX_ACCOUNT_CHIPS
        AccountChoice(
            label = "Von Konto",
            placeholder = "Konto wählen",
            options = allSourceOptions,
            selected = accountId,
            useChips = useChips,
            optionTagPrefix = "tx_source_account_",
            dropdownTag = "tx_source_account_dropdown",
            errorText = if (accountMissing) "Bitte das Konto wählen, von dem das Geld kommt" else null,
            onSelect = onSourceAccountSelect
        )

        val targetOptions = allSourceOptions.filter { it.first != accountId }
        AccountChoice(
            label = "Auf Zielkonto",
            placeholder = "Zielkonto wählen",
            options = targetOptions,
            selected = transferAccountId,
            useChips = useChips,
            optionTagPrefix = "tx_target_account_",
            dropdownTag = "tx_target_account_dropdown",
            errorText = if (secondAccountMissing) SECOND_ACCOUNT_MISSING_TEXT else null,
            onSelect = onTargetAccountSelect
        )
        if (existing?.isTransferCounterpart == true && transferAccountId == null) {
            Text(
                text = "Umbuchungseingang · Zielkonto nur zum Umkehren wählen",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                text = "Vom Konto aufs Zielkonto",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    } else {
        AccountChoice(
            label = "Konto",
            placeholder = "Konto wählen",
            options = accounts.map { it.id to it.name },
            selected = accountId,
            useChips = accounts.size <= MAX_ACCOUNT_CHIPS,
            optionTagPrefix = "tx_account_",
            dropdownTag = "tx_account_dropdown",
            errorText = if (accountMissing) "Bitte ein Konto wählen" else null,
            onSelect = onAccountSelect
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
                        text = "Bargeld eingezahlt",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Zieht Bargeld automatisch ab",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

/**
 * Expense distribution: a switch "Auf mehrere Monate verteilen" (off = only this month), then 12 months
 * ([ExpenseAllocationMode.ANNUAL_SPREAD]) or another number of months ([ExpenseAllocationMode.CUSTOM_RANGE]).
 * Linking an annual spread to a Fixposten sits under "Weitere Optionen" ([AnnualFixedSection]).
 */
@Composable
internal fun ExpenseAllocationSection(
    allocationMode: String,
    customSpreadMonths: String,
    showValidationErrors: Boolean,
    onAllocationModeChange: (String) -> Unit,
    onCustomSpreadMonthsChange: (String) -> Unit
) {
    val isSpread = allocationMode != ExpenseAllocationMode.SINGLE_MONTH
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = isSpread,
                role = Role.Switch,
                onValueChange = { on ->
                    onAllocationModeChange(if (on) ExpenseAllocationMode.ANNUAL_SPREAD else ExpenseAllocationMode.SINGLE_MONTH)
                }
            )
            .testTag("tx_allocation_dropdown")
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text("Auf mehrere Monate verteilen", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = when (allocationMode) {
                    ExpenseAllocationMode.ANNUAL_SPREAD -> "Zählt 12 Monate lang anteilig"
                    ExpenseAllocationMode.CUSTOM_RANGE -> "Zählt anteilig über mehrere Monate"
                    else -> "Zählt nur in diesem Monat"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        // The row handles the click, so the switch only shows the state
        Switch(checked = isSpread, onCheckedChange = null)
    }

    if (isSpread) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val annualSelected = allocationMode == ExpenseAllocationMode.ANNUAL_SPREAD
            FilterChip(
                selected = annualSelected,
                onClick = { onAllocationModeChange(ExpenseAllocationMode.ANNUAL_SPREAD) },
                label = { Text("12 Monate") },
                leadingIcon = if (annualSelected) { { ChipCheckIcon() } } else null,
                colors = accentChipColors(),
                border = accentChipBorder(annualSelected),
                modifier = Modifier.testTag("tx_allocation_chip_annual")
            )
            val customSelected = allocationMode == ExpenseAllocationMode.CUSTOM_RANGE
            FilterChip(
                selected = customSelected,
                onClick = { onAllocationModeChange(ExpenseAllocationMode.CUSTOM_RANGE) },
                label = { Text("Andere Anzahl") },
                leadingIcon = if (customSelected) { { ChipCheckIcon() } } else null,
                colors = accentChipColors(),
                border = accentChipBorder(customSelected),
                modifier = Modifier.testTag("tx_allocation_chip_custom")
            )
        }
    }

    if (allocationMode == ExpenseAllocationMode.CUSTOM_RANGE) {
        OutlinedTextField(
            value = customSpreadMonths,
            onValueChange = { onCustomSpreadMonthsChange(it.filter { ch -> ch.isDigit() }.take(3)) },
            label = { Text("Auf wie viele Monate aufteilen?") },
            isError = showValidationErrors && !isValidSpreadMonths(customSpreadMonths),
            supportingText = if (showValidationErrors && !isValidSpreadMonths(customSpreadMonths)) {
                { Text("Bitte 2 bis 60 Monate angeben") }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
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
            text = "Erhöht Sparziel und Kontostand, nicht das freie Geld",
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
            text = "Überweisungstext anzeigen",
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
                text = "Buchung verstecken",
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
