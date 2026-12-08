// Controls of the Buchungen list: header row (sort / filter / search buttons), search field, chips of the
// active filters and the + button with its menu. Used by TransactionsScreen.kt.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.AccountBalanceSummary
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.theme.LocalFinanceColors

/** Header row of the Buchungen list: month and booking count, sort menu, filter button and search toggle. */
@Composable
internal fun TransactionListActionsRow(
    selectedYearMonth: String,
    bookingCount: Int,
    sortMode: TxSortMode,
    showSortMenu: Boolean,
    onShowSortMenuChange: (Boolean) -> Unit,
    onSortModeChange: (TxSortMode) -> Unit,
    activeFilterCount: Int,
    onOpenFilter: () -> Unit,
    showSearchField: Boolean,
    onToggleSearch: () -> Unit,
    onButtonRowBottomChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                // Bottom of the button row within the header item (px)
                onButtonRowBottomChange(coords.boundsInParent().bottom.toInt())
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "${DateUtils.formatMonthYearGerman(selectedYearMonth)} · $bookingCount Buchungen",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box {
                IconButton(
                    onClick = { onShowSortMenuChange(true) },
                    modifier = Modifier.testTag("tx_sort_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapVert,
                        contentDescription = "Sortieren",
                        tint = if (sortMode != TxSortMode.DATE_DESC) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { onShowSortMenuChange(false) }
                ) {
                    TxSortMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = { Text(mode.label) },
                            trailingIcon = if (sortMode == mode) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            } else null,
                            onClick = {
                                onSortModeChange(mode)
                                onShowSortMenuChange(false)
                            },
                            modifier = Modifier.testTag("tx_sort_${mode.name.lowercase()}")
                        )
                    }
                }
            }
            IconButton(
                onClick = onOpenFilter,
                modifier = Modifier.testTag("tx_filter_button")
            ) {
                BadgedBox(
                    badge = {
                        if (activeFilterCount > 0) {
                            Badge { Text(activeFilterCount.toString()) }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FilterList,
                        contentDescription = "Nach Konto und Kategorie filtern",
                        tint = if (activeFilterCount > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
            IconButton(
                onClick = onToggleSearch,
                modifier = Modifier.testTag("tx_search_toggle")
            ) {
                Icon(
                    imageVector = if (showSearchField) Icons.Rounded.Close else Icons.Rounded.Search,
                    contentDescription = "Suchen",
                    tint = if (showSearchField) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
        }
    }
}

/** Search input of the Buchungen list; while searching also the month scope and the hit count / net sum. */
@Composable
internal fun TransactionSearchField(
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    isSearching: Boolean,
    searchAllMonths: Boolean,
    onSearchAllMonthsChange: (Boolean) -> Unit,
    selectedYearMonth: String,
    resultCount: Int,
    searchNetCents: Long
) {
    val ext = LocalFinanceColors.current
    OutlinedTextField(
        value = searchQuery,
        onValueChange = onSearchQueryChange,
        placeholder = { Text("Händler, Verwendungszweck, Kategorie oder Betrag…") },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .testTag("tx_search_input")
    )
    if (isSearching) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChoiceDropdown(
                options = listOf(
                    DropdownOption(true, "Alle Monate", "tx_search_scope_all"),
                    DropdownOption(
                        false,
                        "Nur ${DateUtils.formatMonthYearGerman(selectedYearMonth)}",
                        "tx_search_scope_month"
                    )
                ),
                selected = searchAllMonths,
                onSelect = onSearchAllMonthsChange,
                fieldTestTag = "tx_search_scope_dropdown",
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$resultCount Treffer ·  ${CurrencyUtils.formatEuro(searchNetCents, showPlus = searchNetCents > 0L)}",
                style = MaterialTheme.typography.labelMedium,
                color = ext.accentText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("tx_search_summary")
            )
        }
    }
}

/** Removable chips for the active account / category / annual / Fixposten filters and a custom sort order. */
@Composable
internal fun ActiveTransactionFilterChips(
    hideAnnual: Boolean,
    onHideAnnualChange: (Boolean) -> Unit,
    variableOnlyFilter: Boolean,
    onClearVariableOnly: () -> Unit,
    activeAccountFilterId: Long?,
    accMap: Map<Long, AccountBalanceSummary>,
    onClearAccountFilter: () -> Unit,
    selectedCategoryIds: Set<Long?>,
    categoryLabel: (Long?) -> String,
    onClearCategories: () -> Unit,
    sortMode: TxSortMode,
    onSortModeChange: (TxSortMode) -> Unit
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hideAnnual) {
            item {
                FilterChip(
                    selected = true,
                    onClick = { onHideAnnualChange(false) },
                    label = { Text("Ohne Jahresbuchungen") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Jahresbuchungen wieder einblenden",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.testTag("tx_active_hide_annual_chip")
                )
            }
        }
        if (variableOnlyFilter) {
            item {
                FilterChip(
                    selected = true,
                    onClick = onClearVariableOnly,
                    label = { Text("Ohne Fixposten") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Fixposten wieder einblenden",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.testTag("tx_active_variable_only_chip")
                )
            }
        }
        if (activeAccountFilterId != null) {
            item {
                val accName = accMap[activeAccountFilterId]?.account?.name ?: "Konto"
                FilterChip(
                    selected = true,
                    onClick = onClearAccountFilter,
                    label = { Text("Konto: $accName") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Kontofilter entfernen",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.testTag("tx_active_account_chip")
                )
            }
        }
        if (selectedCategoryIds.isNotEmpty()) {
            item {
                val catChipLabel = if (selectedCategoryIds.size == 1) {
                    categoryLabel(selectedCategoryIds.first())
                } else {
                    "${selectedCategoryIds.size} Kategorien"
                }
                FilterChip(
                    selected = true,
                    onClick = onClearCategories,
                    label = { Text(catChipLabel) },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Kategoriefilter entfernen",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.testTag("tx_active_category_chip")
                )
            }
        }
        if (sortMode != TxSortMode.DATE_DESC) {
            item {
                FilterChip(
                    selected = true,
                    onClick = { onSortModeChange(TxSortMode.DATE_DESC) },
                    label = { Text("Sortierung: ${sortMode.shortLabel}") },
                    trailingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Sortierung zurücksetzen",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.testTag("tx_active_sort_chip")
                )
            }
        }
    }
}

/** + button of the Buchungen tab with its menu: new booking, receipt scan (AI only) and CSV import. */
@Composable
internal fun TransactionAddFab(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    aiEnabled: Boolean,
    onAddManualTransaction: () -> Unit,
    onOpenReceiptScan: () -> Unit,
    onOpenCsvImport: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        FloatingActionButton(
            onClick = { onExpandedChange(true) },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.testTag("tx_add_fab")
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "Buchung hinzufügen oder importieren")
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            DropdownMenuItem(
                text = { Text("Neue Buchung") },
                leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                onClick = {
                    onExpandedChange(false)
                    onAddManualTransaction()
                }
            )
            if (aiEnabled) {
                DropdownMenuItem(
                    text = { Text("Beleg scannen (KI)") },
                    leadingIcon = { Icon(Icons.Rounded.DocumentScanner, contentDescription = null) },
                    onClick = {
                        onExpandedChange(false)
                        onOpenReceiptScan()
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("CSV importieren") },
                leadingIcon = { Icon(Icons.Rounded.UploadFile, contentDescription = null) },
                onClick = {
                    onExpandedChange(false)
                    onOpenCsvImport()
                }
            )
        }
    }
}
