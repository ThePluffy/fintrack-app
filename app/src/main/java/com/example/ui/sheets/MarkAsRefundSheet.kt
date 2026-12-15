// MarkAsRefundDialog: marks an existing booking as a refund (category, linked expense, month it counts in).
// Opened from TransactionsScreen.

package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import com.example.data.model.CategoryEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.IouMatcher
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors

@Composable
fun MarkAsRefundDialog(
    transaction: TransactionEntity,
    allTransactions: List<TransactionEntity>,
    categories: List<CategoryEntity>,
    iouShares: List<IouShareEntity> = emptyList(),
    onConfirm: (categoryId: Long?, linkedRefundTxId: Long?, refundTargetYearMonth: String?, repaidShareId: Long?) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalFinanceColors.current
    val expenseCategories = remember(categories) {
        categories.filter { !it.isIncome }.ifEmpty { categories }
    }
    val candidates = remember(allTransactions, transaction) {
        buildExpenseLinkCandidates(
            existingTransactions = allTransactions,
            excludeTxId = transaction.id,
            hintMerchant = transaction.merchantName,
            hintAmountCents = transaction.amountCents,
            referenceDateKey = transaction.dateKey
        )
    }

    var selectedCategoryId by remember(transaction.id) {
        val existingCat = categories.firstOrNull { it.id == transaction.categoryId }
        val initial = if (existingCat != null && !existingCat.isIncome) {
            existingCat.id
        } else {
            candidates.firstOrNull { it.merchantName.equals(transaction.merchantName, ignoreCase = true) }?.categoryId
                ?: expenseCategories.firstOrNull()?.id
        }
        mutableStateOf(initial)
    }
    var linkedRefundTxId by remember(transaction.id) { mutableStateOf(transaction.linkedRefundTxId) }
    var refundTargetYearMonth by remember(transaction.id) { mutableStateOf(transaction.refundTargetYearMonth) }
    // True while the month was only taken over from the linked expense (it then follows a changed link)
    var refundTargetAutoSet by remember(transaction.id) { mutableStateOf(false) }
    val lentMoneyOptions = remember(iouShares, allTransactions, transaction.id) {
        IouMatcher.lentMoneyOptions(iouShares, allTransactions, transaction.id)
    }
    var repaidShareId by remember(transaction.id) { mutableStateOf(repaidShareIdOf(transaction.id, iouShares)) }
    var showCategoryPicker by remember { mutableStateOf(false) }
    var showExpensePicker by remember { mutableStateOf(false) }

    val selectedCat = remember(categories, selectedCategoryId) {
        categories.firstOrNull { it.id == selectedCategoryId }
    }
    val linkedCandidate = remember(candidates, linkedRefundTxId) {
        linkedRefundTxId?.let { id -> candidates.firstOrNull { it.txId == id } }
    }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("mark_as_refund_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Replay,
                            contentDescription = null,
                            tint = ext.positive,
                            modifier = Modifier.size(22.dp)
                        )
                        Text(
                            text = if (transaction.type == TransactionType.REFUND) "Rückzahlung anpassen" else "Als Rückzahlung markieren",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = "${transaction.merchantName} · ${DateUtils.formatDateGerman(transaction.dateKey)} · +${CurrencyUtils.formatEuro(transaction.amountCents)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Die Rückzahlung wird vom gewählten Ausgaben-Budget abgezogen statt als Einnahme gewertet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    LentMoneyRepaymentSection(
                        options = lentMoneyOptions,
                        selectedShareId = repaidShareId,
                        repaymentCents = transaction.amountCents,
                        onSelect = { option ->
                            repaidShareId = option?.shareId
                            if (option != null) {
                                linkedRefundTxId = option.expenseTx.id
                                option.expenseTx.categoryId?.let { selectedCategoryId = it }
                                refundTargetAfterLinkChange(
                                    refundTargetYearMonth,
                                    refundTargetAutoSet,
                                    candidates.firstOrNull { it.txId == option.expenseTx.id },
                                    transaction.yearMonth
                                ).let { (month, auto) -> refundTargetYearMonth = month; refundTargetAutoSet = auto }
                            }
                        }
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Ausgaben-Kategorie", style = MaterialTheme.typography.labelLarge)
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(
                                1.dp,
                                if (selectedCat == null) ext.warning.copy(alpha = 0.7f) else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showCategoryPicker = true }
                                .testTag("mark_refund_category_btn")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (selectedCat != null) {
                                    CategoryIconBadge(
                                        iconKey = selectedCat.iconKey,
                                        colorHex = selectedCat.colorHex,
                                        size = 30.dp,
                                        iconSize = 16.dp
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = selectedCat.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Text(
                                        text = "Ausgaben-Kategorie wählen",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = ext.warning,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Icon(
                                    Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = "Kategorie ändern",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    ExpenseLinkSelectorRow(
                        linkedCandidate = linkedCandidate,
                        onOpenPicker = { showExpensePicker = true },
                        onClear = {
                            linkedRefundTxId = null
                            repaidShareId = null
                            refundTargetAfterLinkChange(refundTargetYearMonth, refundTargetAutoSet, null, transaction.yearMonth)
                                .let { (month, auto) -> refundTargetYearMonth = month; refundTargetAutoSet = auto }
                        }
                    )

                    RefundAttributionSection(
                        bookingYearMonth = transaction.yearMonth,
                        linkedCandidate = linkedCandidate,
                        selectedTargetYearMonth = refundTargetYearMonth,
                        onSelectTargetYearMonth = {
                            refundTargetYearMonth = it
                            refundTargetAutoSet = false
                        }
                    )
                    Spacer(Modifier.height(28.dp))
                }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        onConfirm(selectedCategoryId, linkedRefundTxId, refundTargetYearMonth, repaidShareId)
                    },
                    modifier = Modifier.testTag("mark_refund_confirm_btn")
                ) {
                    Text("Als Rückzahlung speichern")
                }
            }
        }
    }

    if (showCategoryPicker) {
        CategoryPickerDialog(
            title = "Kategorie wählen",
            subtitle = "Welcher Kategorie soll die Rückzahlung gutgeschrieben werden?",
            categories = categories,
            selectedCategoryId = selectedCategoryId,
            onSelect = { catId, _ ->
                selectedCategoryId = catId
                showCategoryPicker = false
            },
            onDismiss = { showCategoryPicker = false }
        )
    }

    if (showExpensePicker) {
        ExpenseLinkPickerDialog(
            candidates = candidates,
            categories = categories,
            selectedTxId = linkedRefundTxId,
            selectedPreviewItemId = null,
            referenceYearMonth = transaction.yearMonth,
            onSelect = { cand ->
                linkedRefundTxId = cand?.txId
                repaidShareId = repaidShareAfterLinkChange(repaidShareId, cand?.txId, lentMoneyOptions)
                if (cand != null) {
                    if (cand.categoryId != null) {
                        selectedCategoryId = cand.categoryId
                    }
                }
                refundTargetAfterLinkChange(refundTargetYearMonth, refundTargetAutoSet, cand, transaction.yearMonth)
                    .let { (month, auto) -> refundTargetYearMonth = month; refundTargetAutoSet = auto }
                showExpensePicker = false
            },
            onDismiss = { showExpensePicker = false }
        )
    }
}
