// SavingsGoalEditDialog: create, edit or delete a savings goal (Sparziel).
// Opened from FinanzKompassApp.

package com.example.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.model.SavingsGoalEntity
import com.example.domain.CurrencyUtils
import com.example.ui.theme.LocalFinanceColors

@Composable
fun SavingsGoalEditDialog(
    existing: SavingsGoalEntity?,
    onDismiss: () -> Unit,
    onDelete: ((SavingsGoalEntity) -> Unit)? = null,
    onSave: (name: String, targetCents: Long, currentCents: Long, iconKey: String, colorHex: String) -> Unit
) {
    val ext = LocalFinanceColors.current
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var targetText by remember { mutableStateOf(existing?.let { CurrencyUtils.centsToEditText(it.targetCents) }.orEmpty()) }
    var currentText by remember { mutableStateOf(existing?.let { CurrencyUtils.centsToEditText(it.currentCents) } ?: "0") }
    var iconKey by remember { mutableStateOf(existing?.iconKey ?: "savings") }
    var colorHex by remember { mutableStateOf(existing?.colorHex ?: "#34D3C5") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "Neues Sparziel" else "Sparziel bearbeiten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Zielname (z. B. Notgroschen, Urlaub)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = targetText,
                    onValueChange = { targetText = it },
                    label = { Text("Zielbetrag (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = currentText,
                    onValueChange = { currentText = it },
                    label = { Text("Aktuell angespart (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        // Same order as the other edit sheets: Löschen first, then Abbrechen, Speichern last
        confirmButton = {
            val targetCents = CurrencyUtils.parseEuroInputToCents(targetText) ?: 0L
            Button(
                onClick = {
                    val current = CurrencyUtils.parseEuroInputToCents(currentText) ?: 0L
                    onSave(name, targetCents, current, iconKey, colorHex)
                },
                enabled = name.isNotBlank() && targetCents > 0L
            ) { Text("Speichern") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (existing != null && onDelete != null) {
                    TextButton(
                        onClick = { onDelete(existing) },
                        colors = ButtonDefaults.textButtonColors(contentColor = ext.negative)
                    ) { Text("Löschen") }
                }
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
            }
        }
    )
}
