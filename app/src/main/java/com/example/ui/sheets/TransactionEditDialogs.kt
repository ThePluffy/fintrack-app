// Small dialogs and the Fixposten dropdown used by TransactionEditDialog (TransactionEditSheet.kt):
// no-account hint, delete-with-split-parts question, Fixposten adjustment question and the date picker.

package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.model.FixedItemEntity
import com.example.data.model.TransactionEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils

@Composable
internal fun NoAccountYetDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Noch kein Konto angelegt") },
        text = {
            Text(
                "Jede Buchung gehört zu einem Konto. Lege zuerst im Tab „Prognose“ unter „Vermögen & Konten“ dein Girokonto, " +
                    "Tagesgeld, PayPal oder Bargeld mit dem aktuellen Kontostand an."
            )
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Verstanden") } }
    )
}

/** Asks whether the parts split off this booking are deleted with it. */
@Composable
internal fun DeleteSplitPartsDialog(
    splitParts: List<TransactionEntity>,
    onDismiss: () -> Unit,
    onDeleteWithParts: () -> Unit,
    onDeleteOnly: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Teilbuchungen mitlöschen?") },
        text = {
            Text(
                "Von dieser Buchung wurden ${splitParts.size} Teilbuchung(en) abgetrennt (" +
                    splitParts.joinToString(", ") { "${it.merchantName} ${CurrencyUtils.formatEuro(it.amountCents)}" } +
                    "). „Nur diese Buchung“ lässt sie als eigene Buchungen stehen, „Mit Teilbuchungen“ entfernt die ganze Zahlung."
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDeleteWithParts,
                modifier = Modifier.testTag("tx_delete_with_parts")
            ) { Text("Mit Teilbuchungen") }
        },
        dismissButton = {
            TextButton(onClick = onDeleteOnly) { Text("Nur diese Buchung") }
        }
    )
}

/** Asks whether the amount is already part of the chosen Fixposten or is added to it; null keeps the Fixposten. */
@Composable
internal fun FixedAdjustConfirmDialog(
    fix: FixedItemEntity,
    amountText: String,
    onDismiss: () -> Unit,
    onConfirm: (fixedAdjustmentCents: Long?) -> Unit
) {
    val txCents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Fixposten „${fix.title}“ anpassen?") },
        text = {
            Text(
                "Aktueller Fixposten: ${CurrencyUtils.formatEuro(fix.amountCents)}.\n" +
                    "Buchungsbetrag: ${CurrencyUtils.formatEuro(txCents)}.\n\n" +
                    "Ist dieser Betrag bereits im Fixposten enthalten oder ist er neu und soll hinzugefügt werden?"
            )
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = {
                        onConfirm(fix.amountCents + txCents)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Neu – hinzufügen (${CurrencyUtils.formatEuro(fix.amountCents + txCents)})")
                }
                OutlinedButton(
                    onClick = {
                        onConfirm(txCents)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Auf ${CurrencyUtils.formatEuro(txCents)} anpassen")
                }
                TextButton(
                    onClick = {
                        onConfirm(null)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Bereits enthalten (unverändert)")
                }
            }
        }
    )
}

/** Date picker for the booking date (Berlin timezone). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TransactionDatePickerDialog(
    selectedYearMonth: String,
    selectedDayOfMonth: Int,
    onDismiss: () -> Unit,
    onDatePicked: (yearMonth: String, dayOfMonth: Int) -> Unit
) {
    val datePickerState = rememberDatePickerState(
        initialSelectedDateMillis = DateUtils.yearMonthDayToUtcPickerMillis(selectedYearMonth, selectedDayOfMonth)
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val (ym, day) = DateUtils.utcPickerMillisToYearMonthAndDay(millis)
                        onDatePicked(ym, day)
                    }
                    onDismiss()
                },
                modifier = Modifier.testTag("tx_date_picker_confirm")
            ) {
                Text("Übernehmen")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Abbrechen")
            }
        }
    ) {
        DatePicker(state = datePickerState)
    }
}

/**
 * Dropdown to link a booking with a Fixposten: the field shows the chosen one (or "Kein Fixposten"),
 * tapping it lists all compatible Fixposten.
 */
@Composable
internal fun FixedItemDropdown(
    items: List<FixedItemEntity>,
    selected: FixedItemEntity?,
    allowNone: Boolean,
    onSelect: (FixedItemEntity?) -> Unit,
    fieldTestTag: String
) {
    var expanded by remember { mutableStateOf(false) }
    fun label(fix: FixedItemEntity) = "${fix.title} · ${CurrencyUtils.formatEuroCompact(fix.amountCents)}"
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .testTag(fieldTestTag)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = selected?.let(::label) ?: if (allowNone) "Kein Fixposten" else "Fixposten auswählen",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Fixposten wählen",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 360.dp)
        ) {
            if (allowNone) {
                DropdownMenuItem(
                    text = { Text("Kein Fixposten") },
                    trailingIcon = if (selected == null) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(null)
                    },
                    modifier = Modifier.testTag("tx_fixed_link_none")
                )
            }
            items.forEach { fix ->
                DropdownMenuItem(
                    text = { Text(label(fix), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = if (selected?.id == fix.id) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(fix)
                    },
                    modifier = Modifier.testTag("tx_fixed_link_${fix.id}")
                )
            }
        }
    }
}
