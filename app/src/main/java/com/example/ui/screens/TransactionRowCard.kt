// One booking row of the Buchungen list (amount, badges, refund / IOU / cost hints, overflow menu).
// Used by TransactionsScreen.kt for pending, regular and transfer bookings.

package com.example.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.KeyboardArrowDown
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
import androidx.compose.ui.platform.testTag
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
    selectedYearMonth: String,
    displayAmountCents: Long,
    categoryName: String?,
    isAnnualBudget: Boolean,
    savingsGoalName: String? = null,
    iconKey: String,
    colorHex: String,
    accountName: String,
    transferAccountName: String?,
    viewedFromReceivingAccount: Boolean = false,
    linkedFixedTitle: String?,
    /** Set for bookings spread over several months (monthly share, or greyed out in a payment month that doesn't count) */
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
    highlighted: Boolean = false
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

                val metaText = buildString {
                    append(DateUtils.formatDateGerman(tx.dateKey))
                    append(" · ")
                    when {
                        tx.isTransferCounterpart -> append("Umbuchung · Eingang auf $accountName")
                        isTransfer -> append("Umbuchung · $accountName → ${transferAccountName ?: "Konto"}")
                        isRefund -> append("Rückzahlung · ${categoryName ?: accountName}")
                        tx.fixedItemId != null -> append("Fixposten${if (!linkedFixedTitle.isNullOrBlank()) ": $linkedFixedTitle" else ""} · ${categoryName ?: accountName}")
                        else -> append("${categoryName ?: "Ohne Kategorie"} · $accountName")
                    }
                }
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val refundSpread = refundShare?.spreadExpense?.let(BookingImpactCalculations::allocationSpread)
                if (isRefund && refundSpread != null) {
                    Text(
                        text = "Verteilt wie die Ausgabe über ${refundSpread.second} Monate (ab ${DateUtils.formatMonthYearGerman(refundSpread.first)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.accentText
                    )
                } else if (isRefund && !tx.refundTargetYearMonth.isNullOrBlank() && tx.refundTargetYearMonth != tx.yearMonth) {
                    val targetLabel = if (selectedYearMonth == tx.refundTargetYearMonth) {
                        "Gebucht am ${DateUtils.formatDateGerman(tx.dateKey)} · hier angerechnet"
                    } else {
                        "Angerechnet in ${DateUtils.formatMonthYearGerman(tx.refundTargetYearMonth)}"
                    }
                    Text(
                        text = targetLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.accentText
                    )
                }

                if (isRefund && linkedExpense != null) {
                    Text(
                        text = "Verknüpft mit ${linkedExpense.merchantName} (${DateUtils.formatDateGerman(linkedExpense.dateKey)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isRefund && (refundShare?.excessCents ?: 0L) > 0L) {
                    Text(
                        text = "Davon ${CurrencyUtils.formatEuro(refundShare!!.excessCents)} mehr als die Ausgabe – zählt als Einnahme",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.positive
                    )
                }
                if (spread?.label != null) {
                    Text(
                        text = spread.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isGreyedOut) MaterialTheme.colorScheme.onSurfaceVariant else ext.accentText,
                        modifier = Modifier.testTag("tx_spread_label_${tx.id}")
                    )
                }
                if (spread?.bookedNote != null) {
                    Text(
                        text = spread.bookedNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (!isRefund && !isIncome && refundedTotalCents > 0L) {
                    Spacer(Modifier.height(3.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.positive.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "−${CurrencyUtils.formatEuro(refundedTotalCents)} erstattet",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.positive,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                if (!isRefund && !isIncome && totalIouCents > 0L) {
                    Spacer(Modifier.height(3.dp))
                    val iouColor = if (openIouCents > 0L) ext.accentText else ext.positive
                    val iouLabel = if (openIouCents > 0L) {
                        "Verliehen: ${CurrencyUtils.formatEuro(openIouCents)} offen"
                    } else {
                        "Verliehen: ${CurrencyUtils.formatEuro(totalIouCents)} zurückbekommen"
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = iouColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = iouLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = iouColor,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }

                if (isIncome && incomeCostCents > 0L) {
                    Text(
                        text = "−${CurrencyUtils.formatEuro(incomeCostCents)} Kosten · netto " +
                            CurrencyUtils.formatEuro((tx.amountCents - incomeCostCents).coerceAtLeast(0L)),
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.accentText
                    )
                }
                if (costOfIncome != null) {
                    Text(
                        text = "Kosten von ${costOfIncome.merchantName} (${DateUtils.formatDateGerman(costOfIncome.dateKey)})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if ((isIncome || isRefund) && !settledIouNames.isNullOrBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = ext.positive.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "Verliehenes Geld zurück: $settledIouNames",
                            style = MaterialTheme.typography.labelSmall,
                            color = ext.positive,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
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
                // Counts 0 in this month, but the row still tells what was paid
                val shownCents = if (isGreyedOut) tx.amountCents else displayAmountCents
                val displayAmount = when {
                    isIncome || isRefund || tx.isTransferCounterpart || viewedFromReceivingAccount ->
                        CurrencyUtils.formatEuro(shownCents, showPlus = true)
                    else -> "-${CurrencyUtils.formatEuro(shownCents)}"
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
                if (spread?.isMonthlyShare == true) {
                    Text(
                        text = "pro Monat",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (spread?.totalNote != null) {
                    Text(
                        text = spread.totalNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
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

/** "Als Rückzahlung markieren" only for money that came in (income or an existing refund). */
internal fun canMarkAsRefund(tx: TransactionEntity): Boolean =
    tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND
