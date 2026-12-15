// Filter dialog of the Buchungen tab (account, categories, hide annual bookings).
// Opened from TransactionsScreen.kt via the filter button in the list header or the app's top bar.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.AccountBalanceSummary
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.components.SafeAppDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransactionFilterDialog(
    accounts: List<AccountBalanceSummary>,
    activeAccountFilterId: Long?,
    monthCategoryIds: List<Long?>,
    selectedCategoryIds: Set<Long?>,
    categoryLabel: (Long?) -> String,
    onSelectAccount: (Long?) -> Unit,
    onToggleCategory: (Long?) -> Unit,
    onClearCategories: () -> Unit,
    hideAnnual: Boolean,
    onHideAnnualChange: (Boolean) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val hasAnyFilter = activeAccountFilterId != null || selectedCategoryIds.isNotEmpty() || hideAnnual
    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("tx_filter_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "Buchungen filtern",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )

                if (accounts.size > 1) {
                    ChoiceDropdown(
                        label = "Konto",
                        options = listOf(DropdownOption<Long?>(null, "Alle Konten", "tx_account_filter_all")) +
                            accounts.map { accSummary ->
                                DropdownOption<Long?>(
                                    accSummary.account.id,
                                    accSummary.account.name,
                                    "tx_account_filter_${accSummary.account.id}"
                                )
                            },
                        selected = activeAccountFilterId,
                        onSelect = { onSelectAccount(it) },
                        fieldTestTag = "tx_account_filter_dropdown"
                    )
                }

                Text("Kategorie", style = MaterialTheme.typography.labelLarge)
                if (monthCategoryIds.isEmpty()) {
                    Text(
                        text = "Keine Kategorien in diesem Monat vorhanden.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        FilterChip(
                            selected = selectedCategoryIds.isEmpty(),
                            onClick = onClearCategories,
                            label = { Text("Alle Kategorien") },
                            modifier = Modifier.testTag("tx_category_filter_all")
                        )
                        monthCategoryIds.forEach { id ->
                            FilterChip(
                                selected = id in selectedCategoryIds,
                                onClick = { onToggleCategory(id) },
                                label = { Text(categoryLabel(id)) },
                                modifier = Modifier.testTag("tx_category_filter_${id ?: "none"}")
                            )
                        }
                    }
                }

                Text("Anzeige", style = MaterialTheme.typography.labelLarge)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = hideAnnual,
                            role = Role.Switch,
                            onValueChange = onHideAnnualChange
                        )
                        .testTag("tx_filter_hide_annual"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Jahresbuchungen ausblenden", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Buchungen mit Markierung „Jahresbudget“. Bleibt gespeichert, die Suche findet sie weiterhin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = hideAnnual, onCheckedChange = null)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onResetAll,
                    enabled = hasAnyFilter,
                    modifier = Modifier.testTag("tx_filter_reset")
                ) {
                    Text("Zurücksetzen")
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("tx_filter_done")
                ) {
                    Text("Fertig")
                }
            }
        }
    }
}
