// IOU dialogs: IouSplitDialog splits an expense into shares other people owe (IouShareInput),
// IouSettleDialog settles an open share directly or with a matching income. Both are opened from FinanzKompassApp.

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.data.model.IouShareEntity
import com.example.data.model.TransactionEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.OpenIouItem
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors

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
