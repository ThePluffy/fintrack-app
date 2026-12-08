// CsvImportDialog: picks a CSV file for an account, shows the parsed preview and imports the selected rows.
// Opened from FinanzKompassApp; a preview row is edited in CsvPreviewItemEditDialog (CsvPreviewItemEditSheet.kt).

package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvParseResult
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.ImportPreviewItem
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.AiAuxiliaryState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CsvImportDialog(
    title: String = "CSV importieren",
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    existingTransactions: List<TransactionEntity> = emptyList(),
    fixedItems: List<FixedItemEntity> = emptyList(),
    preview: CsvParseResult?,
    aiState: AiAuxiliaryState = AiAuxiliaryState(),
    onPickCsvFile: (AccountEntity) -> Unit,
    onToggleItem: (String) -> Unit,
    onSetAllSelected: (Boolean) -> Unit = {},
    onUpdateItemCategory: (String, Long?) -> Unit,
    onUpdateItemDetails: (
        itemId: String,
        merchantName: String,
        type: String,
        categoryId: Long?,
        applyToSameGroup: Boolean,
        linkedRefundTxId: Long?,
        linkedRefundPreviewItemId: String?,
        refundTargetYearMonth: String?,
        linkedFixedItemId: Long?,
        transferAccountId: Long?
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
    onSkipWebLookup: () -> Unit = {},
    onCommitImport: (List<ImportPreviewItem>, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalFinanceColors.current
    var selectedAccountId by rememberSaveable { mutableStateOf(accounts.firstOrNull()?.id) }
    val selectedAccount = accounts.firstOrNull { it.id == selectedAccountId } ?: accounts.firstOrNull()
    var rememberRules by remember { mutableStateOf(true) }
    var pickingItemForCategory by remember { mutableStateOf<ImportPreviewItem?>(null) }
    var inspectingItem by remember { mutableStateOf<ImportPreviewItem?>(null) }
    var inspectingForcedType by remember { mutableStateOf<String?>(null) }
    var onlyUnreviewed by remember(preview == null) { mutableStateOf(false) }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("csv_import_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge)
            }

                if (aiState.isParsingCsv) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 32.dp)
                            .testTag("csv_parsing_indicator"),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "CSV-Datei wird eingelesen & geprüft…",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Große Kontoauszüge werden auf Duplikate geprüft.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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
                    }
                } else if (preview == null) {
                    Column(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            "Wähle zuerst das Zielkonto und anschließend deine exportierte CSV-Datei. Doppelte Buchungen werden automatisch erkannt und gestrichen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text("Zielkonto:", style = MaterialTheme.typography.labelLarge)
                        if (accounts.isEmpty()) {
                            Text(
                                "Noch kein Konto vorhanden – lege es zuerst im Tab „Prognose“ unter „Vermögen & Konten“ an.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        if (accounts.isNotEmpty()) {
                            ChoiceDropdown(
                                placeholder = "Konto wählen",
                                options = accounts.map { acc -> DropdownOption(acc.id, acc.name, "csv_account_${acc.id}") },
                                selected = selectedAccount?.id,
                                onSelect = { selectedAccountId = it },
                                fieldTestTag = "csv_account_dropdown"
                            )
                        }
                        Button(
                            onClick = { selectedAccount?.let(onPickCsvFile) },
                            enabled = selectedAccount != null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("csv_pick_file_btn")
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("CSV-Datei auswählen")
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = onDismiss) { Text("Schließen") }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (preview.errorMessage != null) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = ext.negative.copy(alpha = 0.12f)
                            ) {
                                Text(
                                    preview.errorMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ext.negative,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                            OutlinedButton(
                                onClick = { selectedAccount?.let(onPickCsvFile) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("Andere CSV-Datei auswählen")
                            }
                        } else {
                            val catMap = remember(categories) { categories.associateBy { it.id } }
                            val accMap = remember(accounts) { accounts.associateBy { it.id } }
                            val importableItems = remember(preview.items) {
                                preview.items.filter { !it.isDuplicate }
                            }
                            val merchantCounts = remember(importableItems) {
                                importableItems
                                    .filter { !it.hasGenericMerchantName }
                                    .groupingBy { it.merchantName.trim().lowercase() }
                                    .eachCount()
                            }
                            val unreviewedItems = remember(importableItems) {
                                importableItems.filter {
                                    it.type != TransactionType.TRANSFER && (it.needsCategoryReview || it.categoryId == null)
                                }
                            }
                            val unreviewedMerchantCount = remember(unreviewedItems) {
                                val realMerchants = unreviewedItems
                                    .filter { !it.hasGenericMerchantName }
                                    .map { it.merchantName.trim().lowercase() }
                                    .filter { it.isNotBlank() }
                                    .distinct()
                                    .size
                                val genericSingleRows = unreviewedItems.count { it.hasGenericMerchantName }
                                realMerchants + genericSingleRows
                            }
                            val displayedItems = remember(importableItems, onlyUnreviewed, unreviewedItems) {
                                if (onlyUnreviewed && unreviewedItems.isNotEmpty()) unreviewedItems else importableItems
                            }

                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text("Format erkannt: ${preview.detectedFormat.label}", style = MaterialTheme.typography.labelLarge)
                                    val reconciledInfo = if (preview.reconciledManualCount > 0) {
                                        " · Manuell abgeglichen: ${preview.reconciledManualCount}"
                                    } else ""
                                    Text(
                                        "Neu: ${importableItems.size} · Duplikate gestrichen: ${preview.skippedDuplicatesCount} · " +
                                            "Rückzahlungen: ${preview.refundsCount}$reconciledInfo",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (preview.pendingRowsCount > 0 || preview.unreadableRowsCount > 0) {
                                        Text(
                                            text = listOfNotNull(
                                                preview.pendingRowsCount.takeIf { it > 0 }?.let {
                                                    "$it vorgemerkte Umsätze übersprungen (kommen mit dem nächsten Auszug)"
                                                },
                                                preview.unreadableRowsCount.takeIf { it > 0 }?.let {
                                                    "$it Zeilen nicht lesbar (Datum oder Betrag fehlt) und übersprungen"
                                                }
                                            ).joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ext.warning,
                                            modifier = Modifier.testTag("csv_skipped_rows_notice")
                                        )
                                    }
                                    if (importableItems.isEmpty() && preview.skippedDuplicatesCount > 0) {
                                        Text(
                                            text = "Alle ${preview.skippedDuplicatesCount} Buchungen dieses Auszugs sind bereits importiert und wurden als Duplikate gestrichen.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = ext.positive,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.testTag("csv_all_duplicates_notice")
                                        )
                                    } else {
                                        Text(
                                            text = if (unreviewedMerchantCount > 0) {
                                                "Noch $unreviewedMerchantCount Händler (${unreviewedItems.size} Buchungen) zu prüfen – 1× pro Händler wählen genügt"
                                            } else {
                                                "Alle Händler sind kategorisiert ✓"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (unreviewedMerchantCount > 0) ext.warning else ext.positive,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.testTag("csv_unreviewed_counter")
                                        )
                                    }
                                }
                            }

                            if (unreviewedItems.isNotEmpty()) {
                                ChoiceDropdown(
                                    label = "Anzeigen",
                                    options = listOf(
                                        DropdownOption(false, "Alle (${importableItems.size})"),
                                        DropdownOption(true, "Nur ungeprüfte (${unreviewedItems.size})", "csv_filter_unreviewed_chip")
                                    ),
                                    selected = onlyUnreviewed,
                                    onSelect = { onlyUnreviewed = it },
                                    fieldTestTag = "csv_filter_dropdown"
                                )
                            }

                            aiState.csvCategoryBulkFeedback?.takeIf { it.isNotBlank() }?.let { feedback ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = ext.positive.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, ext.positive.copy(alpha = 0.45f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("csv_bulk_category_feedback")
                                ) {
                                    Text(
                                        text = feedback,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ext.positive,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                                    )
                                }
                            }

                            if (aiState.isLookingUpCsvMerchants) {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("csv_web_lookup_banner")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Text(
                                            text = "Suche unbekannte Händler online (${aiState.csvLookupCompleted}/${aiState.csvLookupTotal})…",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = onSkipWebLookup,
                                            modifier = Modifier.testTag("csv_skip_web_lookup_btn")
                                        ) {
                                            Text("Überspringen")
                                        }
                                    }
                                }
                            } else if (aiState.csvLookupSkippedCount > 0) {
                                Text(
                                    text = "${aiState.csvLookupSkippedCount} Online-Suche(n) wegen Zeitlimit übersprungen – du kannst diese Kategorien manuell wählen.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            // Bulk (de)selection – unticking 80 rows one by one was the only option before
                            if (importableItems.size > 1) {
                                val selectedCount = importableItems.count { it.isSelectedForImport }
                                val allSelected = selectedCount == importableItems.size
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "$selectedCount von ${importableItems.size} ausgewählt",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    TextButton(
                                        onClick = { onSetAllSelected(!allSelected) },
                                        modifier = Modifier.testTag("csv_toggle_all_btn")
                                    ) {
                                        Text(if (allSelected) "Alle abwählen" else "Alle auswählen")
                                    }
                                }
                            }

                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f, fill = false)
                                    .heightIn(max = 340.dp),
                                contentPadding = PaddingValues(bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(displayedItems, key = { it.id }) { item ->
                                    val sameMerchantCount = if (item.hasGenericMerchantName) {
                                        1
                                    } else {
                                        merchantCounts[item.merchantName.trim().lowercase()] ?: 1
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (item.isDuplicate) 0.25f else 0.5f)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 8.dp, vertical = 8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Checkbox(
                                                checked = item.isSelectedForImport && !item.isDuplicate,
                                                enabled = !item.isDuplicate,
                                                onCheckedChange = { onToggleItem(item.id) }
                                            )
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clickable(enabled = !item.isDuplicate) { inspectingItem = item },
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = item.merchantName,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    if (sameMerchantCount > 1 && !item.isDuplicate) {
                                                        Surface(
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = MaterialTheme.colorScheme.secondaryContainer
                                                        ) {
                                                            Text(
                                                                text = "${sameMerchantCount}×",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                fontWeight = FontWeight.SemiBold,
                                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                            )
                                                        }
                                                    }
                                                }
                                                val typeSubtitle = when {
                                                    item.isDuplicate && item.upgradesLiveTxId != null -> " · bestätigt Live-Buchung"
                                                    item.isDuplicate -> " · Duplikat (übersprungen)"
                                                    item.type == TransactionType.TRANSFER -> {
                                                        val targetName = when (item.transferAccountId) {
                                                            CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID -> "Bargeld"
                                                            null -> "Konto"
                                                            else -> accMap[item.transferAccountId]?.name ?: "Konto"
                                                        }
                                                        " · Umbuchung → $targetName"
                                                    }
                                                    item.type == TransactionType.REFUND -> " · Rückzahlung (Budget-Abzug)"
                                                    item.type == TransactionType.INCOME -> " · Einnahme"
                                                    else -> " · Ausgabe"
                                                }
                                                val genericSuffix = if (!item.isDuplicate && item.hasGenericMerchantName) {
                                                    " · Rohdaten ansehen"
                                                } else {
                                                    ""
                                                }
                                                Text(
                                                    text = DateUtils.formatDateGerman(item.dateKey) + typeSubtitle + genericSuffix,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = if (!item.isDuplicate && item.type == TransactionType.REFUND) {
                                                        ext.positive
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    }
                                                )
                                                if (!item.isDuplicate && item.linkedFixedItemId != null) {
                                                    Surface(
                                                        shape = RoundedCornerShape(8.dp),
                                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                        ) {
                                                            Icon(
                                                                Icons.Rounded.EventRepeat,
                                                                contentDescription = null,
                                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                modifier = Modifier.size(13.dp)
                                                            )
                                                            Text(
                                                                text = "Fixposten: ${item.linkedFixedItemTitle ?: "Verknüpft"}" +
                                                                    if (item.replacesAutoFixedTxId != null) " · ersetzt Auto-Buchung" else "",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                        }
                                                    }
                                                }
                                                if (!item.isDuplicate && item.type == TransactionType.REFUND && !item.refundTargetYearMonth.isNullOrBlank() && item.refundTargetYearMonth != item.yearMonth) {
                                                    Text(
                                                        text = "Rückzahlung angerechnet in ${DateUtils.formatMonthYearGerman(item.refundTargetYearMonth)}",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = ext.accentText
                                                    )
                                                }
                                                if (item.reconcileTargetTxId != null && item.reconcilePreviousAmountCents != null) {
                                                    Surface(
                                                        shape = RoundedCornerShape(8.dp),
                                                        color = ext.positive.copy(alpha = 0.16f),
                                                        border = BorderStroke(1.dp, ext.positive.copy(alpha = 0.45f))
                                                    ) {
                                                        Text(
                                                            text = "Gleicht manuelle Buchung ab (${CurrencyUtils.formatEuroCompact(item.reconcilePreviousAmountCents)} → ${CurrencyUtils.formatEuro(item.amountCents)})",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = ext.positive,
                                                            fontWeight = FontWeight.Medium,
                                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                        )
                                                    }
                                                }
                                                // Clickable category review / picker button opening ALL categories!
                                                if (!item.isDuplicate && item.type != TransactionType.TRANSFER) {
                                                    val assignedName = item.categoryId?.let { catMap[it]?.name }
                                                    val needsReview = item.needsCategoryReview || assignedName == null
                                                    Surface(
                                                        shape = RoundedCornerShape(8.dp),
                                                        color = if (needsReview) {
                                                            ext.warning.copy(alpha = 0.2f)
                                                        } else {
                                                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                                                        },
                                                        border = if (needsReview) {
                                                            BorderStroke(1.dp, ext.warning.copy(alpha = 0.6f))
                                                        } else null,
                                                        modifier = Modifier
                                                            .clickable { pickingItemForCategory = item }
                                                            .testTag("csv_item_pick_cat_${item.id}")
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Text(
                                                                text = if (needsReview) "Kategorie prüfen" else assignedName,
                                                                style = MaterialTheme.typography.labelMedium,
                                                                color = if (needsReview) ext.warning else MaterialTheme.colorScheme.onPrimaryContainer,
                                                                fontWeight = FontWeight.SemiBold
                                                            )
                                                            Spacer(Modifier.width(4.dp))
                                                            Icon(
                                                                Icons.Rounded.KeyboardArrowDown,
                                                                contentDescription = "Kategorie wählen",
                                                                tint = if (needsReview) ext.warning else MaterialTheme.colorScheme.onPrimaryContainer,
                                                                modifier = Modifier.size(16.dp)
                                                            )
                                                        }
                                                    }
                                                    if (item.type == TransactionType.INCOME) {
                                                        Surface(
                                                            shape = RoundedCornerShape(8.dp),
                                                            color = Color.Transparent,
                                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                                            modifier = Modifier
                                                                .clickable {
                                                                    inspectingForcedType = TransactionType.REFUND
                                                                    inspectingItem = item
                                                                }
                                                                .testTag("csv_item_mark_refund_${item.id}")
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                            ) {
                                                                Icon(
                                                                    Icons.Rounded.Replay,
                                                                    contentDescription = null,
                                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                    modifier = Modifier.size(13.dp)
                                                                )
                                                                Text(
                                                                    text = "Als Rückzahlung markieren",
                                                                    style = MaterialTheme.typography.labelSmall,
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                    fontWeight = FontWeight.Medium
                                                                )
                                                            }
                                                        }
                                                    }
                                                    if (item.webLookupStatus == "FOUND" && item.webLookupHint.isNotBlank()) {
                                                        Text(
                                                            text = "Online erkannt · ${item.webLookupHint}",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = ext.accentText,
                                                            maxLines = 2,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                    } else if (item.webLookupStatus == "SKIPPED") {
                                                        Text(
                                                            text = "Online-Suche übersprungen – bitte Kategorie prüfen",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                }
                                            }
                                            Spacer(Modifier.width(4.dp))
                                            Column(horizontalAlignment = Alignment.End) {
                                                val amountText = when (item.type) {
                                                    TransactionType.INCOME, TransactionType.REFUND ->
                                                        CurrencyUtils.formatEuro(item.amountCents, showPlus = true)
                                                    else ->
                                                        "-${CurrencyUtils.formatEuroCompact(item.amountCents)}"
                                                }
                                                Text(
                                                    text = amountText,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = when (item.type) {
                                                        TransactionType.INCOME, TransactionType.REFUND -> ext.positive
                                                        else -> MaterialTheme.colorScheme.onSurface
                                                    }
                                                )
                                                if (!item.isDuplicate) {
                                                    IconButton(
                                                        onClick = { inspectingItem = item },
                                                        modifier = Modifier
                                                            .minimumInteractiveComponentSize()
                                                            .testTag("csv_item_edit_${item.id}")
                                                    ) {
                                                        Icon(
                                                            Icons.Rounded.Edit,
                                                            contentDescription = "Rohdaten ansehen und Buchung bearbeiten",
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.clickable { rememberRules = !rememberRules }
                            ) {
                                Checkbox(checked = rememberRules, onCheckedChange = { rememberRules = it })
                                Text("Kategorien & Fixposten-Verknüpfungen als Regeln merken", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(onClick = { selectedAccount?.let(onPickCsvFile) }) {
                            Text("Andere Datei")
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onDismiss) { Text("Abbrechen") }
                            val count = preview.items.count { it.isSelectedForImport && !it.isDuplicate }
                            val confirmCount = preview.items.count { it.isDuplicate && it.upgradesLiveTxId != null }
                            Button(
                                onClick = { onCommitImport(preview.items, rememberRules) },
                                enabled = count > 0 || confirmCount > 0,
                                modifier = Modifier.testTag("csv_commit_import_btn")
                            ) {
                                Text(if (count == 0 && confirmCount > 0) "$confirmCount bestätigen" else "$count importieren")
                            }
                    }
                }
            }
        }
    }

    pickingItemForCategory?.let { item ->
        val sameCount = if (item.hasGenericMerchantName) {
            1
        } else {
            preview?.items?.count {
                !it.isDuplicate &&
                    !it.hasGenericMerchantName &&
                    it.merchantName.trim().lowercase() == item.merchantName.trim().lowercase()
            } ?: 1
        }
        val pickerSubtitle = if (sameCount > 1) {
            "Gilt automatisch für alle $sameCount Buchungen von „${item.merchantName}“ in diesem Import"
        } else {
            "${DateUtils.formatDateGerman(item.dateKey)} · ${CurrencyUtils.formatEuro(item.amountCents)}"
        }
        CategoryPickerDialog(
            title = "Kategorie für „${item.merchantName}“",
            subtitle = pickerSubtitle,
            categories = categories,
            selectedCategoryId = item.categoryId,
            onSelect = { catId, _ ->
                onUpdateItemCategory(item.id, catId)
                pickingItemForCategory = null
            },
            onDismiss = { pickingItemForCategory = null }
        )
    }

    inspectingItem?.let { item ->
        val sameGroupCount = preview?.items?.count {
            !it.isDuplicate &&
                it.id != item.id &&
                it.merchantName.trim().lowercase() == item.merchantName.trim().lowercase()
        } ?: 0
        CsvPreviewItemEditDialog(
            item = item,
            accounts = accounts,
            categories = categories,
            existingTransactions = existingTransactions,
            allPreviewItems = preview?.items.orEmpty(),
            fixedItems = fixedItems,
            initialForcedType = inspectingForcedType,
            otherSameGroupCount = sameGroupCount,
            onSave = { merchantName, type, categoryId, applyToSameGroup, linkedRefundTxId, linkedRefundPreviewItemId, refundTargetYearMonth, linkedFixedItemId, transferAccountId ->
                onUpdateItemDetails(
                    item.id,
                    merchantName,
                    type,
                    categoryId,
                    applyToSameGroup,
                    linkedRefundTxId,
                    linkedRefundPreviewItemId,
                    refundTargetYearMonth,
                    linkedFixedItemId,
                    transferAccountId
                )
                inspectingItem = null
                inspectingForcedType = null
            },
            onDismiss = {
                inspectingItem = null
                inspectingForcedType = null
            }
        )
    }
}
