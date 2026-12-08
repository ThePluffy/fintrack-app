// Settings sub-screens about the stored data: backup & export, cleaning up / deleting data and hidden
// bookings. Opened from SettingsScreen.kt.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.FinanceCard
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle
import com.example.viewmodel.FinanzKompassUiState

@Composable
internal fun BackupExportSubscreen(
    modifier: Modifier,
    transactionCount: Int,
    onExportCsv: () -> Unit,
    onExportJsonBackup: () -> Unit,
    onRestoreJsonBackup: () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("backup_export_subscreen"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        FinanceCard {
            Text("Lokale Sicherung & Export", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Da alle Daten offline auf diesem Gerät gespeichert sind, kannst du hier jederzeit eine Sicherung erstellen oder Buchungen als CSV exportieren.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onExportJsonBackup,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_json_backup_btn")
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Komplettes Backup sichern (JSON)")
            }
            Spacer(Modifier.height(10.dp))
            FilledTonalButton(
                onClick = onRestoreJsonBackup,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("restore_json_backup_btn")
            ) {
                Icon(Icons.Rounded.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Backup wiederherstellen (JSON)")
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onExportCsv,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("export_csv_btn")
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Buchungen als CSV exportieren ($transactionCount)")
            }
        }
    }
}

@Composable
internal fun DeleteDataSubscreen(
    modifier: Modifier,
    transactionCount: Int,
    duplicateCount: Int,
    onRemoveDuplicateTransactions: () -> Unit,
    onDeleteTransactionsOnly: () -> Unit,
    onDeleteEverything: () -> Unit,
    onResetAppCompletely: () -> Unit
) {
    val ext = LocalFinanceColors.current
    var confirmMode by remember { mutableStateOf<String?>(null) } // "TX", "ALL" or "RESET"

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
            .testTag("delete_data_subscreen"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        FinanceCard {
            Text("Doppelte Buchungen bereinigen", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (duplicateCount > 0) {
                    "Es wurden $duplicateCount Buchung(en) mit derselben Bank-Kennung doppelt gefunden. Pro Buchung wird der am besten kategorisierte Eintrag behalten."
                } else {
                    "Aktuell sind keine Buchungen mit derselben Bank-Kennung doppelt vorhanden."
                } + " Buchungen, die nur gleich aussehen (gleicher Tag, Betrag und Händler), fragt die Übersicht unter „Mögliche doppelte Buchungen“ einzeln ab.",
                style = MaterialTheme.typography.bodySmall,
                color = if (duplicateCount > 0) ext.warning else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            FilledTonalButton(
                onClick = onRemoveDuplicateTransactions,
                enabled = duplicateCount > 0,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("remove_duplicate_tx_btn")
            ) {
                Text(
                    if (duplicateCount > 0) "$duplicateCount doppelte Buchung(en) streichen"
                    else "Keine Duplikate gefunden"
                )
            }
        }

        FinanceCard {
            Text("Nur Buchungen löschen", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                "Entfernt alle $transactionCount Buchungen. Konten, Kategorien, Budgets, Fixposten und Händler-Regeln bleiben vollständig erhalten.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { confirmMode = "TX" },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ext.negative),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("delete_tx_only_btn")
            ) {
                Text("Alle Buchungen löschen")
            }
        }

        FinanceCard {
            Text("Alles löschen & zurücksetzen", style = MaterialTheme.typography.titleMedium, color = ext.negative)
            Spacer(Modifier.height(4.dp))
            Text(
                "Löscht sämtliche Buchungen, Budgets, Fixkosten, Händler-Regeln, Konten und Profildaten. Einstellungen, Gemini API Key, Bankzugang und Fehler-Protokoll bleiben – dafür gibt es „App komplett zurücksetzen“.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { confirmMode = "ALL" },
                colors = ButtonDefaults.buttonColors(containerColor = ext.negative),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("delete_everything_btn")
            ) {
                Text("Alles vollständig löschen")
            }
        }

        FinanceCard {
            Text("App komplett zurücksetzen", style = MaterialTheme.typography.titleMedium, color = ext.negative)
            Spacer(Modifier.height(4.dp))
            Text(
                "Wie neu installiert: löscht alle Daten und zusätzlich alle Einstellungen, den Gemini API Key, den Enable-Banking-Zugang (Bankverbindungen werden beendet) und das Fehler-Protokoll. Nicht rückgängig zu machen – vorher ggf. ein JSON-Backup erstellen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { confirmMode = "RESET" },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ext.negative),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("reset_app_completely_btn")
            ) {
                Text("App komplett zurücksetzen")
            }
        }
    }

    confirmMode?.let { mode ->
        AlertDialog(
            onDismissRequest = { confirmMode = null },
            title = {
                Text(
                    when (mode) {
                        "TX" -> "Alle Buchungen löschen?"
                        "RESET" -> "App komplett zurücksetzen?"
                        else -> "Wirklich alles löschen?"
                    }
                )
            },
            text = {
                Text(
                    when (mode) {
                        "TX" -> "Alle Buchungen werden entfernt. Du kannst diese Aktion direkt danach über „Rückgängig“ wiederherstellen."
                        "RESET" -> "Alle Daten, Einstellungen, der Gemini API Key, der Bankzugang und das Fehler-Protokoll werden gelöscht. Das kann nicht rückgängig gemacht werden. Den Zugriff auf Benachrichtigungen (Live-Erfassung) entziehst du bei Bedarf in den Android-Einstellungen."
                        else -> "Alle deine lokalen Daten werden zurückgesetzt. Über „Rückgängig“ kannst du den Schritt direkt danach noch rückgängig machen."
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        when (mode) {
                            "TX" -> onDeleteTransactionsOnly()
                            "RESET" -> onResetAppCompletely()
                            else -> onDeleteEverything()
                        }
                        confirmMode = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = ext.negative)
                ) {
                    Text(if (mode == "RESET") "Zurücksetzen" else "Löschen")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmMode = null }) { Text("Abbrechen") }
            }
        )
    }
}

@Composable
internal fun HiddenTransactionsSubscreen(
    modifier: Modifier,
    state: FinanzKompassUiState,
    onUnhideTransaction: (TransactionEntity) -> Unit
) {
    val ext = LocalFinanceColors.current
    var search by remember { mutableStateOf("") }
    val catMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val accMap = remember(state.accounts) { state.accounts.associateBy { it.account.id } }

    val sortedHidden = remember(state.hiddenTransactions) {
        state.hiddenTransactions.sortedWith(
            compareByDescending<TransactionEntity> { it.dateKey }.thenByDescending { it.id }
        )
    }
    val filtered = remember(sortedHidden, search, catMap, accMap) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) sortedHidden
        else sortedHidden.filter { tx ->
            tx.merchantName.lowercase().contains(q) ||
                tx.rawPurpose.lowercase().contains(q) ||
                (catMap[tx.categoryId]?.name?.lowercase()?.contains(q) == true) ||
                (accMap[tx.accountId]?.account?.name?.lowercase()?.contains(q) == true)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("hidden_transactions_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            FinanceCard {
                Text(
                    text = "Versteckte Buchungen werden nicht im Kontosaldo, in Budgets oder im Jahresbudget mitgerechnet. Sie bleiben aber gespeichert, damit erneute CSV-Importe sie nicht wieder anlegen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (sortedHidden.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    placeholder = { Text("Versteckte Buchung suchen…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hidden_tx_search_input")
                )
            }
        }

        if (filtered.isEmpty()) {
            item {
                FinanceCard {
                    Text(
                        text = if (sortedHidden.isEmpty()) {
                            "Aktuell sind keine Buchungen versteckt. Du kannst jede Buchung beim Bearbeiten verstecken (ganz unten im Fenster)."
                        } else {
                            "Keine versteckte Buchung für „$search“ gefunden."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { tx ->
                val cat = catMap[tx.categoryId]
                val accName = accMap[tx.accountId]?.account?.name ?: "Konto"
                val isPositive = tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND
                val displayAmount = if (isPositive) {
                    CurrencyUtils.formatEuro(tx.amountCents, showPlus = true)
                } else {
                    "-${CurrencyUtils.formatEuro(tx.amountCents)}"
                }
                val amountColor = if (isPositive) ext.positive else MaterialTheme.colorScheme.onSurface

                FinanceCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CategoryIconBadge(
                                iconKey = cat?.iconKey ?: if (tx.type == TransactionType.INCOME) "payments" else "category",
                                colorHex = cat?.colorHex ?: if (tx.type == TransactionType.INCOME) "#34D399" else "#857AF5",
                                size = 38.dp,
                                iconSize = 18.dp
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tx.merchantName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${DateUtils.formatDateGerman(tx.dateKey)} · ${cat?.name ?: "Ohne Kategorie"} · $accName",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = displayAmount,
                                style = MoneyAmountStyle,
                                color = amountColor,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        FilledTonalButton(
                            onClick = { onUnhideTransaction(tx) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("hidden_tx_restore_${tx.id}")
                        ) {
                            Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Zurückholen (wieder im Saldo anzeigen)")
                        }
                    }
                }
            }
        }
    }
}
