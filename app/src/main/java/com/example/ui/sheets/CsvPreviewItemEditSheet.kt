// CsvPreviewItemEditDialog: edits one row of the CSV import preview before it is imported.
// Opened from CsvImportDialog (CsvImportSheet.kt).

package com.example.ui.sheets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.ImportPreviewItem
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.SafeAppDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CsvPreviewItemEditDialog(
    item: ImportPreviewItem,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    existingTransactions: List<TransactionEntity>,
    allPreviewItems: List<ImportPreviewItem>,
    fixedItems: List<FixedItemEntity>,
    initialForcedType: String? = null,
    otherSameGroupCount: Int,
    onSave: (
        merchantName: String,
        type: String,
        categoryId: Long?,
        applyToSameGroup: Boolean,
        linkedRefundTxId: Long?,
        linkedRefundPreviewItemId: String?,
        refundTargetYearMonth: String?,
        linkedFixedItemId: Long?,
        transferAccountId: Long?
    ) -> Unit,
    onDismiss: () -> Unit
) {
    val existingCashAcc = remember(accounts) { CashDepositMatcher.findCashAccount(accounts) }
    val defaultCashTarget = existingCashAcc?.id ?: CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
    var merchantName by remember(item.id) { mutableStateOf(item.merchantName) }
    var selectedType by remember(item.id, initialForcedType) { mutableStateOf(initialForcedType ?: item.type) }
    var selectedTransferAccountId by remember(item.id, accounts) {
        val fallback = defaultCashTarget.takeIf { it != item.accountId }
            ?: accounts.firstOrNull { it.id != item.accountId }?.id
        mutableStateOf(item.transferAccountId ?: fallback)
    }
    var selectedCategoryId by remember(item.id, initialForcedType) {
        val initialCat = categories.firstOrNull { it.id == item.categoryId }
        val resolved = if ((initialForcedType ?: item.type) == TransactionType.REFUND && initialCat?.isIncome == true) {
            null
        } else {
            item.categoryId
        }
        mutableStateOf(resolved)
    }
    var applyToSameGroup by remember(item.id, initialForcedType) {
        mutableStateOf(
            otherSameGroupCount > 0 &&
                initialForcedType != TransactionType.REFUND &&
                !item.hasGenericMerchantName
        )
    }
    var linkedRefundTxId by remember(item.id) { mutableStateOf(item.linkedRefundTxId) }
    var linkedRefundPreviewItemId by remember(item.id) { mutableStateOf(item.linkedRefundPreviewItemId) }
    var refundTargetYearMonth by remember(item.id) { mutableStateOf(item.refundTargetYearMonth) }
    var selectedFixedItemId by remember(item.id, initialForcedType) {
        mutableStateOf(
            if ((initialForcedType ?: item.type) == TransactionType.REFUND) {
                null
            } else {
                item.linkedFixedItemId
            }
        )
    }
    var showCategoryPicker by remember { mutableStateOf(false) }
    var showExpenseLinkPicker by remember { mutableStateOf(false) }

    val selectedCategory = remember(categories, selectedCategoryId) {
        categories.firstOrNull { it.id == selectedCategoryId }
    }
    val refundCandidates = remember(existingTransactions, allPreviewItems, item.id, merchantName, item.amountCents) {
        buildExpenseLinkCandidates(
            existingTransactions = existingTransactions,
            previewItems = allPreviewItems,
            excludePreviewItemId = item.id,
            hintMerchant = merchantName,
            hintAmountCents = item.amountCents,
            referenceDateKey = item.dateKey
        )
    }
    val linkedRefundCandidate = remember(refundCandidates, linkedRefundTxId, linkedRefundPreviewItemId) {
        refundCandidates.firstOrNull { cand ->
            (linkedRefundTxId != null && cand.txId == linkedRefundTxId) ||
                (linkedRefundPreviewItemId != null && cand.previewItemId == linkedRefundPreviewItemId)
        }
    }
    val compatibleFixedItems = remember(selectedType, fixedItems) {
        when (selectedType) {
            TransactionType.EXPENSE -> fixedItems.filter { it.isActive && it.type == FixedItemType.EXPENSE }
            TransactionType.INCOME -> fixedItems.filter { it.isActive && it.type == FixedItemType.INCOME }
            else -> emptyList()
        }
    }
    val activeSelectedFixed = remember(compatibleFixedItems, selectedFixedItemId) {
        compatibleFixedItems.firstOrNull { it.id == selectedFixedItemId }
    }
    val rawDetails = item.rawCsvDetails.ifBlank { item.rawPurpose }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("csv_item_edit_dialog")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Buchung prüfen & bearbeiten",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${DateUtils.formatDateGerman(item.dateKey)} · ${CurrencyUtils.formatEuro(item.amountCents)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (rawDetails.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("csv_item_raw_details_box")
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "Original-CSV-Daten",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = rawDetails,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = merchantName,
                        onValueChange = { merchantName = it },
                        label = { Text("Händler / Bezeichnung") },
                        placeholder = { Text("z. B. REWE oder Bäckerei") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("csv_edit_merchant_input")
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChoiceDropdown(
                            label = "Buchungstyp",
                            options = listOf(
                                TransactionType.EXPENSE to "Ausgabe",
                                TransactionType.INCOME to "Einnahme",
                                TransactionType.REFUND to "Rückzahlung",
                                TransactionType.TRANSFER to "Umbuchung"
                            ).map { (typeVal, label) ->
                                DropdownOption(typeVal, label, "csv_edit_type_${typeVal.lowercase()}")
                            },
                            selected = selectedType,
                            onSelect = { typeVal ->
                                selectedType = typeVal
                                if (typeVal == TransactionType.REFUND || typeVal == TransactionType.TRANSFER) {
                                    selectedFixedItemId = null
                                    if (typeVal == TransactionType.REFUND) {
                                        val currentCat = categories.firstOrNull { it.id == selectedCategoryId }
                                        if (currentCat?.isIncome == true) {
                                            selectedCategoryId = null
                                        }
                                    }
                                } else if (selectedFixedItemId != null) {
                                    val expected = if (typeVal == TransactionType.INCOME) FixedItemType.INCOME else FixedItemType.EXPENSE
                                    if (fixedItems.none { it.id == selectedFixedItemId && it.type == expected }) {
                                        selectedFixedItemId = null
                                    }
                                }
                            },
                            fieldTestTag = "csv_edit_type_dropdown"
                        )
                    }

                    if (selectedType == TransactionType.TRANSFER) {
                        val targetOptions = buildList {
                            accounts.filter { it.id != item.accountId }.forEach { add(it.id to it.name) }
                            if (existingCashAcc == null && item.accountId != CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID) {
                                add(CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID to "Bargeld (neu anlegen)")
                            }
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChoiceDropdown(
                                label = "Zielkonto (z. B. Bargeld für Geld abheben)",
                                placeholder = "Zielkonto wählen",
                                options = targetOptions.map { (optId, optName) ->
                                    DropdownOption(optId, optName, "csv_edit_target_account_$optId")
                                },
                                selected = selectedTransferAccountId,
                                onSelect = { selectedTransferAccountId = it },
                                fieldTestTag = "csv_edit_target_account_dropdown"
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = if (selectedType == TransactionType.REFUND) "Ausgaben-Kategorie" else "Kategorie",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Surface(
                                onClick = { showCategoryPicker = true },
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("csv_edit_category_btn")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (selectedCategory != null) {
                                        CategoryIconBadge(
                                            iconKey = selectedCategory.iconKey,
                                            colorHex = selectedCategory.colorHex,
                                            size = 32.dp,
                                            iconSize = 18.dp
                                        )
                                        Spacer(Modifier.width(10.dp))
                                    }
                                    Text(
                                        text = selectedCategory?.name ?: "Kategorie auswählen",
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(
                                        Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = "Kategorie wählen",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }

                    if (selectedType == TransactionType.REFUND) {
                        ExpenseLinkSelectorRow(
                            linkedCandidate = linkedRefundCandidate,
                            onOpenPicker = { showExpenseLinkPicker = true },
                            onClear = {
                                linkedRefundTxId = null
                                linkedRefundPreviewItemId = null
                            }
                        )
                        RefundAttributionSection(
                            bookingYearMonth = item.yearMonth,
                            linkedCandidate = linkedRefundCandidate,
                            selectedTargetYearMonth = refundTargetYearMonth,
                            onSelectTargetYearMonth = { refundTargetYearMonth = it }
                        )
                    }

                    if (compatibleFixedItems.isNotEmpty() &&
                        (selectedType == TransactionType.EXPENSE || selectedType == TransactionType.INCOME)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ChoiceDropdown(
                                label = if (selectedType == TransactionType.INCOME) {
                                    "Mit fester Einnahme verknüpfen (optional)"
                                } else {
                                    "Mit Fixkosten verknüpfen (optional)"
                                },
                                options = listOf(DropdownOption<Long?>(null, "Kein Fixposten", "csv_edit_fixed_none")) +
                                    compatibleFixedItems.map { fix ->
                                        DropdownOption<Long?>(
                                            fix.id,
                                            "${fix.title} (${CurrencyUtils.formatEuroCompact(fix.amountCents)})",
                                            "csv_edit_fixed_${fix.id}"
                                        )
                                    },
                                selected = activeSelectedFixed?.id,
                                onSelect = { fixId ->
                                    selectedFixedItemId = fixId
                                    val fix = compatibleFixedItems.firstOrNull { it.id == fixId }
                                    if (selectedCategoryId == null && fix?.categoryId != null) {
                                        selectedCategoryId = fix.categoryId
                                    }
                                },
                                fieldTestTag = "csv_edit_fixed_dropdown"
                            )
                            if (activeSelectedFixed != null) {
                                Text(
                                    text = "Für ${DateUtils.formatMonthYearGerman(item.yearMonth)} zählt der tatsächliche Buchungsbetrag; der Plantag wird automatisch auf den ${item.dayOfMonth}. aktualisiert.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (otherSameGroupCount > 0) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { applyToSameGroup = !applyToSameGroup }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = applyToSameGroup,
                                onCheckedChange = { applyToSameGroup = it },
                                modifier = Modifier.testTag("csv_edit_apply_group_checkbox")
                            )
                            Text(
                                text = "Änderung auch für $otherSameGroupCount weitere Zeile${if (otherSameGroupCount == 1) "" else "n"} mit „${item.merchantName}“ übernehmen",
                                style = MaterialTheme.typography.bodySmall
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
                        val fallbackTitle = if (selectedType == TransactionType.TRANSFER) "Umbuchung" else item.merchantName
                        onSave(
                            merchantName.trim().ifBlank { fallbackTitle },
                            selectedType,
                            if (selectedType == TransactionType.TRANSFER) null else selectedCategoryId,
                            applyToSameGroup,
                            if (selectedType == TransactionType.REFUND) linkedRefundTxId else null,
                            if (selectedType == TransactionType.REFUND) linkedRefundPreviewItemId else null,
                            if (selectedType == TransactionType.REFUND) {
                                refundTargetYearMonth?.takeIf { it.isNotBlank() && it != item.yearMonth }
                            } else null,
                            if (selectedType == TransactionType.TRANSFER) null else activeSelectedFixed?.id,
                            if (selectedType == TransactionType.TRANSFER) selectedTransferAccountId else null
                        )
                    },
                    enabled = merchantName.isNotBlank() || selectedType == TransactionType.TRANSFER,
                    modifier = Modifier.testTag("csv_edit_save_btn")
                ) {
                    Text("Übernehmen")
                }
            }
        }
    }

    if (showCategoryPicker) {
        CategoryPickerDialog(
            title = "Kategorie wählen",
            subtitle = merchantName.takeIf { it.isNotBlank() },
            categories = categories,
            selectedCategoryId = selectedCategoryId,
            showRememberToggle = false,
            onSelect = { catId, _ ->
                selectedCategoryId = catId
                showCategoryPicker = false
            },
            onDismiss = { showCategoryPicker = false }
        )
    }

    if (showExpenseLinkPicker) {
        ExpenseLinkPickerDialog(
            candidates = refundCandidates,
            categories = categories,
            selectedTxId = linkedRefundTxId,
            selectedPreviewItemId = linkedRefundPreviewItemId,
            referenceYearMonth = item.yearMonth,
            onSelect = { cand ->
                linkedRefundTxId = cand?.txId
                linkedRefundPreviewItemId = cand?.previewItemId
                if (cand != null) {
                    if (cand.categoryId != null) {
                        selectedCategoryId = cand.categoryId
                    }
                    if (cand.spread == null && cand.yearMonth != item.yearMonth && refundTargetYearMonth == null) {
                        refundTargetYearMonth = cand.yearMonth
                    }
                }
                showExpenseLinkPicker = false
            },
            onDismiss = { showExpenseLinkPicker = false }
        )
    }
}
