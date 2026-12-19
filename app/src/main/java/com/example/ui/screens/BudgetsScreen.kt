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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.SavingsGoalEntity
import com.example.domain.BarSegment
import com.example.domain.BudgetProgress
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.ExpandableSectionCard
import com.example.ui.components.FinanceCard
import com.example.ui.components.MonthSelectorBar
import com.example.ui.components.SectionHeaderRow
import com.example.ui.components.SegmentedFinanceBar
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle
import com.example.ui.theme.budgetProgressColor
import com.example.viewmodel.FinanzKompassUiState
import kotlin.math.roundToLong

@Composable
fun BudgetsScreen(
    state: FinanzKompassUiState,
    onStepMonth: (Int) -> Unit,
    onSelectMonth: (String) -> Unit,
    onAddBudget: (period: String) -> Unit,
    onEditBudget: (BudgetEntity) -> Unit,
    onOpenAllocateFreeYearMoney: () -> Unit,
    onOpenMonthEndSavingsDialog: () -> Unit,
    onOpenAnnualExpenses: () -> Unit,
    onAddSavingsGoal: () -> Unit,
    onEditSavingsGoal: (SavingsGoalEntity) -> Unit,
    onSetCarryDeficit: (yearMonth: String, enabled: Boolean) -> Unit = { _, _ -> }
) {
    val ext = LocalFinanceColors.current
    val activeYear = DateUtils.yearOf(state.selectedYearMonth)
    var annualExpanded by rememberSaveable { mutableStateOf(false) }
    val pfm = state.plannedFreeMoney

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("budgets_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Month/Year bar sits directly above Monatsbudgets (per user request!)
        item {
            MonthSelectorBar(
                selectedYearMonth = state.selectedYearMonth,
                availableYearMonths = state.availableYearMonths,
                onStepMonth = onStepMonth,
                onSelectMonth = onSelectMonth
            )
        }

        // Overview of how much of the planned free monthly money remains after actual spending
        item {
            val remainingColor = if (pfm.remainingPlannedFreeCents >= 0L) ext.freeMoney else ext.negative
            val freeSegments = buildList {
                if (pfm.budgetSpentCents > 0L) {
                    add(BarSegment("pfm_budgets", "Budgets", pfm.budgetSpentCents, "#F59E0B", 1))
                }
                if (pfm.unbudgetedSpentCents > 0L) {
                    add(BarSegment("pfm_unbudgeted", "Ohne Budget", pfm.unbudgetedSpentCents, "#94A3B8", 3))
                }
                if (pfm.remainingPlannedFreeCents > 0L) {
                    add(BarSegment("pfm_free", "Verbleibend", pfm.remainingPlannedFreeCents, "#34D3C5", 1))
                }
            }
            FinanceCard(modifier = Modifier.testTag("budgets_planned_free_card")) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Geplantes freies Geld · ${DateUtils.formatMonthYearGerman(state.selectedYearMonth)}",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "Von ${CurrencyUtils.formatEuro(pfm.plannedFreeCents)} nach bisherigen Ausgaben übrig",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = CurrencyUtils.formatEuro(pfm.remainingPlannedFreeCents),
                        style = MoneyAmountStyle.copy(fontSize = 18.sp),
                        color = remainingColor,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("budgets_remaining_planned_free_amount")
                    )
                }
                if (freeSegments.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    SegmentedFinanceBar(segments = freeSegments, onSegmentClick = null)
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Geplant frei: ${CurrencyUtils.formatEuroCompact(pfm.plannedFreeCents)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Ausgegeben: ${CurrencyUtils.formatEuroCompact(pfm.netVariableSpentCents)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (pfm.previousMonthDeficitCents > 0L) {
                    val previousMonth = DateUtils.formatMonthYearGerman(DateUtils.addMonths(state.selectedYearMonth, -1))
                    val deficit = CurrencyUtils.formatEuro(pfm.previousMonthDeficitCents)
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (pfm.carryDeficitEnabled) {
                                "−$deficit aus $previousMonth übernommen"
                            } else {
                                "Minus aus $previousMonth ($deficit) nicht übernommen"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = if (pfm.carryDeficitEnabled) ext.negative else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = pfm.carryDeficitEnabled,
                            onCheckedChange = { onSetCarryDeficit(state.selectedYearMonth, it) },
                            modifier = Modifier.testTag("budgets_carry_deficit_switch")
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                val plannedPctSuffix = if (pfm.plannedFreeCents > 0L && pfm.plannedMonthlyBudgetsCents > 0L) {
                    val pct = ((pfm.plannedMonthlyBudgetsCents.toDouble() / pfm.plannedFreeCents.toDouble()) * 100.0).roundToLong()
                    " ($pct %)"
                } else {
                    ""
                }
                val planDelta = pfm.budgetsVsPlannedFreeDeltaCents
                val (deltaLabel, deltaValue, deltaColor) = when {
                    planDelta > 0L -> Triple(
                        "Budgets drüber (überplant)",
                        CurrencyUtils.formatEuro(pfm.overPlannedBudgetsCents, showPlus = true),
                        ext.negative
                    )
                    planDelta < 0L -> Triple(
                        "Budgets drunter (unverplant)",
                        CurrencyUtils.formatEuro(pfm.unplannedFreeCents),
                        ext.positive
                    )
                    else -> Triple(
                        "Budgets genau im Plan",
                        CurrencyUtils.formatEuro(0L),
                        ext.freeMoney
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("budgets_planned_allocation_box")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Davon in Budgets verplant$plannedPctSuffix",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = CurrencyUtils.formatEuro(pfm.plannedMonthlyBudgetsCents),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("budgets_planned_allocated_amount")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = deltaLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (planDelta > 0L) ext.negative else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = deltaValue,
                                style = MaterialTheme.typography.labelMedium,
                                color = deltaColor,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.testTag("budgets_planned_delta_amount")
                            )
                        }
                        if (pfm.extraAllocatedMonthlyCents > 0L) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Zusätzlich aus Jahresgeld umgelegt",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = CurrencyUtils.formatEuro(pfm.extraAllocatedMonthlyCents, showPlus = true),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ext.freeMoney,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
            }
        }

        // Combined Overdrawn Budgets Card (only shown when > 0 €)
        if (state.overdrawnTotalCents > 0L) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = ext.negative.copy(alpha = 0.14f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, ext.negative.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("budgets_overdrawn_card")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.WarningAmber,
                            contentDescription = "Überzogen",
                            tint = ext.negative,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Budgets überzogen",
                                style = MaterialTheme.typography.titleSmall,
                                color = ext.negative
                            )
                            val overdrawnDetail = when {
                                state.monthlyOverdrawnTotalCents > 0L && state.annualOverdrawnTotalCents > 0L ->
                                    "Monat: ${CurrencyUtils.formatEuro(state.monthlyOverdrawnTotalCents)} · Jahr: ${CurrencyUtils.formatEuro(state.annualOverdrawnTotalCents)}"
                                state.monthlyOverdrawnTotalCents > 0L ->
                                    "Überschreitung in den Monatsbudgets"
                                else ->
                                    "Überschreitung in den Jahresbudgets $activeYear"
                            }
                            Text(
                                text = overdrawnDetail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = CurrencyUtils.formatEuro(state.overdrawnTotalCents),
                            style = MoneyAmountStyle,
                            color = ext.negative,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Monatsbudgets Section
        item {
            SectionHeaderRow(
                title = "Monatsbudgets",
                onAddClick = { onAddBudget(BudgetPeriod.MONTHLY) },
                addContentDescription = "Monatsbudget hinzufügen",
                addTestTag = "add_monthly_budget_btn"
            )
        }

        if (state.monthlyBudgets.isEmpty()) {
            item {
                FinanceCard(onClick = { onAddBudget(BudgetPeriod.MONTHLY) }) {
                    Text("Noch kein Monatsbudget angelegt", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Mit + ein Budget anlegen, z. B. Lebensmittel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            val isMonthFinished = state.selectedYearMonth < DateUtils.currentYearMonth()
            items(state.monthlyBudgets, key = { it.budget.id }) { bp ->
                BudgetProgressCard(
                    progress = bp,
                    isMonthFinished = isMonthFinished,
                    onEdit = { onEditBudget(bp.budget) }
                )
            }
        }

        // Jahresbudgets Section (collapsible)
        item {
            val annualSubtitle = if (state.annualBudgets.isEmpty()) {
                "Noch kein Jahresbudget angelegt"
            } else {
                val spent = state.annualBudgets.sumOf { it.netSpentCents }
                val limit = state.annualBudgets.sumOf { it.effectiveLimitCents }
                "${state.annualBudgets.size} Budget${if (state.annualBudgets.size == 1) "" else "s"} · ${CurrencyUtils.formatEuroCompact(spent)} / ${CurrencyUtils.formatEuroCompact(limit)}"
            }
            Spacer(Modifier.height(4.dp))
            SectionHeaderRow(
                title = "Jahresbudgets $activeYear",
                subtitle = annualSubtitle,
                expanded = annualExpanded,
                onToggleExpand = { annualExpanded = !annualExpanded },
                toggleTestTag = "toggle_annual_budgets_btn",
                onAddClick = { onAddBudget(BudgetPeriod.ANNUAL) },
                addContentDescription = "Jahresbudget hinzufügen",
                addTestTag = "add_annual_budget_btn"
            )
        }

        if (annualExpanded) {
            if (state.annualBudgets.isEmpty()) {
                item {
                    FinanceCard(onClick = { onAddBudget(BudgetPeriod.ANNUAL) }) {
                        Text("Noch kein Jahresbudget angelegt", style = MaterialTheme.typography.titleSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Z. B. für Urlaub, Elektronik oder Geschenke",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(state.annualBudgets, key = { it.budget.id }) { bp ->
                    BudgetProgressCard(progress = bp, isMonthFinished = false, onEdit = { onEditBudget(bp.budget) })
                }
            }
        }

        // Freies Geld dieses Jahr + Teilbetrag auf Budget umlegen + Monatsende-Spar-Abfrage
        item {
            val freeYearColor = if (state.freeYearMoneyCents >= 0L) ext.freeMoney else ext.negative
            Spacer(Modifier.height(4.dp))
            FinanceCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Freies Geld $activeYear",
                            style = MaterialTheme.typography.titleMedium,
                            color = freeYearColor
                        )
                        Text(
                            text = "Monatsüberschüsse & Jahres-Einnahmen, ohne Erspartes",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = CurrencyUtils.formatEuro(state.freeYearMoneyCents),
                        style = MoneyAmountStyle.copy(fontSize = 18.sp),
                        color = freeYearColor,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("free_year_money_amount")
                    )
                }

                val pool = state.annualPoolBreakdown
                if (pool.annualScopedIncomeCents > 0L || pool.negativeBudgetCreditsCents > 0L ||
                    pool.transferredToBudgetsCents != 0L || state.annualExpenses.isNotEmpty()
                ) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("annual_pool_breakdown_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            // All rows above the divider add up to the free money
                            AnnualPoolRow("Monatsüberschüsse", pool.monthlySurplusCents, Modifier.testTag("annual_pool_monthly_surplus"))
                            if (pool.annualScopedIncomeCents > 0L) {
                                AnnualPoolRow("Jahres-Einnahmen (z. B. Zinsen)", pool.annualScopedIncomeCents)
                            }
                            if (pool.negativeBudgetCreditsCents > 0L) {
                                AnnualPoolRow("Budget-Guthaben (Monatsende)", pool.negativeBudgetCreditsCents)
                            }
                            if (pool.budgetedAnnualExpensesCents != 0L) {
                                AnnualPoolRow("Aus Jahresbudgets", -pool.budgetedAnnualExpensesCents)
                            }
                            if (pool.unbudgetedAnnualExpensesCents != 0L) {
                                AnnualPoolRow("Ausgaben ohne Jahresbudget", -pool.unbudgetedAnnualExpensesCents)
                            }
                            if (pool.transferredToBudgetsCents != 0L) {
                                AnnualPoolRow("Auf Budgets umgelegt", -pool.transferredToBudgetsCents)
                            }
                            if (pool.investedSavingsCents > 0L) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                                AnnualPoolRow(
                                    "Davon schon angelegt",
                                    -pool.investedSavingsCents,
                                    Modifier.testTag("annual_pool_invested_savings"),
                                    amountColor = ext.accentText
                                )
                                AnnualPoolRow(
                                    "Noch verfügbar",
                                    pool.distributableCents,
                                    Modifier.testTag("annual_pool_distributable"),
                                    amountColor = if (pool.distributableCents >= 0L) ext.freeMoney else ext.negative
                                )
                            }
                            if (state.annualExpenses.isNotEmpty()) {
                                TextButton(
                                    onClick = onOpenAnnualExpenses,
                                    contentPadding = PaddingValues(0.dp),
                                    modifier = Modifier.testTag("open_annual_expenses_btn")
                                ) { Text("Jahresausgaben ansehen") }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.Savings,
                                contentDescription = null,
                                tint = ext.accentText,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text("Fest gespart ($activeYear)", style = MaterialTheme.typography.labelMedium)
                                Text(
                                    "Fließt nicht ins freie Jahresbudget",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(
                            text = CurrencyUtils.formatEuro(state.totalSavedInYearCents),
                            style = MoneyAmountStyle,
                            color = ext.accentText
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onOpenAllocateFreeYearMoney,
                        enabled = state.annualPoolBreakdown.distributableCents > 0L && (state.monthlyBudgets.isNotEmpty() || state.annualBudgets.isNotEmpty()),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("allocate_free_year_btn")
                    ) {
                        Icon(Icons.Rounded.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Teil umlegen", maxLines = 1)
                    }
                    Button(
                        onClick = onOpenMonthEndSavingsDialog,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("month_end_save_btn")
                    ) {
                        Icon(Icons.Rounded.Savings, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Monat sparen", maxLines = 1)
                    }
                }
            }
        }

        // Optional Toggleable Savings Goals (Option B - controlled via Settings switch!)
        if (state.settings.savingsGoalsEnabled) {
            item {
                ExpandableSectionCard(
                    title = "Sparziele",
                    subtitle = "${state.savingsGoals.size} Ziel(e) aktiv",
                    initiallyExpanded = false
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        state.savingsGoals.forEach { goal ->
                            val ratio = if (goal.targetCents > 0L) {
                                (goal.currentCents.toFloat() / goal.targetCents.toFloat()).coerceIn(0f, 1f)
                            } else 0f
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CategoryIconBadge(goal.iconKey, goal.colorHex, size = 34.dp, iconSize = 18.dp)
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(goal.name, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                "${CurrencyUtils.formatEuro(goal.currentCents)} von ${CurrencyUtils.formatEuro(goal.targetCents)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { onEditSavingsGoal(goal) }) {
                                            Icon(Icons.Rounded.Edit, contentDescription = "Sparziel bearbeiten", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                    LinearProgressIndicator(
                                        progress = { ratio },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(7.dp)
                                            .clip(RoundedCornerShape(4.dp)),
                                        color = ext.freeMoney,
                                        trackColor = MaterialTheme.colorScheme.surface
                                    )
                                }
                            }
                        }

                        FilledTonalButton(
                            onClick = onAddSavingsGoal,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Neues Sparziel anlegen")
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}


/** One part of the yearly free money with its sign. */
@Composable
private fun AnnualPoolRow(
    label: String,
    signedCents: Long,
    modifier: Modifier = Modifier,
    amountColor: Color = if (signedCents > 0L) LocalFinanceColors.current.positive else MaterialTheme.colorScheme.onSurface
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = CurrencyUtils.formatEuro(signedCents, showPlus = true),
            style = MaterialTheme.typography.labelMedium,
            color = amountColor,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun BudgetProgressCard(
    progress: BudgetProgress,
    isMonthFinished: Boolean,
    onEdit: () -> Unit
) {
    val ext = LocalFinanceColors.current
    // Percentage text color dynamically changes with percentage!
    val pctColor = if (progress.excessCreditCents > 0L) ext.positive else budgetProgressColor(progress.progressRatio, ext.isDark)

    FinanceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CategoryIconBadge(
                iconKey = progress.budget.iconKey,
                colorHex = progress.budget.colorHex,
                size = 40.dp,
                iconSize = 20.dp
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = progress.budget.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildString {
                    val spentDisplay = if (progress.excessCreditCents > 0L) {
                        CurrencyUtils.formatEuro(-progress.excessCreditCents)
                    } else {
                        CurrencyUtils.formatEuro(progress.netSpentCents)
                    }
                    append("$spentDisplay / ${CurrencyUtils.formatEuro(progress.effectiveLimitCents)}")
                    if (progress.extraAllocatedCents > 0L) {
                        append(" (+${CurrencyUtils.formatEuroCompact(progress.extraAllocatedCents)} umgelegt)")
                    }
                    if (progress.excessCreditCents > 0L && progress.budget.period == BudgetPeriod.MONTHLY) {
                        if (isMonthFinished) {
                            append(" · +${CurrencyUtils.formatEuroCompact(progress.excessCreditCents)} im Jahresbudget")
                        } else {
                            append(" · +${CurrencyUtils.formatEuroCompact(progress.excessCreditCents)} am Monatsende ins Jahresbudget")
                        }
                    } else if (progress.refundedCents > 0L) {
                        append(" · -${CurrencyUtils.formatEuroCompact(progress.refundedCents)} erstattet")
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (progress.excessCreditCents > 0L) {
                    "+${CurrencyUtils.formatEuroCompact(progress.excessCreditCents)}"
                } else {
                    "${progress.percentInt} %"
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = pctColor
            )
            IconButton(
                onClick = onEdit,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "Budget bearbeiten",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
            progress = { progress.progressRatio.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = pctColor,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}
