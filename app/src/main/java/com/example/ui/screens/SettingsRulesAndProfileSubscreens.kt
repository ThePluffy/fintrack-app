// Settings sub-screens for merchant rules (search, add, edit, apply) and the life profile used by the
// insurance & tariff check. Opened from SettingsScreen.kt.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.CategoryEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.UserLifeProfileEntity
import com.example.ui.components.FinanceCard

@Composable
internal fun MerchantRulesSubscreen(
    modifier: Modifier,
    rules: List<MerchantRuleEntity>,
    categories: List<CategoryEntity>,
    fixedItems: List<com.example.data.model.FixedItemEntity>,
    onSaveRule: (MerchantRuleEntity?, String, String, Long, Boolean, Long?) -> Unit,
    onDeleteRule: (MerchantRuleEntity) -> Unit,
    onApplyRule: (MerchantRuleEntity) -> Unit,
    onApplyAllRules: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var showAddDialog by remember { mutableStateOf(false) }
    var editingRule by remember { mutableStateOf<MerchantRuleEntity?>(null) }
    val catMap = remember(categories) { categories.associateBy { it.id } }
    val fixedMap = remember(fixedItems) { fixedItems.associateBy { it.id } }

    val filtered = remember(rules, search, catMap, fixedMap) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) rules
        else rules.filter { r ->
            r.pattern.lowercase().contains(q) ||
                r.displayNameOverride.lowercase().contains(q) ||
                (catMap[r.categoryId]?.name?.lowercase()?.contains(q) == true) ||
                (fixedMap[r.linkedFixedItemId]?.title?.lowercase()?.contains(q) == true)
        }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("merchant_rules_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                placeholder = { Text("Händler, Schlüsselwort oder Kategorie suchen…") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rules_search_input")
            )
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { showAddDialog = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rules_add_btn")
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Neue Händler-Regel anlegen")
                }

                if (rules.isNotEmpty()) {
                    FilledTonalButton(
                        onClick = onApplyAllRules,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("rules_apply_all_btn")
                    ) {
                        Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Alle Regeln auf bestehende Buchungen anwenden")
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                FinanceCard {
                    Text(
                        text = if (rules.isEmpty()) "Noch keine Händler-Regeln gespeichert. Regeln werden automatisch beim Merken eines Anbieters oder hier manuell erstellt."
                        else "Keine Regel für „$search“ gefunden.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { rule ->
                FinanceCard(
                    onClick = { editingRule = rule },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(rule.pattern, style = MaterialTheme.typography.titleSmall)
                            val target = buildString {
                                append("→ ${catMap[rule.categoryId]?.name ?: "Kategorie"}")
                                fixedMap[rule.linkedFixedItemId]?.let { fix ->
                                    append(" · Fixposten: ${fix.title}")
                                }
                            }
                            Text(
                                text = target,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { onApplyRule(rule) },
                            modifier = Modifier.testTag("rule_apply_btn_${rule.id}")
                        ) {
                            Icon(Icons.Rounded.AutoFixHigh, contentDescription = "Auf bestehende Buchungen anwenden")
                        }
                        IconButton(
                            onClick = { editingRule = rule },
                            modifier = Modifier.testTag("rule_edit_btn_${rule.id}")
                        ) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Regel bearbeiten")
                        }
                        IconButton(
                            onClick = { onDeleteRule(rule) },
                            modifier = Modifier.testTag("rule_delete_btn_${rule.id}")
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Regel löschen")
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        MerchantRuleEditDialog(
            existing = null,
            categories = categories,
            fixedItems = fixedItems,
            onDismiss = { showAddDialog = false },
            onSave = { pattern, displayName, catId, applyToExisting, fixedId ->
                onSaveRule(null, pattern, displayName, catId, applyToExisting, fixedId)
                showAddDialog = false
            }
        )
    }

    editingRule?.let { rule ->
        MerchantRuleEditDialog(
            existing = rule,
            categories = categories,
            fixedItems = fixedItems,
            onDismiss = { editingRule = null },
            onSave = { pattern, displayName, catId, applyToExisting, fixedId ->
                onSaveRule(rule, pattern, displayName, catId, applyToExisting, fixedId)
                editingRule = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LifeProfileSubscreen(
    modifier: Modifier,
    profile: UserLifeProfileEntity,
    onSave: (UserLifeProfileEntity) -> Unit
) {
    var housing by remember(profile) { mutableStateOf(profile.housingType) }
    var employment by remember(profile) { mutableStateOf(profile.employmentStatus) }
    var household by remember(profile) { mutableStateOf(profile.householdSize) }
    var hasCar by remember(profile) { mutableStateOf(profile.hasCar ?: false) }
    var hasPets by remember(profile) { mutableStateOf(profile.hasPets ?: false) }
    var sqmText by remember(profile) { mutableStateOf(profile.livingAreaSqm?.toString().orEmpty()) }
    var kmText by remember(profile) { mutableStateOf(profile.annualCarKm?.toString().orEmpty()) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("life_profile_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            FinanceCard {
                Text(
                    "Deine Angaben bleiben rein lokal auf deinem Gerät und helfen beim Versicherungs- & Tarif-Check.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))

                ChoiceDropdown(
                    label = "Wohnsituation",
                    options = listOf("Miete", "WG", "Eigentum", "Bei Eltern").map { DropdownOption(it, it) },
                    selected = housing,
                    onSelect = { housing = it }
                )

                Spacer(Modifier.height(10.dp))
                ChoiceDropdown(
                    label = "Berufsstatus",
                    options = listOf("Studium", "Angestellt", "Selbstständig", "Beamter", "Ausbildung").map { DropdownOption(it, it) },
                    selected = employment,
                    onSelect = { employment = it }
                )

                Spacer(Modifier.height(10.dp))
                ChoiceDropdown(
                    label = "Haushalt",
                    options = listOf("Single", "Paar", "Familie mit Kindern").map { DropdownOption(it, it) },
                    selected = household,
                    onSelect = { household = it }
                )

                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Eigenes Auto / Fahrzeug")
                    Switch(checked = hasCar, onCheckedChange = { hasCar = it })
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Haustiere (z. B. Hund)")
                    Switch(checked = hasPets, onCheckedChange = { hasPets = it })
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = sqmText,
                    onValueChange = { sqmText = it },
                    label = { Text("Wohnfläche in m² (optional, für Hausrat)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (hasCar) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = kmText,
                        onValueChange = { kmText = it },
                        label = { Text("Jährliche Fahrleistung in km (optional)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        onSave(
                            profile.copy(
                                housingType = housing,
                                employmentStatus = employment,
                                householdSize = household,
                                hasCar = hasCar,
                                hasPets = hasPets,
                                livingAreaSqm = sqmText.toIntOrNull(),
                                annualCarKm = kmText.toIntOrNull()
                            )
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Lebenssituation speichern")
                }
            }
        }
    }
}
