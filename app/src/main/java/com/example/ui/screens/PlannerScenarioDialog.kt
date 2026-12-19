// Saved scenarios of the what-if planner: save the plan under a name, load, rename or delete one.
// Opened from the top bar of PlannerScreen.kt.

package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import com.example.data.model.PlannerScenarioEntity
import com.example.domain.DateUtils
import com.example.domain.PlannerCalculations

/** What the planner can do with saved scenarios. */
data class PlannerScenarioActions(
    val onSaveNew: (name: String) -> Unit = {},
    val onSaveActive: () -> Unit = {},
    val onLoad: (id: Long) -> Unit = {},
    val onRename: (id: Long, name: String) -> Unit = { _, _ -> },
    val onDelete: (id: Long) -> Unit = {},
    /** null compares with the real data */
    val onCompare: (id: Long?) -> Unit = {}
)

@Composable
internal fun PlannerScenarioDialog(
    scenarios: List<PlannerScenarioEntity>,
    activeScenarioId: Long?,
    actions: PlannerScenarioActions,
    onDismiss: () -> Unit
) {
    val active = scenarios.firstOrNull { it.id == activeScenarioId }
    var newName by remember { mutableStateOf("") }
    var renaming by remember { mutableStateOf<PlannerScenarioEntity?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Szenarien") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (active != null) {
                    Text(
                        text = "Geladen: ${active.name}",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    FilledTonalButton(
                        onClick = { actions.onSaveActive(); onDismiss() },
                        modifier = Modifier.fillMaxWidth().testTag("planner_scenario_save_active")
                    ) { Text("Änderungen in „${active.name}“ speichern", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it.take(40) },
                    label = { Text("Name für neues Szenario") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("planner_scenario_name_input")
                )
                Button(
                    onClick = { actions.onSaveNew(newName); onDismiss() },
                    enabled = newName.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().testTag("planner_scenario_save_new")
                ) { Text("Aktuellen Stand speichern") }

                if (scenarios.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Zum Laden antippen", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                        items(scenarios, key = { it.id }) { scenario ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { actions.onLoad(scenario.id); onDismiss() }
                                    .testTag("planner_scenario_${scenario.id}")
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(vertical = 6.dp)) {
                                    Text(
                                        text = scenario.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (scenario.id == activeScenarioId) FontWeight.Bold else null,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val count = PlannerCalculations.itemsFromJson(scenario.itemsJson).size
                                    Text(
                                        text = "$count Einträge · ${scenario.horizonMonths} Monate · ${DateUtils.formatDateTimeGerman(scenario.updatedAt)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { renaming = scenario }) {
                                    Icon(Icons.Rounded.Edit, contentDescription = "„${scenario.name}“ umbenennen")
                                }
                                IconButton(
                                    onClick = { actions.onDelete(scenario.id) },
                                    modifier = Modifier.testTag("planner_scenario_delete_${scenario.id}")
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "„${scenario.name}“ löschen")
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Schließen") } }
    )

    renaming?.let { scenario ->
        var name by remember(scenario.id) { mutableStateOf(scenario.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Umbenennen") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(40) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { actions.onRename(scenario.id, name); renaming = null },
                    enabled = name.isNotBlank()
                ) { Text("Speichern") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Abbrechen") } }
        )
    }
}
