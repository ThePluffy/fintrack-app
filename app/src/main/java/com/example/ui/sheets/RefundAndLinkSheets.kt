package com.example.ui.sheets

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.FinanceCalculator
import com.example.domain.ImportPreviewItem
import com.example.domain.OpenIouItem
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors
import kotlin.math.abs

/**
 * Month a refund counts in after its linked expense changed (picked, switched or removed): a month taken over
 * automatically from the previous expense follows the new one, a month the user picked stays.
 * Returns the month and whether it was set automatically.
 */
internal fun refundTargetAfterLinkChange(
    current: String?,
    autoSet: Boolean,
    candidate: ExpenseLinkCandidate?,
    bookingYearMonth: String
): Pair<String?, Boolean> {
    if (current != null && !autoSet) return current to false
    val next = candidate?.takeIf { it.spread == null && it.yearMonth != bookingYearMonth }?.yearMonth
    return next to (next != null)
}

data class ExpenseLinkCandidate(
    val key: String,
    val txId: Long? = null,
    val previewItemId: String? = null,
    val merchantName: String,
    val amountCents: Long,
    val yearMonth: String,
    val dateKey: Int,
    val categoryId: Long?,
    val isFromCsvPreview: Boolean = false,
    /** Sum of other refunds already linked to this expense */
    val alreadyRefundedCents: Long = 0L,
    /** Relevance for the refund being linked (higher = better match) */
    val score: Int = 0,
    /** Days from the expense to the refund (positive = expense before refund), null without reference date */
    val daysBeforeRefund: Int? = null,
    val allocationMode: String = ExpenseAllocationMode.SINGLE_MONTH,
    val spreadStartYearMonth: String = "",
    val spreadMonthsCount: Int = 1
) {
    val isFullyRefunded: Boolean get() = amountCents > 0L && alreadyRefundedCents >= amountCents

    /** (first month, count) when the expense is spread over several months */
    val spread: Pair<String, Int>?
        get() = when (allocationMode) {
            ExpenseAllocationMode.ANNUAL_SPREAD -> spreadStartYearMonth.ifBlank { yearMonth } to 12
            ExpenseAllocationMode.CUSTOM_RANGE -> spreadStartYearMonth.ifBlank { yearMonth } to spreadMonthsCount.coerceIn(1, 60)
            else -> null
        }
}

/**
 * All expenses a refund can be linked to, best matches first. The booking date of the refund
 * ([referenceDateKey]) weighs most: expenses of the same month or shortly before come first – otherwise
 * a same-month purchase drowned among hundreds of older bookings with a similar amount or merchant.
 */
fun buildExpenseLinkCandidates(
    existingTransactions: List<TransactionEntity>,
    previewItems: List<ImportPreviewItem> = emptyList(),
    excludeTxId: Long? = null,
    excludePreviewItemId: String? = null,
    hintMerchant: String = "",
    hintAmountCents: Long = 0L,
    referenceDateKey: Int? = null
): List<ExpenseLinkCandidate> {
    val refundedByExpenseId = existingTransactions
        .filter {
            it.type == TransactionType.REFUND &&
                !it.isHidden &&
                it.linkedRefundTxId != null &&
                it.id != excludeTxId
        }
        .groupBy { it.linkedRefundTxId!! }
        .mapValues { (_, refunds) -> refunds.sumOf { it.amountCents } }

    val dbCandidates = existingTransactions
        .filter {
            it.type == TransactionType.EXPENSE &&
                !it.isAutoGeneratedFixed &&
                !it.isHidden &&
                it.id != excludeTxId
        }
        .map { tx ->
            ExpenseLinkCandidate(
                key = "tx_${tx.id}",
                txId = tx.id,
                merchantName = tx.merchantName,
                amountCents = tx.amountCents,
                yearMonth = tx.yearMonth,
                dateKey = tx.dateKey,
                categoryId = tx.categoryId,
                isFromCsvPreview = false,
                alreadyRefundedCents = refundedByExpenseId[tx.id] ?: 0L,
                allocationMode = tx.allocationMode,
                spreadStartYearMonth = tx.spreadStartYearMonth,
                spreadMonthsCount = tx.spreadMonthsCount
            )
        }

    val csvCandidates = previewItems
        .filter {
            !it.isDuplicate &&
                it.type == TransactionType.EXPENSE &&
                it.id != excludePreviewItemId
        }
        .map { item ->
            ExpenseLinkCandidate(
                key = "csv_${item.id}",
                previewItemId = item.id,
                merchantName = item.merchantName,
                amountCents = item.amountCents,
                yearMonth = item.yearMonth,
                dateKey = item.dateKey,
                categoryId = item.categoryId,
                isFromCsvPreview = true
            )
        }

    val mLower = hintMerchant.trim().lowercase()
    val refYearMonth = referenceDateKey?.let { DateUtils.formatYearMonthKey(it / 10000, (it / 100) % 100) }
    return (dbCandidates + csvCandidates)
        .map { cand ->
            val cLower = cand.merchantName.trim().lowercase()
            var score = when {
                mLower.isNotBlank() && cLower == mLower -> 35
                mLower.length >= 3 && cLower.isNotBlank() && (cLower.contains(mLower) || mLower.contains(cLower)) -> 20
                else -> 0
            }
            if (hintAmountCents > 0L && cand.amountCents == hintAmountCents) score += 25
            else if (hintAmountCents > 0L && cand.amountCents >= hintAmountCents) score += 3
            val daysBefore = referenceDateKey?.let { DateUtils.daysBetweenDateKeys(cand.dateKey, it) }
            if (daysBefore != null) {
                score += when {
                    cand.yearMonth == refYearMonth -> 50
                    daysBefore in 0..31 -> 20
                    daysBefore in 0..92 -> 10
                    else -> 0
                }
                // A refund practically never comes before its purchase
                if (daysBefore < -3) score -= 30
            }
            if (cand.isFullyRefunded) score -= 15
            cand.copy(score = score, daysBeforeRefund = daysBefore)
        }
        .sortedWith(
            compareByDescending<ExpenseLinkCandidate> { it.score }
                .thenBy { it.daysBeforeRefund?.let(::abs) ?: 0 }
                .thenByDescending { it.dateKey }
        )
}

/**
 * Expenses that can be linked as costs of an income ("Versand für Verkauf"): variable, visible expenses not already a
 * cost of another income, close to the income's date first (before or after it). [linkedIds] (already chosen) and
 * expenses that no longer fit into [remainingCents] are left out.
 */
fun buildIncomeCostCandidates(
    existingTransactions: List<TransactionEntity>,
    incomeTxId: Long?,
    referenceDateKey: Int,
    linkedIds: Set<Long>,
    remainingCents: Long
): List<ExpenseLinkCandidate> {
    val eligible = existingTransactions
        .filter {
            FinanceCalculator.canBeIncomeCost(it) &&
                it.id !in linkedIds &&
                (it.costOfIncomeTxId == null || it.costOfIncomeTxId == incomeTxId) &&
                it.amountCents <= remainingCents
        }
    val eligibleIds = eligible.map { it.id }.toSet()
    return buildExpenseLinkCandidates(existingTransactions = eligible, referenceDateKey = referenceDateKey)
        .filter { it.txId in eligibleIds }
        .map { cand ->
            val days = cand.daysBeforeRefund?.let(::abs)
            val score = when {
                days == null -> 0
                days <= 14 -> 50
                days <= 45 -> 20
                else -> 0
            }
            cand.copy(score = score, alreadyRefundedCents = 0L)
        }
        .sortedWith(
            compareByDescending<ExpenseLinkCandidate> { it.score }
                .thenBy { it.daysBeforeRefund?.let(::abs) ?: Int.MAX_VALUE }
                .thenByDescending { it.dateKey }
        )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RefundMonthSelectorSection(
    bookingYearMonth: String,
    linkedExpenseYearMonth: String?,
    selectedTargetYearMonth: String?,
    onSelectTargetYearMonth: (String?) -> Unit
) {
    val ext = LocalFinanceColors.current
    val effectiveYm = selectedTargetYearMonth?.takeIf { it.isNotBlank() } ?: bookingYearMonth
    val prevMonth = remember(bookingYearMonth) { DateUtils.addMonths(bookingYearMonth, -1) }
    val showLinkedChip = !linkedExpenseYearMonth.isNullOrBlank() && linkedExpenseYearMonth != bookingYearMonth
    val showPrevChip = prevMonth != linkedExpenseYearMonth

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceDropdown(
            label = "Rückzahlung anrechnen in",
            options = buildList {
                add(
                    DropdownOption(
                        bookingYearMonth,
                        "Rückzahlungsmonat (${DateUtils.formatMonthYearGerman(bookingYearMonth)})",
                        "refund_month_booking_chip"
                    )
                )
                if (showLinkedChip && linkedExpenseYearMonth != null) {
                    add(
                        DropdownOption(
                            linkedExpenseYearMonth,
                            "Kaufmonat (${DateUtils.formatMonthYearGerman(linkedExpenseYearMonth)})",
                            "refund_month_purchase_chip"
                        )
                    )
                }
                if (showPrevChip) {
                    add(DropdownOption(prevMonth, "Vormonat (${DateUtils.formatMonthYearGerman(prevMonth)})", "refund_month_prev_chip"))
                }
            },
            selected = effectiveYm,
            onSelect = { ym -> onSelectTargetYearMonth(ym.takeIf { it != bookingYearMonth }) },
            fieldTestTag = "refund_month_dropdown"
        )

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                IconButton(
                    onClick = {
                        val next = DateUtils.addMonths(effectiveYm, -1)
                        onSelectTargetYearMonth(if (next == bookingYearMonth) null else next)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("refund_month_step_prev")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "Einen Monat früher anrechnen"
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = DateUtils.formatMonthYearGerman(effectiveYm),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (effectiveYm != bookingYearMonth) ext.accentText else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (effectiveYm == bookingYearMonth) {
                            "Wird im Buchungsmonat verrechnet"
                        } else {
                            "Verrechnet in ${DateUtils.formatMonthYearGerman(effectiveYm)} (Kontostand bleibt am Buchungstag)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = {
                        val next = DateUtils.addMonths(effectiveYm, 1)
                        onSelectTargetYearMonth(if (next == bookingYearMonth) null else next)
                    },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("refund_month_step_next")
                ) {
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Einen Monat später anrechnen"
                    )
                }
            }
        }
    }
}

/**
 * Month attribution of a refund: a refund of a purchase spread over several months follows that spread,
 * otherwise the user picks the month (booking month, purchase month, ...).
 */
@Composable
fun RefundAttributionSection(
    bookingYearMonth: String,
    linkedCandidate: ExpenseLinkCandidate?,
    selectedTargetYearMonth: String?,
    onSelectTargetYearMonth: (String?) -> Unit
) {
    val spread = linkedCandidate?.spread
    if (spread != null) {
        val lastYm = DateUtils.addMonths(spread.first, spread.second - 1)
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("refund_spread_hint")
        ) {
            Text(
                text = "Wird wie die Ausgabe über ${spread.second} Monate verteilt " +
                    "(${DateUtils.formatMonthYearGerman(spread.first)} – ${DateUtils.formatMonthYearGerman(lastYm)}). " +
                    "Der Kontostand ändert sich am Buchungstag.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
    } else {
        RefundMonthSelectorSection(
            bookingYearMonth = bookingYearMonth,
            linkedExpenseYearMonth = linkedCandidate?.yearMonth,
            selectedTargetYearMonth = selectedTargetYearMonth,
            onSelectTargetYearMonth = onSelectTargetYearMonth
        )
    }
}

@Composable
fun ExpenseLinkSelectorRow(
    linkedCandidate: ExpenseLinkCandidate?,
    onOpenPicker: () -> Unit,
    onClear: () -> Unit
) {
    val ext = LocalFinanceColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Original-Ausgabe verknüpfen (optional)",
            style = MaterialTheme.typography.labelLarge
        )
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(
                1.dp,
                if (linkedCandidate != null) ext.positive.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
            ),
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenPicker)
                .testTag("refund_link_expense_btn")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Link,
                    contentDescription = null,
                    tint = if (linkedCandidate != null) ext.positive else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    if (linkedCandidate != null) {
                        Text(
                            text = linkedCandidate.merchantName,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${DateUtils.formatDateGerman(linkedCandidate.dateKey)} · -${CurrencyUtils.formatEuro(linkedCandidate.amountCents)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "Ausgabe auswählen (übernimmt Kategorie & Kaufmonat)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (linkedCandidate != null) {
                    IconButton(
                        onClick = onClear,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("refund_link_expense_clear_btn")
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = "Verknüpfung entfernen",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                } else {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Original-Ausgabe wählen",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private const val SUGGESTION_COUNT = 5

@Composable
fun ExpenseLinkPickerDialog(
    candidates: List<ExpenseLinkCandidate>,
    categories: List<CategoryEntity>,
    selectedTxId: Long?,
    selectedPreviewItemId: String?,
    onSelect: (ExpenseLinkCandidate?) -> Unit,
    onDismiss: () -> Unit,
    referenceYearMonth: String? = null,
    title: String = "Original-Ausgabe verknüpfen",
    subtitle: String = "Optional: Wähle die ursprüngliche Ausgabe – Kategorie und Kaufmonat werden automatisch vorgeschlagen.",
    /** Label of the "no link" entry; null leaves it out. */
    noneLabel: String? = "Keine Verknüpfung (nur über Kategorie verrechnen)"
) {
    val ext = LocalFinanceColors.current
    var search by remember { mutableStateOf("") }
    var onlyReferenceMonth by remember { mutableStateOf(false) }
    val catMap = remember(categories) { categories.associateBy { it.id } }

    val q = search.trim().lowercase()
    val searchResults = remember(candidates, q, catMap) {
        if (q.isEmpty()) emptyList()
        else candidates.filter { cand ->
            cand.merchantName.lowercase().contains(q) ||
                DateUtils.formatDateGerman(cand.dateKey).contains(q) ||
                CurrencyUtils.centsToEditText(cand.amountCents).startsWith(q) ||
                (catMap[cand.categoryId]?.name?.lowercase()?.contains(q) == true)
        }
    }
    val suggestions = remember(candidates) { candidates.take(SUGGESTION_COUNT) }
    // Chronological month sections, the month of the refund first
    val monthGroups = remember(candidates, referenceYearMonth, onlyReferenceMonth) {
        val source = if (onlyReferenceMonth && referenceYearMonth != null) {
            candidates.filter { it.yearMonth == referenceYearMonth }
        } else candidates
        source
            .sortedByDescending { it.dateKey }
            .groupBy { it.yearMonth }
            .toList()
            .sortedWith(
                compareByDescending<Pair<String, List<ExpenseLinkCandidate>>> { it.first == referenceYearMonth }
                    .thenByDescending { it.first }
            )
    }

    @Composable
    fun CandidateRow(cand: ExpenseLinkCandidate, tag: String) {
        val isSelected = (cand.txId != null && cand.txId == selectedTxId) ||
            (cand.previewItemId != null && cand.previewItemId == selectedPreviewItemId)
        ExpenseCandidateRow(
            cand = cand,
            category = catMap[cand.categoryId],
            isSelected = isSelected,
            onClick = { onSelect(cand) },
            modifier = Modifier.testTag(tag)
        )
    }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("expense_link_picker_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    placeholder = { Text("Händler, Datum, Betrag oder Kategorie…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("expense_link_search_input")
                )
                if (referenceYearMonth != null && q.isEmpty()) {
                    FilterChip(
                        selected = onlyReferenceMonth,
                        onClick = { onlyReferenceMonth = !onlyReferenceMonth },
                        label = { Text("Nur ${DateUtils.formatMonthYearGerman(referenceYearMonth)}") },
                        modifier = Modifier.testTag("expense_link_only_month_chip")
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 420.dp)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (noneLabel != null) item(key = "none") {
                    val isNoneSelected = selectedTxId == null && selectedPreviewItemId == null
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isNoneSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(null) }
                            .testTag("expense_link_none_option")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.LinkOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = noneLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            if (isNoneSelected) {
                                Icon(Icons.Rounded.Check, contentDescription = "Ausgewählt", tint = ext.accentText)
                            }
                        }
                    }
                }

                when {
                    q.isNotEmpty() && searchResults.isEmpty() -> item(key = "empty") { EmptyCandidatesText() }
                    q.isNotEmpty() -> items(searchResults, key = { "search_${it.key}" }) { cand ->
                        CandidateRow(cand, "expense_link_option_${cand.key}")
                    }
                    candidates.isEmpty() -> item(key = "empty") { EmptyCandidatesText() }
                    else -> {
                        if (!onlyReferenceMonth && suggestions.isNotEmpty()) {
                            item(key = "header_suggestions") { CandidateSectionHeader("Vorschläge") }
                            items(suggestions, key = { "sug_${it.key}" }) { cand ->
                                CandidateRow(cand, "expense_link_option_${cand.key}")
                            }
                        }
                        if (monthGroups.isEmpty()) {
                            item(key = "empty_month") { EmptyCandidatesText() }
                        }
                        monthGroups.forEach { (ym, monthCands) ->
                            item(key = "header_$ym") {
                                CandidateSectionHeader(DateUtils.formatMonthYearGerman(ym))
                            }
                            items(monthCands, key = { "month_${it.key}" }) { cand ->
                                CandidateRow(cand, "expense_link_month_option_${cand.key}")
                            }
                        }
                    }
                }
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
        }
    }
}

@Composable
private fun CandidateSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun EmptyCandidatesText() {
    Text(
        text = "Keine passende Ausgabe gefunden.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp)
    )
}

@Composable
private fun ExpenseCandidateRow(
    cand: ExpenseLinkCandidate,
    category: CategoryEntity?,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val ext = LocalFinanceColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        },
        border = if (isSelected) BorderStroke(1.dp, ext.accentText) else null,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryIconBadge(
                iconKey = category?.iconKey ?: "shopping_bag",
                colorHex = category?.colorHex ?: "#857AF5",
                size = 34.dp,
                iconSize = 18.dp
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = cand.merchantName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (cand.isFromCsvPreview) {
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = "CSV",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "${DateUtils.formatDateGerman(cand.dateKey)} · ${category?.name ?: "Ohne Kategorie"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (cand.alreadyRefundedCents > 0L) {
                    Text(
                        text = if (cand.isFullyRefunded) {
                            "Bereits vollständig erstattet"
                        } else {
                            "Bereits ${CurrencyUtils.formatEuro(cand.alreadyRefundedCents)} erstattet"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.positive,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = "-${CurrencyUtils.formatEuro(cand.amountCents)}",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold
            )
            if (isSelected) {
                Spacer(Modifier.width(6.dp))
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = "Ausgewählt",
                    tint = ext.accentText,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
fun MarkAsRefundDialog(
    transaction: TransactionEntity,
    allTransactions: List<TransactionEntity>,
    categories: List<CategoryEntity>,
    onConfirm: (categoryId: Long?, linkedRefundTxId: Long?, refundTargetYearMonth: String?) -> Unit,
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
                        onConfirm(selectedCategoryId, linkedRefundTxId, refundTargetYearMonth)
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

data class IouShareInput(
    val id: Long = 0L,
    val personName: String,
    val amountCents: Long,
    val isSettled: Boolean = false,
    val settledByTransactionId: Long? = null,
    val settledAt: Long = 0L
)

private data class EditableIouRow(
    val id: Long = 0L,
    val personName: String = "",
    val amountText: String = "",
    val isSettled: Boolean = false,
    val settledByTransactionId: Long? = null,
    val settledAt: Long = 0L
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IouSplitDialog(
    transaction: TransactionEntity,
    existingShares: List<IouShareEntity>,
    onSaveShares: (List<IouShareInput>) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalFinanceColors.current
    val rows = remember(transaction.id, existingShares) {
        val initial = if (existingShares.isNotEmpty()) {
            existingShares.map { s ->
                EditableIouRow(
                    id = s.id,
                    personName = s.personName,
                    amountText = CurrencyUtils.centsToEditText(s.amountCents),
                    isSettled = s.isSettled,
                    settledByTransactionId = s.settledByTransactionId,
                    settledAt = s.settledAt
                )
            }
        } else {
            val half = (transaction.amountCents / 2L).coerceAtLeast(0L)
            listOf(
                EditableIouRow(
                    personName = "",
                    amountText = if (half > 0L) CurrencyUtils.centsToEditText(half) else ""
                )
            )
        }
        mutableStateListOf<EditableIouRow>().apply { addAll(initial) }
    }
    var showValidationError by remember { mutableStateOf(false) }

    val parsedRows = rows.map { row ->
        val cents = CurrencyUtils.parseEuroInputToCents(row.amountText) ?: 0L
        row to cents
    }
    val totalFrontedCents = parsedRows.sumOf { it.second }
    val ownShareCents = transaction.amountCents - totalFrontedCents
    val exceedsTotal = totalFrontedCents > transaction.amountCents
    val hasIncompleteRow = parsedRows.any { (r, cents) -> r.personName.trim().isBlank() || cents <= 0L }

    fun applyQuickSplit(otherPeopleCount: Int, eachShareCents: Long) {
        val settledRows = rows.filter { it.isSettled }
        val unsettledNames = rows.filter { !it.isSettled }.map { it.personName }
        rows.clear()
        rows.addAll(settledRows)
        val settledSum = settledRows.sumOf { CurrencyUtils.parseEuroInputToCents(it.amountText) ?: 0L }
        val remainingPool = (transaction.amountCents - settledSum).coerceAtLeast(0L)
        if (otherPeopleCount <= 0 || remainingPool <= 0L) return
        val cappedEach = eachShareCents.coerceAtMost(remainingPool / otherPeopleCount).coerceAtLeast(1L)
        for (idx in 0 until otherPeopleCount) {
            rows.add(
                EditableIouRow(
                    personName = unsettledNames.getOrNull(idx).orEmpty(),
                    amountText = CurrencyUtils.centsToEditText(cappedEach)
                )
            )
        }
    }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("iou_split_dialog")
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
                        Icons.Rounded.Groups,
                        contentDescription = null,
                        tint = ext.accentText,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "Auslage / Kosten teilen",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "${transaction.merchantName} · ${DateUtils.formatDateGerman(transaction.dateKey)} · Gesamt: -${CurrencyUtils.formatEuro(transaction.amountCents)}",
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
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Ausgelegte Anteile zählen sofort nicht zu deinem eigenen Budget. Dein realer Kontostand stimmt trotzdem auf den Cent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Text("Schnell aufteilen", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = { applyQuickSplit(1, transaction.amountCents / 2L) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("iou_quick_split_2")
                    ) { Text(": 2") }
                    OutlinedButton(
                        onClick = { applyQuickSplit(2, transaction.amountCents / 3L) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("iou_quick_split_3")
                    ) { Text(": 3") }
                    OutlinedButton(
                        onClick = { applyQuickSplit(3, transaction.amountCents / 4L) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("iou_quick_split_4")
                    ) { Text(": 4") }
                    OutlinedButton(
                        onClick = { applyQuickSplit(1, transaction.amountCents) },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("iou_quick_split_full")
                    ) { Text("100 % Auslage") }
                }

                rows.forEachIndexed { index, row ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = row.personName,
                                onValueChange = { rows[index] = row.copy(personName = it) },
                                label = { Text(if (row.isSettled) "Person (erledigt)" else "Person ${index + 1}") },
                                placeholder = { Text("z. B. Max") },
                                enabled = !row.isSettled,
                                isError = showValidationError && row.personName.trim().isBlank(),
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1.25f)
                                    .testTag("iou_person_name_$index")
                            )
                            OutlinedTextField(
                                value = row.amountText,
                                onValueChange = { rows[index] = row.copy(amountText = it) },
                                label = { Text("Anteil (€)") },
                                enabled = !row.isSettled,
                                isError = showValidationError && (CurrencyUtils.parseEuroInputToCents(row.amountText) ?: 0L) <= 0L,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier
                                    .weight(0.95f)
                                    .testTag("iou_person_amount_$index")
                            )
                            if (rows.size > 1 || row.isSettled) {
                                IconButton(
                                    onClick = { rows.removeAt(index) },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Person entfernen",
                                        tint = ext.negative
                                    )
                                }
                            }
                        }
                    }
                }

                TextButton(
                    onClick = { rows.add(EditableIouRow()) },
                    modifier = Modifier.testTag("iou_add_person_btn")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Weitere Person hinzufügen")
                }

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (exceedsTotal) ext.negative.copy(alpha = 0.14f) else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Ausgelegt gesamt: ${CurrencyUtils.formatEuro(totalFrontedCents)}",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (exceedsTotal) ext.negative else ext.accentText
                        )
                        Text(
                            text = if (exceedsTotal) {
                                "Ausgelegter Betrag darf die Gesamtausgabe (${CurrencyUtils.formatEuro(transaction.amountCents)}) nicht übersteigen."
                            } else {
                                "Dein Eigenanteil fürs Budget: ${CurrencyUtils.formatEuro(ownShareCents.coerceAtLeast(0L))}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (exceedsTotal) ext.negative else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (existingShares.isNotEmpty()) {
                    TextButton(
                        onClick = { onSaveShares(emptyList()) },
                        colors = ButtonDefaults.textButtonColors(contentColor = ext.negative),
                        modifier = Modifier.testTag("iou_clear_all_btn")
                    ) {
                        Text("Auslage löschen")
                    }
                } else {
                    Spacer(Modifier.width(1.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Button(
                        enabled = !exceedsTotal,
                        onClick = {
                            if (hasIncompleteRow || exceedsTotal) {
                                showValidationError = true
                            } else {
                                onSaveShares(
                                    parsedRows.map { (r, cents) ->
                                        IouShareInput(
                                            id = r.id,
                                            personName = r.personName.trim(),
                                            amountCents = cents,
                                            isSettled = r.isSettled,
                                            settledByTransactionId = r.settledByTransactionId,
                                            settledAt = r.settledAt
                                        )
                                    }
                                )
                            }
                        },
                        modifier = Modifier.testTag("iou_save_btn")
                    ) {
                        Text("Speichern")
                    }
                }
            }
        }
    }
}

@Composable
fun IouSettleDialog(
    openItem: OpenIouItem,
    candidateIncomes: List<TransactionEntity>,
    hasCashAccount: Boolean,
    onSettleDirect: (creditCashAccount: Boolean) -> Unit,
    onSettleWithIncome: (TransactionEntity) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalFinanceColors.current
    var creditCash by remember { mutableStateOf(false) }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("iou_settle_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "Auslage abhaken",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${openItem.share.personName} · ${CurrencyUtils.formatEuro(openItem.share.amountCents)} für ${openItem.expenseTx.merchantName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (candidateIncomes.isNotEmpty()) {
                    Text(
                        text = "Mit eingegangener Zahlung verknüpfen (erhöht Kontostand, zählt nicht als Einnahme):",
                        style = MaterialTheme.typography.labelLarge
                    )
                    candidateIncomes.take(12).forEach { inc ->
                        val isSuggested = openItem.suggestedRepaymentTx?.id == inc.id
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSuggested) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            },
                            border = if (isSuggested) BorderStroke(1.dp, ext.accentText) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSettleWithIncome(inc) }
                                .testTag("iou_settle_income_${inc.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = inc.merchantName,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (isSuggested) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = ext.positive.copy(alpha = 0.18f)
                                            ) {
                                                Text(
                                                    text = "Vorschlag",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = ext.positive,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = DateUtils.formatDateGerman(inc.dateKey),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = "+${CurrencyUtils.formatEuro(inc.amountCents)}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ext.positive,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }

                Text(
                    text = "Oder direkt als erledigt markieren (z. B. bar erhalten oder gegenseitig verrechnet):",
                    style = MaterialTheme.typography.labelLarge
                )
                if (hasCashAccount) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.clickable { creditCash = !creditCash }
                    ) {
                        Checkbox(checked = creditCash, onCheckedChange = { creditCash = it })
                        Text(
                            text = "${CurrencyUtils.formatEuro(openItem.share.amountCents)} auf Bargeld-Konto gutschreiben",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Button(
                    onClick = { onSettleDirect(creditCash && hasCashAccount) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("iou_settle_direct_btn")
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Direkt als erledigt markieren")
                }
                Spacer(Modifier.height(8.dp))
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
        }
    }
}
