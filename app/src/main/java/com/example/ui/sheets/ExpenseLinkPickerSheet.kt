// ExpenseLinkPickerDialog: searchable list of expenses to link a refund (or an income's costs) to,
// with suggestions first and the rest grouped by month. Opened from the transaction edit,
// CSV preview and mark-as-refund dialogs.

package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.CategoryEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors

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
