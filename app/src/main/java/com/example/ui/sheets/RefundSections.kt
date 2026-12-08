// Reusable refund sections inside other dialogs: month selector, attribution to the purchase month and
// the row showing the linked original expense. Used by TransactionEditDialog, CsvPreviewItemEditDialog
// and MarkAsRefundDialog.

package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.theme.LocalFinanceColors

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
