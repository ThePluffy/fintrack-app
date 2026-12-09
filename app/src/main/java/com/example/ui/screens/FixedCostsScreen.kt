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
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.EventRepeat
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.BillingInterval
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.domain.BarSegment
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.MonthlyTotalCalculations
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.FinanceCard
import com.example.ui.components.MonthSelectorBar
import com.example.ui.components.SectionHeaderRow
import com.example.ui.components.SegmentedFinanceBar
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle
import com.example.viewmodel.FinanzKompassUiState

@Composable
fun FixedCostsScreen(
    state: FinanzKompassUiState,
    onStepMonth: (Int) -> Unit = {},
    onSelectMonth: (String) -> Unit = {},
    onAddFixedItem: (type: String) -> Unit,
    onEditFixedItem: (FixedItemEntity) -> Unit,
    onOpenLatestBooking: (FixedItemEntity) -> Unit = onEditFixedItem,
    onMarkContractCancelled: (Long) -> Unit = {},
    onExtendContractNextCycle: (Long) -> Unit = {}
) {
    val ext = LocalFinanceColors.current
    val catMap = state.categories.associateBy { it.id }
    var incomeExpanded by rememberSaveable { mutableStateOf(true) }
    var expenseExpanded by rememberSaveable { mutableStateOf(true) }

    // Use the user's selected month so FixedCostsScreen always matches Overview, Budgets, and Transactions.
    val activeYm = state.selectedYearMonth
    val allTxWithHidden = state.allTransactions + state.hiddenTransactions
    val monthlyIncome = state.fixedIncomeItems
        .filter { FixedItemCalculations.isFixedItemActiveInMonth(it, activeYm) }
        .sumOf { it.monthlyEquivalentCents() }
    val monthlyExpense = state.fixedExpenseItems
        .filter { FixedItemCalculations.isFixedItemActiveInMonth(it, activeYm) }
        .sumOf { it.monthlyEquivalentCents() }
    // Real payments can differ from the plan (e.g. an expensive inspection or bonus salary) – this is what Overview counts
    val actualIncome = MonthlyTotalCalculations.computeMonthlyFixedIncomeCents(
        activeYm, state.fixedIncomeItems, allTxWithHidden
    )
    val actualExpense = MonthlyTotalCalculations.computeMonthlyFixedExpensesCents(
        activeYm, state.fixedExpenseItems, allTxWithHidden
    )
    val monthlyFree = (monthlyIncome - monthlyExpense).coerceAtLeast(0L)

    val barSegments = buildList {
        if (monthlyExpense > 0L) {
            add(BarSegment("fix_exp", "Ausgaben", monthlyExpense, "#FB7185", 2))
        }
        if (monthlyFree > 0L) {
            add(BarSegment("fix_free", "Frei", monthlyFree, "#34D3C5", 2))
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("fixed_costs_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (state.availableYearMonths.size > 1) {
            item {
                MonthSelectorBar(
                    selectedYearMonth = state.selectedYearMonth,
                    availableYearMonths = state.availableYearMonths,
                    onStepMonth = onStepMonth,
                    onSelectMonth = onSelectMonth
                )
            }
        }

        if (state.contractDeadlineWarnings.isNotEmpty()) {
            item {
                ContractDeadlineWarningsCard(
                    warnings = state.contractDeadlineWarnings,
                    onMarkCancelled = onMarkContractCancelled,
                    onExtendNextCycle = onExtendContractNextCycle
                )
            }
        }

        // Top Segmented Summary Card (Ausgaben vs Frei)
        item {
            FinanceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            "Fixkosten-Bilanz · ${DateUtils.formatMonthYearGerman(activeYm)}",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            "Nicht-monatliche Posten automatisch heruntergerechnet",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                SegmentedFinanceBar(segments = barSegments, onSegmentClick = null)
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Feste Einnahmen (Plan)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(CurrencyUtils.formatEuro(monthlyIncome), style = MoneyAmountStyle, color = ext.positive)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("Feste Ausgaben (Plan)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(CurrencyUtils.formatEuro(monthlyExpense), style = MoneyAmountStyle, color = ext.negative)
                    }
                }
                if (actualExpense != monthlyExpense || actualIncome != monthlyIncome) {
                    Spacer(Modifier.height(8.dp))
                    val hints = buildList {
                        if (actualIncome != monthlyIncome) {
                            add("Einnahmen real ${CurrencyUtils.formatEuro(actualIncome)}")
                        }
                        if (actualExpense != monthlyExpense) {
                            add("Ausgaben real ${CurrencyUtils.formatEuro(actualExpense)}")
                        }
                    }
                    Text(
                        "Tatsächlich gebucht in ${DateUtils.formatMonthYearGerman(activeYm)}: ${hints.joinToString(" · ")} (wie in der Übersicht).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Fixed Income Section (Einnahmen + · collapsible)
        item {
            val incomeSubtitle = if (!incomeExpanded && state.fixedIncomeItems.isNotEmpty()) {
                "${state.fixedIncomeItems.size} Posten · ${CurrencyUtils.formatEuro(monthlyIncome, showPlus = true)}/Monat"
            } else {
                "Werden monatlich automatisch erfasst"
            }
            SectionHeaderRow(
                title = "Einnahmen",
                subtitle = incomeSubtitle,
                expanded = incomeExpanded,
                onToggleExpand = { incomeExpanded = !incomeExpanded },
                toggleTestTag = "toggle_fixed_income_btn",
                onAddClick = { onAddFixedItem(FixedItemType.INCOME) },
                addContentDescription = "Feste Einnahme hinzufügen",
                addTestTag = "add_fixed_income_btn"
            )
        }

        if (incomeExpanded) {
            if (state.fixedIncomeItems.isEmpty()) {
                item {
                    FinanceCard(onClick = { onAddFixedItem(FixedItemType.INCOME) }) {
                        Text("Noch keine festen Einnahmen", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Trage z. B. Gehalt, Rente oder Kindergeld ein.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(state.fixedIncomeItems, key = { it.id }) { item ->
                    val cat = catMap[item.categoryId]
                    FixedItemCard(
                        item = item,
                        referenceYearMonth = activeYm,
                        iconKey = cat?.iconKey ?: "payments",
                        colorHex = cat?.colorHex ?: "#34D399",
                        hasTariffAlert = false,
                        onEdit = { onEditFixedItem(item) },
                        onOpen = { onOpenLatestBooking(item) }
                    )
                }
            }
        }

        // Fixed Expenses & Contracts Section (Ausgaben + · collapsible)
        item {
            val expenseSubtitle = if (!expenseExpanded && state.fixedExpenseItems.isNotEmpty()) {
                "${state.fixedExpenseItems.size} Posten · ${CurrencyUtils.formatEuro(monthlyExpense)}/Monat"
            } else {
                "Inkl. Kündigungsfrist & monatlichem Tarif-Check"
            }
            Spacer(Modifier.height(4.dp))
            SectionHeaderRow(
                title = "Ausgaben & Verträge",
                subtitle = expenseSubtitle,
                expanded = expenseExpanded,
                onToggleExpand = { expenseExpanded = !expenseExpanded },
                toggleTestTag = "toggle_fixed_expense_btn",
                onAddClick = { onAddFixedItem(FixedItemType.EXPENSE) },
                addContentDescription = "Feste Ausgabe hinzufügen",
                addTestTag = "add_fixed_expense_btn"
            )
        }

        if (expenseExpanded) {
            if (state.fixedExpenseItems.isEmpty()) {
                item {
                    FinanceCard(onClick = { onAddFixedItem(FixedItemType.EXPENSE) }) {
                        Text("Noch keine Fixkosten eingetragen", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Trage z. B. Miete, Versicherung, Internet oder Abos ein.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(state.fixedExpenseItems, key = { it.id }) { item ->
                    val cat = catMap[item.categoryId]
                    val hasAlert = state.activeTariffAlerts.any { it.fixedItemId == item.id }
                    FixedItemCard(
                        item = item,
                        referenceYearMonth = activeYm,
                        iconKey = cat?.iconKey ?: "shield",
                        colorHex = cat?.colorHex ?: "#857AF5",
                        hasTariffAlert = hasAlert,
                        onEdit = { onEditFixedItem(item) },
                        onOpen = { onOpenLatestBooking(item) }
                    )
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun FixedItemCard(
    item: FixedItemEntity,
    referenceYearMonth: String,
    iconKey: String,
    colorHex: String,
    hasTariffAlert: Boolean,
    onEdit: () -> Unit,
    onOpen: () -> Unit = onEdit
) {
    val activeYm = referenceYearMonth
    val ext = LocalFinanceColors.current
    val isIncome = item.type == FixedItemType.INCOME
    val monthlyEq = item.monthlyEquivalentCents()
    val isProrated = item.interval != BillingInterval.MONTHLY

    FinanceCard(
        onClick = onOpen,
        modifier = Modifier.testTag("fixed_item_card_${item.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryIconBadge(iconKey = iconKey, colorHex = colorHex, size = 40.dp, iconSize = 20.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (hasTariffAlert) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            Icons.Rounded.NotificationsActive,
                            contentDescription = "Günstigerer Tarif gefunden",
                            tint = ext.warning,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                val detail = buildString {
                    if (isProrated) {
                        append("${CurrencyUtils.formatEuro(item.amountCents)} ${BillingInterval.labelGerman(item.interval)}")
                    } else {
                        append("Monatlich am ${item.dayOfMonth}.")
                    }
                    if (item.isContract && item.cancellationNoticeMonths > 0) {
                        append(" · Frist ${item.cancellationNoticeMonths} Mon.")
                    } else if (item.isContract && item.cancellationNoticeDays > 0) {
                        append(" · Frist ${item.cancellationNoticeDays} T.")
                    }
                    if (item.startYearMonth.isNotBlank() && item.startYearMonth > activeYm) {
                        append(" · ab ${DateUtils.formatYearMonthForInput(item.startYearMonth)}")
                    }
                    if (item.contractEndDate.isNotBlank()) {
                        val endYm = FixedItemCalculations.contractEndYearMonth(item)
                        if (endYm != null && endYm < activeYm && item.isContract && !item.isCancelled) {
                            append(" · Laufzeit ${item.contractEndDate} vorbei, läuft ohne Kündigung weiter")
                        } else if (endYm != null && endYm < activeYm) {
                            append(" · beendet ${item.contractEndDate} – wird nicht mehr eingeplant")
                        } else {
                            append(" · bis ${item.contractEndDate}")
                        }
                    }
                }
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = CurrencyUtils.formatEuro(monthlyEq, showPlus = isIncome),
                    style = MoneyAmountStyle,
                    color = if (isIncome) ext.positive else MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold
                )
                if (item.isContract) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (item.isCancelled) {
                            ext.positive.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.EventRepeat,
                                contentDescription = null,
                                tint = if (item.isCancelled) ext.positive else MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(11.dp)
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = if (item.isCancelled) "Gekündigt" else "Vertrag",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.isCancelled) ext.positive else MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }
            }
            IconButton(
                onClick = onEdit,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    Icons.Rounded.Edit,
                    contentDescription = "Fixposten bearbeiten",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}
