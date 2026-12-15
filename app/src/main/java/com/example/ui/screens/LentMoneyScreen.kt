// "Verliehenes Geld": everything lent to others, open amounts per person and what already came back.
// Opened from the overview card; marking as paid back uses IouSettleDialog.

package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.OpenIouItem
import com.example.domain.displayName
import com.example.ui.components.FinanceCard
import com.example.ui.components.KeyboardAwareBackHandler
import com.example.ui.theme.LocalFinanceColors

/** Open lent money of one person, the person with the highest amount first. */
internal fun openLentMoneyByPerson(openItems: List<OpenIouItem>): List<Pair<String, List<OpenIouItem>>> =
    openItems.groupBy { it.share.displayName }.toList()
        .map { (person, items) -> person to items.sortedByDescending { it.expenseTx.dateKey } }
        .sortedWith(
            compareByDescending<Pair<String, List<OpenIouItem>>> { (_, items) -> items.sumOf { it.share.amountCents } }
                .thenBy { it.first }
        )

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LentMoneyScreen(
    openItems: List<OpenIouItem>,
    iouShares: List<IouShareEntity>,
    allTransactions: List<TransactionEntity>,
    snackbarHostState: SnackbarHostState,
    onPaidBack: (OpenIouItem) -> Unit,
    onOpenBooking: (TransactionEntity) -> Unit,
    onBack: () -> Unit
) {
    KeyboardAwareBackHandler(onClose = onBack)
    val ext = LocalFinanceColors.current
    val byPerson = remember(openItems) { openLentMoneyByPerson(openItems) }
    val txById = remember(allTransactions) { allTransactions.associateBy { it.id } }
    val paidBack = remember(iouShares, txById) {
        iouShares
            .filter { it.isSettled && txById.containsKey(it.expenseTransactionId) }
            .sortedByDescending { it.settledAt }
    }
    var showPaidBack by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Verliehenes Geld") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Zurück")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("lent_money_screen"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                FinanceCard {
                    Text("Noch offen", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = CurrencyUtils.formatEuro(openItems.sumOf { it.share.amountCents }),
                        style = MaterialTheme.typography.headlineMedium,
                        color = ext.accentText,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("lent_money_open_total")
                    )
                    Text(
                        text = if (openItems.isEmpty()) {
                            "Niemand schuldet dir Geld. Tippe bei einer Ausgabe auf ⋮ und „Bekomme ich zurück (verliehen)“, " +
                                "um verliehenes Geld hier zu sehen."
                        } else {
                            "Zählt nicht als deine Ausgabe. Kommt das Geld zurück, tippe auf „Zurückbekommen“."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            items(byPerson, key = { it.first }) { (person, personItems) ->
                FinanceCard {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = person,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = CurrencyUtils.formatEuro(personItems.sumOf { it.share.amountCents }),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    personItems.forEach { item ->
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant,
                            modifier = Modifier.padding(vertical = 8.dp)
                        )
                        LentMoneyRow(item.expenseTx, item.share.amountCents, onOpenBooking)
                        OutlinedButton(
                            onClick = { onPaidBack(item) },
                            modifier = Modifier
                                .align(Alignment.End)
                                .testTag("lent_money_paid_back_${item.share.id}")
                        ) { Text("Zurückbekommen") }
                    }
                }
            }
            if (paidBack.isNotEmpty()) {
                item {
                    FinanceCard(
                        onClick = { showPaidBack = !showPaidBack },
                        modifier = Modifier.testTag("lent_money_paid_back_card")
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Schon zurückbekommen", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = CurrencyUtils.formatEuro(paidBack.sumOf { it.amountCents }),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = ext.positive
                                )
                            }
                            Icon(
                                if (showPaidBack) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (showPaidBack) "Liste schließen" else "Liste anzeigen"
                            )
                        }
                        if (showPaidBack) {
                            paidBack.forEach { share ->
                                val expense = txById[share.expenseTransactionId] ?: return@forEach
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(vertical = 8.dp)
                                )
                                LentMoneyRow(
                                    expense = expense,
                                    amountCents = share.amountCents,
                                    onOpenBooking = onOpenBooking,
                                    hint = share.displayName + (
                                        share.settledByTransactionId?.let { txById[it] }
                                            ?.let { " · zurück am ${DateUtils.formatDateGerman(it.dateKey)}" }
                                            ?: " · ohne Zahlung auf dem Konto"
                                        )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The expense the money was lent with; a tap jumps to the booking. */
@Composable
private fun LentMoneyRow(
    expense: TransactionEntity,
    amountCents: Long,
    onOpenBooking: (TransactionEntity) -> Unit,
    hint: String? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenBooking(expense) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = expense.merchantName,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Ausgegeben am ${DateUtils.formatDateGerman(expense.dateKey)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hint != null) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(text = CurrencyUtils.formatEuro(amountCents), style = MaterialTheme.typography.labelLarge)
    }
}
