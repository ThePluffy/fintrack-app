// One booking row of the Buchungen list (amount, badges, refund / IOU / cost hints, overflow menu).
// Used by TransactionsScreen.kt for all bookings, also the ones that are not booked yet.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.domain.BookingImpactCalculations
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.FinanceCard
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle

/** Opacity of a row whose booking doesn't count in the selected month. */
private const val GREYED_OUT_ALPHA = 0.6f

@Composable
internal fun TransactionRowCard(
    tx: TransactionEntity,
    /** Month the list shows, null while searching over all months */
    listYearMonth: String?,
    /** What was paid, or only this month's share of a payment from another month (see [rowAmountCents]) */
    displayAmountCents: Long,
    isAnnualBudget: Boolean,
    savingsGoalName: String? = null,
    iconKey: String,
    colorHex: String,
    viewedFromReceivingAccount: Boolean = false,
    /** Set for bookings spread over several months, in the month they were paid */
    spread: SpreadDisplay? = null,
    linkedExpense: TransactionEntity?,
    refundedTotalCents: Long,
    refundShare: BookingImpactCalculations.RefundShare? = null,
    openIouCents: Long = 0L,
    totalIouCents: Long = 0L,
    settledIouNames: String? = null,
    /** Costs linked to this income ("Versand"), deducted from it */
    incomeCostCents: Long = 0L,
    /** The income this expense is a cost of */
    costOfIncome: TransactionEntity? = null,
    onEdit: () -> Unit,
    onOpenCategoryPicker: () -> Unit,
    onMarkAsRefund: () -> Unit,
    onOpenIouSplit: () -> Unit = {},
    highlighted: Boolean = false,
    /** False below a day heading, which already says the date */
    showDate: Boolean = true
) {
    val ext = LocalFinanceColors.current
    var showOverflowMenu by remember { mutableStateOf(false) }
    val isRefund = tx.type == TransactionType.REFUND
    val isIncome = tx.type == TransactionType.INCOME
    val isTransfer = tx.type == TransactionType.TRANSFER
    val isGreyedOut = spread?.isGreyedOut == true

    FinanceCard(
        onClick = onEdit,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        highlighted = highlighted,
        modifier = Modifier.testTag("tx_row_${tx.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (isGreyedOut) GREYED_OUT_ALPHA else 1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                CategoryIconBadge(iconKey = iconKey, colorHex = colorHex, size = 40.dp, iconSize = 20.dp)
                // Fixposten indicator badge!
                if (tx.fixedItemId != null) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(16.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.EventRepeat,
                                contentDescription = "Fixposten",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                // ONLY clean merchant name shown in list (full transfer purpose expandable inside Edit/Detail!)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = tx.merchantName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (!savingsGoalName.isNullOrBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = ext.freeMoney.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "Sparziel: $savingsGoalName",
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.freeMoney,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    } else if (isAnnualBudget) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.tertiaryContainer
                        ) {
                            Text(
                                text = "Jahresbudget",
                                maxLines = 1,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                    }
                    if (isRefund) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Rounded.Replay,
                            contentDescription = "Rückzahlung",
                            tint = ext.positive,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }

                val refundSpread = if (isRefund) {
                    refundShare?.spreadExpense?.let(BookingImpactCalculations::allocationSpread)
                } else null
                val refundSpreadLabel = refundSpread?.let { (start, months) ->
                    "Verteilt wie die Ausgabe über $months Monate (ab ${DateUtils.formatMonthYearGerman(start)})"
                }
                val refundCountsWhenBooked = refundSpread == null ||
                    tx.yearMonth in BookingImpactCalculations.spreadMonths(refundSpread)

                // Only the day and what it was for, links and spreads are symbols: the details are in the edit sheet
                val purposeText = remember(tx) { rowPurposeText(tx) }
                val dateAndPurpose = listOfNotNull(rowDateLabel(tx, listYearMonth).takeIf { showDate }, purposeText)
                    .joinToString(" · ")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically
                ) {
                    if (dateAndPurpose.isNotEmpty()) {
                        Text(
                            text = dateAndPurpose,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isRefund && linkedExpense != null) {
                        RowHint(
                            icon = Icons.Rounded.Link,
                            description = "Verknüpft mit ${linkedExpense.merchantName} (${DateUtils.formatDateGerman(linkedExpense.dateKey)})",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (costOfIncome != null) {
                        RowHint(
                            icon = Icons.Rounded.Link,
                            description = "Kosten von ${costOfIncome.merchantName} (${DateUtils.formatDateGerman(costOfIncome.dateKey)})",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isIncome && incomeCostCents > 0L) {
                        RowHint(
                            icon = Icons.Rounded.Link,
                            description = "−${CurrencyUtils.formatEuro(incomeCostCents)} Kosten · netto " +
                                CurrencyUtils.formatEuro((tx.amountCents - incomeCostCents).coerceAtLeast(0L)),
                            tint = ext.accentText
                        )
                    }
                    if (spread != null && !isGreyedOut) {
                        RowHint(
                            icon = Icons.Rounded.CalendarMonth,
                            description = spread.label,
                            tint = ext.accentText,
                            modifier = Modifier.testTag("tx_spread_hint_${tx.id}")
                        )
                    }
                    if (refundSpreadLabel != null && refundCountsWhenBooked) {
                        RowHint(icon = Icons.Rounded.CalendarMonth, description = refundSpreadLabel, tint = ext.accentText)
                    }
                    if (!isRefund && !isIncome && refundedTotalCents > 0L) {
                        val refunded = "−${CurrencyUtils.formatEuro(refundedTotalCents)}"
                        RowHint(
                            icon = Icons.Rounded.Replay,
                            description = "$refunded erstattet",
                            tint = ext.positive,
                            amount = refunded
                        )
                    }
                    if (!isRefund && !isIncome && totalIouCents > 0L) {
                        val isOpen = openIouCents > 0L
                        val lent = CurrencyUtils.formatEuro(if (isOpen) openIouCents else totalIouCents)
                        RowHint(
                            icon = Icons.Rounded.Groups,
                            description = "Verliehen: $lent ${if (isOpen) "offen" else "zurückbekommen"}",
                            tint = if (isOpen) ext.accentText else ext.positive,
                            amount = lent
                        )
                    }
                    if ((isIncome || isRefund) && !settledIouNames.isNullOrBlank()) {
                        RowHint(
                            icon = Icons.Rounded.Groups,
                            description = "Verliehenes Geld zurück: $settledIouNames",
                            tint = ext.positive
                        )
                    }
                    val excessCents = refundShare?.excessCents ?: 0L
                    if (isRefund && excessCents > 0L) {
                        val excess = CurrencyUtils.formatEuro(excessCents)
                        RowHint(
                            icon = Icons.Rounded.Add,
                            description = "Davon $excess mehr als die Ausgabe – zählt als Einnahme",
                            tint = ext.positive,
                            amount = excess
                        )
                    }
                }

                // Text only where the booking counts in another month, nothing else in the list shows that
                val otherMonthLabel = when {
                    spread != null -> spread.label.takeIf { isGreyedOut }
                    refundSpreadLabel != null -> refundSpreadLabel.takeIf { !refundCountsWhenBooked }
                    isRefund && !tx.refundTargetYearMonth.isNullOrBlank() &&
                        tx.refundTargetYearMonth != tx.yearMonth && tx.refundTargetYearMonth != listYearMonth ->
                        "Angerechnet in ${DateUtils.formatMonthYearGerman(tx.refundTargetYearMonth)}"
                    else -> null
                }
                if (otherMonthLabel != null) {
                    Text(
                        text = otherMonthLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isGreyedOut) MaterialTheme.colorScheme.onSurfaceVariant else ext.accentText,
                        modifier = Modifier.testTag("tx_other_month_label_${tx.id}")
                    )
                }

                if (tx.categoryId == null && !isTransfer) {
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        onClick = onOpenCategoryPicker,
                        shape = RoundedCornerShape(8.dp),
                        color = ext.warning.copy(alpha = 0.18f),
                        modifier = Modifier.testTag("tx_review_category_btn_${tx.id}")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Kategorie prüfen",
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.warning,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Rounded.KeyboardArrowDown,
                                contentDescription = "Kategorie auswählen",
                                tint = ext.warning,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                val displayAmount = when {
                    isIncome || isRefund || tx.isTransferCounterpart || viewedFromReceivingAccount ->
                        CurrencyUtils.formatEuro(displayAmountCents, showPlus = true)
                    else -> "-${CurrencyUtils.formatEuro(displayAmountCents)}"
                }
                val amountColor = when {
                    isGreyedOut -> MaterialTheme.colorScheme.onSurfaceVariant
                    isIncome || isRefund -> ext.positive
                    isTransfer -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.onSurface
                }
                Text(
                    text = displayAmount,
                    style = MoneyAmountStyle,
                    color = amountColor,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Box {
                IconButton(
                    onClick = { showOverflowMenu = true },
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("tx_row_menu_${tx.id}")
                ) {
                    Icon(
                        Icons.Rounded.MoreVert,
                        contentDescription = "Weitere Aktionen für Buchung",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp)
                    )
                }
                DropdownMenu(
                    expanded = showOverflowMenu,
                    onDismissRequest = { showOverflowMenu = false }
                ) {
                    if (tx.type == TransactionType.EXPENSE && !tx.isAutoGeneratedFixed) DropdownMenuItem(
                        text = { Text(if (totalIouCents > 0L) "Verliehenes Geld bearbeiten" else "Bekomme ich zurück (verliehen)") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Groups, contentDescription = null, tint = ext.accentText)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onOpenIouSplit()
                        },
                        modifier = Modifier.testTag("tx_menu_iou_${tx.id}")
                    )
                    // Only money that came in can be a refund: an expense would flip its sign and be counted twice
                    if (canMarkAsRefund(tx)) DropdownMenuItem(
                        text = {
                            Text(if (isRefund) "Rückzahlung anpassen" else "Als Rückzahlung markieren")
                        },
                        leadingIcon = {
                            Icon(Icons.Rounded.Replay, contentDescription = null, tint = ext.positive)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onMarkAsRefund()
                        },
                        modifier = Modifier.testTag("tx_menu_refund_${tx.id}")
                    )
                    if (!isTransfer) DropdownMenuItem(
                        text = { Text("Kategorie ändern") },
                        leadingIcon = {
                            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onOpenCategoryPicker()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Bearbeiten") },
                        leadingIcon = {
                            Icon(Icons.Rounded.Edit, contentDescription = null)
                        },
                        onClick = {
                            showOverflowMenu = false
                            onEdit()
                        }
                    )
                }
            }
        }
    }
}

/** Symbol next to the day, with the [amount] if there is one; screen readers get the full [description]. */
@Composable
private fun RowHint(
    icon: ImageVector,
    description: String,
    tint: Color,
    modifier: Modifier = Modifier,
    amount: String? = null
) {
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(15.dp))
        if (amount != null) {
            Spacer(Modifier.width(3.dp))
            Text(
                text = amount,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
        }
    }
}

/** "Als Rückzahlung markieren" only for money that came in (income or an existing refund). */
internal fun canMarkAsRefund(tx: TransactionEntity): Boolean =
    tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND
