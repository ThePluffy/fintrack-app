// Sections of the Buchungen list besides the booking rows: the collapsible pending Fixposten group, the
// category group header (sort by category) and the empty-state card. Used by TransactionsScreen.kt.

package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.TransactionEntity
import com.example.domain.CurrencyUtils
import com.example.ui.components.FinanceCard
import com.example.ui.theme.LocalFinanceColors
import kotlinx.coroutines.delay

private const val GROUP_ANIMATION_MS = 280

/**
 * „Ausstehende Buchungen“: Fixposten bookings still waiting for the bank, as one collapsible outlined group.
 * [txRow] renders a single booking row (shared with the regular list).
 */
@Composable
internal fun PendingTransactionsGroup(
    pending: List<TransactionEntity>,
    pendingNetCents: Long,
    showPendingRows: Boolean,
    highlightedTxId: Long?,
    onToggle: () -> Unit,
    txRow: @Composable (TransactionEntity) -> Unit
) {
    // The box is always there and only fades in, so the header stays in place; the rows
    // expand downwards and push the bookings below along instead of jumping
    val boxBorder by animateColorAsState(
        targetValue = if (showPendingRows) MaterialTheme.colorScheme.outlineVariant else Color.Transparent,
        animationSpec = tween(GROUP_ANIMATION_MS),
        label = "pendingBoxBorder"
    )
    val boxColor by animateColorAsState(
        targetValue = if (showPendingRows) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.22f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(GROUP_ANIMATION_MS),
        label = "pendingBoxColor"
    )
    val boxPadding by animateDpAsState(
        targetValue = if (showPendingRows) 6.dp else 0.dp,
        animationSpec = tween(GROUP_ANIMATION_MS),
        label = "pendingBoxPadding"
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = boxColor,
        border = BorderStroke(1.dp, boxBorder),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("tx_group_pending_box")
    ) {
        Column(modifier = Modifier.padding(boxPadding)) {
            CollapsibleGroupHeader(
                title = "Ausstehende Buchungen",
                count = pending.size,
                amountText = CurrencyUtils.formatEuro(pendingNetCents, showPlus = pendingNetCents > 0L),
                expanded = showPendingRows,
                onToggle = onToggle,
                modifier = Modifier.testTag("tx_group_pending")
            )
            AnimatedVisibility(
                visible = showPendingRows,
                enter = expandVertically(tween(GROUP_ANIMATION_MS), expandFrom = Alignment.Top) +
                    fadeIn(tween(GROUP_ANIMATION_MS)),
                exit = shrinkVertically(tween(GROUP_ANIMATION_MS), shrinkTowards = Alignment.Top) +
                    fadeOut(tween(GROUP_ANIMATION_MS))
            ) {
                Column(
                    modifier = Modifier.padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    pending.forEach { tx ->
                        key(tx.id) {
                            val bringIntoView = remember { BringIntoViewRequester() }
                            val isTarget = tx.id == highlightedTxId
                            // A jump to a pending booking scrolls the list to the group; this
                            // brings the row itself on screen when the group is long
                            LaunchedEffect(isTarget) {
                                if (isTarget) {
                                    delay(GROUP_ANIMATION_MS + 120L)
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

@Composable
private fun CollapsibleGroupHeader(
    title: String,
    count: Int,
    amountText: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onToggle,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "$title ($count)",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (amountText != null) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = amountText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.width(4.dp))
            val arrowRotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = tween(GROUP_ANIMATION_MS),
                label = "groupArrow"
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = if (expanded) "$title einklappen" else "$title ausklappen",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(arrowRotation)
            )
        }
    }
}

@Composable
internal fun CategoryGroupHeader(name: String, count: Int, totalCents: Long) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$name ($count)",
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
                "Tippe unten rechts auf +, um eine Buchung anzulegen, einen Beleg zu scannen oder eine CSV-Datei zu importieren.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
