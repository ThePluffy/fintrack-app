// Sections of the Buchungen list besides the booking rows: the quiet line at the end that hides what was not booked
// in the month, the day and category headings and the empty-state card. Used by TransactionsScreen.kt.

package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.TransactionEntity
import com.example.domain.CurrencyUtils
import com.example.ui.components.FinanceCard
import com.example.ui.theme.LocalFinanceColors
import kotlinx.coroutines.delay

internal const val NOT_BOOKED_ANIMATION_MS = 280

/** One part of [NotBookedGroup] ("Umgelegte Beträge") with its signed total. */
internal data class NotBookedPart(
    val title: String,
    val transactions: List<TransactionEntity>,
    val totalCents: Long
)

/**
 * End of the list: one quiet text line that hides what was not booked in the month (open Fixposten, shares of earlier
 * payments) until it is tapped. [onToggle] is null while the rows have to stay visible (search).
 * [txRow] renders a single booking row (shared with the regular list).
 */
@Composable
internal fun NotBookedGroup(
    title: String,
    parts: List<NotBookedPart>,
    expanded: Boolean,
    highlightedTxId: Long?,
    onToggle: (() -> Unit)?,
    /** Heading of a day ([dayHeaderLabel]) above its rows, null when the list is not sorted by date */
    dayLabel: ((Int) -> String)? = null,
    txRow: @Composable (TransactionEntity) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .then(
                    if (onToggle != null) {
                        Modifier.clickable(
                            onClickLabel = if (expanded) "Einklappen" else "Ausklappen",
                            role = Role.Button,
                            onClick = onToggle
                        )
                    } else {
                        Modifier
                    }
                )
                .heightIn(min = 48.dp)
                .testTag("tx_not_booked_toggle"),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$title (${parts.sumOf { it.transactions.size }})",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (onToggle != null) {
                val arrowRotation by animateFloatAsState(
                    targetValue = if (expanded) 180f else 0f,
                    animationSpec = tween(NOT_BOOKED_ANIMATION_MS),
                    label = "notBookedArrow"
                )
                Spacer(Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(arrowRotation)
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(NOT_BOOKED_ANIMATION_MS), expandFrom = Alignment.Top) +
                fadeIn(tween(NOT_BOOKED_ANIMATION_MS)),
            exit = shrinkVertically(tween(NOT_BOOKED_ANIMATION_MS), shrinkTowards = Alignment.Top) +
                fadeOut(tween(NOT_BOOKED_ANIMATION_MS))
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                parts.forEach { part ->
                    ListGroupHeader(title = part.title, totalCents = part.totalCents)
                    part.transactions.forEachIndexed { index, tx ->
                        if (dayLabel != null && part.transactions.getOrNull(index - 1)?.dateKey != tx.dateKey) {
                            DayHeader(dayLabel(tx.dateKey))
                        }
                        key(tx.id) {
                            val bringIntoView = remember { BringIntoViewRequester() }
                            val isTarget = tx.id == highlightedTxId
                            // A jump to a booking in here scrolls the list to the group; this
                            // brings the row itself on screen when the group is long
                            LaunchedEffect(isTarget) {
                                if (isTarget) {
                                    delay(NOT_BOOKED_ANIMATION_MS + 120L)
                                    bringIntoView.bringIntoView()
                                }
                            }
                            Box(Modifier.bringIntoViewRequester(bringIntoView)) { txRow(tx) }
                        }
                    }
                }
            }
        }
    }
}

/** Small heading above the bookings of one day ("Heute", "Mi., 16. Dez.") while the list is sorted by date. */
@Composable
internal fun DayHeader(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, top = 6.dp)
    )
}

/** Plain heading with a total: a category (sort by category) or a part of [NotBookedGroup]. */
@Composable
internal fun ListGroupHeader(title: String, totalCents: Long) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = CurrencyUtils.formatEuro(totalCents),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** Placeholder card when no booking matches the current month, filter or search. */
@Composable
internal fun EmptyTransactionsCard() {
    val ext = LocalFinanceColors.current
    FinanceCard {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = ext.accentText,
                modifier = Modifier.size(32.dp)
            )
            Text("Keine Buchungen in dieser Ansicht", style = MaterialTheme.typography.titleSmall)
            Text(
                "Mit + Buchung anlegen, Beleg scannen oder Datei importieren",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
