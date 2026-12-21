// CategoryPickerDialog: searchable list of all categories (used by the transaction, refund and CSV dialogs
// and the transactions screen); QuickCategoryDialog: create or edit a category, opened from
// FinanzKompassApp and the category management screen.

package com.example.ui.sheets

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.components.IconAndColorPickerSection

@Composable
fun CategoryPickerDialog(
    title: String = "Kategorie auswählen",
    subtitle: String? = null,
    categories: List<CategoryEntity>,
    selectedCategoryId: Long?,
    showRememberToggle: Boolean = false,
    initialRemember: Boolean = true,
    /** Shown as the last entry of the list; null hides it. */
    onCreateNewCategory: (() -> Unit)? = null,
    createEntryTestTag: String = "category_picker_create_btn",
    onSelect: (categoryId: Long, rememberRule: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalFinanceColors.current
    var search by remember { mutableStateOf("") }
    var rememberRule by remember { mutableStateOf(initialRemember) }

    val filtered = remember(categories, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) categories
        else categories.filter { it.name.lowercase().contains(q) }
    }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("category_picker_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    placeholder = { Text("Kategorie suchen…") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("category_picker_search")
                )
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .heightIn(max = 360.dp)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                    items(filtered, key = { it.id }) { cat ->
                        val isSelected = selectedCategoryId == cat.id
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            },
                            border = if (isSelected) BorderStroke(1.dp, ext.accentText) else null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(cat.id, rememberRule) }
                                .testTag("category_option_${cat.id}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CategoryIconBadge(
                                    iconKey = cat.iconKey,
                                    colorHex = cat.colorHex,
                                    size = 34.dp,
                                    iconSize = 18.dp
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cat.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val isAnnualCat = cat.budgetPeriod == BudgetPeriod.ANNUAL
                                    Text(
                                        text = "${if (cat.isIncome) "Einnahme" else "Ausgabe"} · ${if (isAnnualCat) "Jahresbudget" else "Monatsbudget"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isAnnualCat) ext.accentText else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (isSelected) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = "Ausgewählt",
                                        tint = ext.accentText,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (onCreateNewCategory != null) {
                        item(key = "create_new_category") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ext.accentText.copy(alpha = 0.08f),
                                border = BorderStroke(1.dp, ext.accentText.copy(alpha = 0.35f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onCreateNewCategory() }
                                    .testTag(createEntryTestTag)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Rounded.Add,
                                        contentDescription = null,
                                        tint = ext.accentText,
                                        modifier = Modifier.size(34.dp).padding(7.dp)
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        text = "Neue Kategorie",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = ext.accentText
                                    )
                                }
                            }
                        }
                    }
                }

            if (showRememberToggle) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { rememberRule = !rememberRule }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = rememberRule, onCheckedChange = { rememberRule = it })
                    Text("Kategorie für diesen Händler merken", style = MaterialTheme.typography.bodySmall)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
            }
        }
    }
}

@Composable
fun QuickCategoryDialog(
    isIncome: Boolean,
    existing: CategoryEntity? = null,
    onDismiss: () -> Unit,
    onSave: (name: String, iconKey: String, colorHex: String, isIncome: Boolean, budgetPeriod: String) -> Unit
) {
    val ext = LocalFinanceColors.current
    var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
    var incomeFlag by remember(existing, isIncome) { mutableStateOf(existing?.isIncome ?: isIncome) }
    var budgetPeriod by remember(existing) { mutableStateOf(existing?.budgetPeriod ?: BudgetPeriod.MONTHLY) }
    var iconKey by remember(existing, isIncome) {
        mutableStateOf(existing?.iconKey ?: if (isIncome) "payments" else "shopping_bag")
    }
    var colorHex by remember(existing) { mutableStateOf(existing?.colorHex ?: "#857AF5") }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("quick_category_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (existing == null) "Neue Kategorie" else "Kategorie bearbeiten",
                    style = MaterialTheme.typography.titleLarge
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ChoiceDropdown(
                        label = "Haupttyp",
                        options = listOf(
                            DropdownOption(false, "Ausgabe"),
                            DropdownOption(true, "Einnahme")
                        ),
                        selected = incomeFlag,
                        onSelect = { incomeFlag = it },
                        fieldTestTag = "category_type_dropdown"
                    )
                    Text(
                        text = "Gegenteilige Buchungen werden verrechnet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChoiceDropdown(
                        label = "Budget-Zuordnung",
                        options = listOf(
                            DropdownOption(
                                BudgetPeriod.MONTHLY,
                                if (incomeFlag) "Monatseinnahme" else "Monatsbudget",
                                "category_period_monthly"
                            ),
                            DropdownOption(BudgetPeriod.ANNUAL, "Jahresbudget", "category_period_annual")
                        ),
                        selected = budgetPeriod,
                        onSelect = { budgetPeriod = it },
                        fieldTestTag = "category_period_dropdown"
                    )
                    Text(
                        text = when {
                            incomeFlag && budgetPeriod == BudgetPeriod.ANNUAL ->
                                "Zählt zum freien Jahresgeld, nicht zum Monatsbudget"
                            incomeFlag ->
                                "Erhöht das Monatsbudget"
                            budgetPeriod == BudgetPeriod.ANNUAL ->
                                "Zählt im Jahresbudget und freien Jahresgeld, nicht im Monatsbudget"
                            else ->
                                "Zählt im Monatsbudget"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (budgetPeriod == BudgetPeriod.ANNUAL) ext.accentText else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Kategoriename") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("category_name_input")
                )
                IconAndColorPickerSection(iconKey, { iconKey = it }, colorHex, { colorHex = it })
                Spacer(Modifier.height(28.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (name.isNotBlank()) {
                            onSave(name.trim(), iconKey, colorHex, incomeFlag, budgetPeriod)
                        }
                    },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.testTag("category_save_btn")
                ) {
                    Text(if (existing == null) "Erstellen" else "Speichern")
                }
            }
        }
    }
}
