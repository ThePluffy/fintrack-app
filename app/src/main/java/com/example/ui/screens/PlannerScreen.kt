package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.TrendingDown
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.PlannerScenarioEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.PlannerItem
import com.example.domain.PlannerProjection
import com.example.domain.PlannerResult
import com.example.ui.components.FinanceCard
import com.example.ui.components.KeyboardAwareBackHandler
import com.example.ui.components.SectionHeaderRow
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlannerScreen(
    items: List<PlannerItem>,
    result: PlannerResult,
    projection: PlannerProjection = PlannerProjection(),
    horizonMonths: Int = 12,
    onSelectHorizonMonths: (Int) -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    onInitialize: () -> Unit,
    onAddItem: (title: String, amountCents: Long, divisor: Int, isIncome: Boolean, isBudget: Boolean) -> Unit,
    onToggleItem: (PlannerItem) -> Unit,
    onRemoveItem: (String) -> Unit,
    onUpdateItem: (PlannerItem) -> Unit = {},
    scenarios: List<PlannerScenarioEntity> = emptyList(),
    activeScenarioId: Long? = null,
    compareScenario: PlannerScenarioEntity? = null,
    scenarioActions: PlannerScenarioActions = PlannerScenarioActions(),
    onBack: () -> Unit
) {
    val ext = LocalFinanceColors.current
    var addDialogType by remember { mutableStateOf<String?>(null) } // "FIXED", "INCOME", "BUDGET"
    // Existing entries (also the ones loaded from real data) can be edited – e.g. to split rent ": 2"
    var editingItem by remember { mutableStateOf<PlannerItem?>(null) }
    var showScenarios by remember { mutableStateOf(false) }
    val activeScenario = scenarios.firstOrNull { it.id == activeScenarioId }

    LaunchedEffect(Unit) {
        if (items.isEmpty()) onInitialize()
    }

    KeyboardAwareBackHandler(onClose = onBack)

    Scaffold(
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Was-wäre-wenn-Planer", fontWeight = FontWeight.Bold)
                        if (activeScenario != null) {
                            Text(
                                text = activeScenario.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("planner_back_btn")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Zurück")
                    }
                },
                actions = {
                    IconButton(onClick = { showScenarios = true }, modifier = Modifier.testTag("planner_scenarios_btn")) {
                        Icon(Icons.Rounded.Bookmarks, contentDescription = "Szenarien")
                    }
                    IconButton(onClick = onInitialize, modifier = Modifier.testTag("planner_reset_btn")) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Aus Ist-Daten neu laden")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("planner_screen"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Live Simulation Outcome Card
            item {
                val accent = if (result.isInDeficit) ext.negative else ext.positive
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = accent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (result.isInDeficit) Icons.AutoMirrored.Rounded.TrendingDown else Icons.AutoMirrored.Rounded.TrendingUp,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (result.isInDeficit) "Du wärst im Minus" else "Monatlicher Überschuss",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = accent,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = CurrencyUtils.formatEuro(result.netBalanceCents, showPlus = !result.isInDeficit),
                                    style = MoneyAmountStyle,
                                    color = accent
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Einnahmen: ${CurrencyUtils.formatEuroCompact(result.totalIncomeCents)}", style = MaterialTheme.typography.labelSmall)
                            Text("Fix: ${CurrencyUtils.formatEuroCompact(result.totalFixedExpensesCents)}", style = MaterialTheme.typography.labelSmall)
                            Text("Budgets: ${CurrencyUtils.formatEuroCompact(result.totalBudgetsCents)}", style = MaterialTheme.typography.labelSmall)
                        }

                        result.recommendations.forEach { rec ->
                            Text(
                                text = "• $rec",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }

            // Multi-Month Projection Chart Card
            if (projection.points.size >= 2) {
                item {
                    PlannerMultiMonthChartCard(
                        projection = projection,
                        horizonMonths = horizonMonths,
                        onSelectHorizonMonths = onSelectHorizonMonths,
                        compareOptions = scenarios.filter { it.id != activeScenarioId },
                        compareScenario = compareScenario,
                        onCompare = scenarioActions.onCompare
                    )
                }
            }

            // Fixed Costs Sandbox
            item {
                SectionHeaderRow(
                    title = "Fixkosten simulieren",
                    subtitle = "Auch geteilt (Internet : 2) · zum Bearbeiten antippen",
                    onAddClick = { addDialogType = "FIXED" },
                    addTestTag = "planner_add_fixed_btn"
                )
            }
            val fixedList = items.filter { !it.isIncome && !it.isBudget }
            items(fixedList, key = { it.id }) { item ->
                PlannerRow(item = item, onToggle = { onToggleItem(item) }, onRemove = { onRemoveItem(item.id) }, onEdit = { editingItem = item })
            }

            // Income Sandbox
            item {
                SectionHeaderRow(
                    title = "Einnahmen simulieren",
                    subtitle = "z. B. neuer Job oder Gehaltserhöhung",
                    onAddClick = { addDialogType = "INCOME" },
                    addTestTag = "planner_add_income_btn"
                )
            }
            val incomeList = items.filter { it.isIncome }
            items(incomeList, key = { it.id }) { item ->
                PlannerRow(item = item, onToggle = { onToggleItem(item) }, onRemove = { onRemoveItem(item.id) }, onEdit = { editingItem = item })
            }

            // Budgets Sandbox
            item {
                SectionHeaderRow(
                    title = "Budgets simulieren",
                    onAddClick = { addDialogType = "BUDGET" },
                    addTestTag = "planner_add_budget_btn"
                )
            }
            val budgetList = items.filter { it.isBudget }
            items(budgetList, key = { it.id }) { item ->
                PlannerRow(item = item, onToggle = { onToggleItem(item) }, onRemove = { onRemoveItem(item.id) }, onEdit = { editingItem = item })
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    if (showScenarios) {
        PlannerScenarioDialog(
            scenarios = scenarios,
            activeScenarioId = activeScenarioId,
            actions = scenarioActions,
            onDismiss = { showScenarios = false }
        )
    }

    addDialogType?.let { type ->
        AddPlannerItemDialog(
            type = type,
            onDismiss = { addDialogType = null },
            onConfirm = { title, cents, divisor ->
                onAddItem(
                    title,
                    cents,
                    divisor,
                    type == "INCOME",
                    type == "BUDGET"
                )
                addDialogType = null
            }
        )
    }

    editingItem?.let { item ->
        AddPlannerItemDialog(
            type = when {
                item.isIncome -> "INCOME"
                item.isBudget -> "BUDGET"
                else -> "FIXED"
            },
            initial = item,
            onDismiss = { editingItem = null },
            onConfirm = { title, cents, divisor ->
                onUpdateItem(
                    item.copy(
                        title = title.trim(),
                        amountCents = cents,
                        divisor = divisor.coerceIn(1, 12)
                    )
                )
                editingItem = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlannerMultiMonthChartCard(
    projection: PlannerProjection,
    horizonMonths: Int,
    onSelectHorizonMonths: (Int) -> Unit,
    compareOptions: List<PlannerScenarioEntity> = emptyList(),
    compareScenario: PlannerScenarioEntity? = null,
    onCompare: (Long?) -> Unit = {}
) {
    val ext = LocalFinanceColors.current
    val pts = projection.points
    val compareName = compareScenario?.name ?: "Aktuelle Planung"
    val compareShort = compareScenario?.name ?: "Ist"
    var selectedIdx by remember(horizonMonths, pts.size) { mutableStateOf<Int?>(null) }

    val isPositiveTrend = projection.cumulativeSimulatedDeltaCents >= 0L && projection.endSimulatedWealthCents >= 0L
    val simColor = if (isPositiveTrend) ext.positive else ext.negative
    val baselineColor = MaterialTheme.colorScheme.onSurfaceVariant
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    val zeroLineColor = ext.negative.copy(alpha = 0.5f)

    FinanceCard(modifier = Modifier.testTag("planner_projection_card")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Verlauf über $horizonMonths Monate",
                    style = MaterialTheme.typography.titleSmall
                )
                Text(
                    text = "Start: ${CurrencyUtils.formatEuro(projection.startingWealthCents)} · kumulierte Entwicklung",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = CurrencyUtils.formatEuro(projection.endSimulatedWealthCents),
                    style = MoneyAmountStyle,
                    color = simColor,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = CurrencyUtils.formatEuro(projection.cumulativeSimulatedDeltaCents, showPlus = true),
                    style = MaterialTheme.typography.labelSmall,
                    color = simColor
                )
            }
        }

        if (projection.hasBaselineDifference) {
            Spacer(Modifier.height(4.dp))
            val diff = projection.differenceToBaselineCents
            val diffColor = if (diff >= 0L) ext.positive else ext.negative
            Text(
                text = "Unterschied zu $compareName nach $horizonMonths Mon.: ${CurrencyUtils.formatEuro(diff, showPlus = true)}",
                style = MaterialTheme.typography.labelMedium,
                color = diffColor
            )
        }

        Spacer(Modifier.height(8.dp))
        ChoiceDropdown(
            label = "Zeitraum",
            options = listOf(3, 6, 12, 24).map { m -> DropdownOption(m, "$m Monate", "planner_horizon_${m}m") },
            selected = horizonMonths,
            onSelect = onSelectHorizonMonths,
            fieldTestTag = "planner_horizon_dropdown"
        )
        if (compareOptions.isNotEmpty() || compareScenario != null) {
            Spacer(Modifier.height(6.dp))
            ChoiceDropdown(
                label = "Vergleichen mit",
                options = listOf(DropdownOption(NO_COMPARE_SCENARIO, "Aktuelle Planung (Ist-Daten)", "planner_compare_actual")) +
                    compareOptions.map { DropdownOption(it.id, it.name, "planner_compare_${it.id}") },
                selected = compareScenario?.id ?: NO_COMPARE_SCENARIO,
                onSelect = { id -> onCompare(id.takeIf { it != NO_COMPARE_SCENARIO }) },
                fieldTestTag = "planner_compare_dropdown"
            )
        }

        Spacer(Modifier.height(6.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(simColor)
                )
                Spacer(Modifier.width(5.dp))
                Text("Simulation", style = MaterialTheme.typography.labelSmall, color = simColor)
            }
            if (projection.hasBaselineDifference) {
                Text(
                    text = "- - $compareName (${CurrencyUtils.formatEuroCompact(projection.endBaselineWealthCents)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = baselineColor
                )
            }
        }

        selectedIdx?.let { idx ->
            pts.getOrNull(idx)?.let { pt ->
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val detailText = if (pt.monthOffset == 0) {
                        "Start (${DateUtils.formatMonthYearGerman(pt.yearMonth)}) · Vermögen: ${CurrencyUtils.formatEuro(pt.simulatedCumulativeCents)}"
                    } else {
                        buildString {
                            append("${DateUtils.formatMonthYearGerman(pt.yearMonth)} · ")
                            append("Monat: ${CurrencyUtils.formatEuro(pt.simulatedNetCents, showPlus = true)} · ")
                            append("Stand: ${CurrencyUtils.formatEuro(pt.simulatedCumulativeCents)}")
                            if (projection.hasBaselineDifference) {
                                append(" ($compareShort: ${CurrencyUtils.formatEuroCompact(pt.baselineCumulativeCents)})")
                            }
                        }
                    }
                    Text(
                        text = detailText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        val rawMin = pts.minOf {
            if (projection.hasBaselineDifference) min(it.simulatedCumulativeCents, it.baselineCumulativeCents)
            else it.simulatedCumulativeCents
        }
        val rawMax = pts.maxOf {
            if (projection.hasBaselineDifference) max(it.simulatedCumulativeCents, it.baselineCumulativeCents)
            else it.simulatedCumulativeCents
        }
        val includeZero = rawMin <= 0L || rawMax <= 0L
        val baseMin = if (includeZero) min(rawMin, 0L) else rawMin
        val baseMax = if (includeZero) max(rawMax, 0L) else rawMax
        val span = (baseMax - baseMin).coerceAtLeast(10_000L)
        val paddedMin = baseMin - (span / 12L)
        val paddedMax = baseMax + (span / 12L)
        val totalRange = (paddedMax - paddedMin).coerceAtLeast(1L)

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .testTag("planner_projection_chart")
                .pointerInput(pts.size) {
                    detectTapGestures { tap ->
                        val padH = 10.dp.toPx()
                        val usableW = (size.width - 2f * padH).coerceAtLeast(1f)
                        val idx = (((tap.x - padH) / usableW) * (pts.size - 1).coerceAtLeast(1))
                            .roundToInt()
                            .coerceIn(0, pts.lastIndex)
                        selectedIdx = if (selectedIdx == idx) null else idx
                    }
                }
        ) {
            val padH = 10.dp.toPx()
            val padV = 10.dp.toPx()
            val usableW = (size.width - 2f * padH).coerceAtLeast(1f)
            val usableH = (size.height - 2f * padV).coerceAtLeast(1f)

            fun xAt(index: Int): Float =
                padH + (index.toFloat() / (pts.size - 1).coerceAtLeast(1).toFloat()) * usableW

            fun yAt(cents: Long): Float {
                val ratio = ((cents - paddedMin).toDouble() / totalRange.toDouble()).toFloat().coerceIn(0f, 1f)
                return size.height - padV - ratio * usableH
            }

            // Subtle horizontal guide lines
            listOf(0.2f, 0.5f, 0.8f).forEach { frac ->
                val y = padV + usableH * frac
                drawLine(
                    color = gridColor,
                    start = Offset(padH, y),
                    end = Offset(size.width - padH, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            // Zero baseline if visible in range
            if (0L in paddedMin..paddedMax) {
                val zeroY = yAt(0L)
                drawLine(
                    color = zeroLineColor,
                    start = Offset(padH, zeroY),
                    end = Offset(size.width - padH, zeroY),
                    strokeWidth = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                )
            }

            // Baseline comparison path (dashed)
            if (projection.hasBaselineDifference) {
                val basePath = Path()
                pts.forEachIndexed { idx, pt ->
                    val x = xAt(idx)
                    val y = yAt(pt.baselineCumulativeCents)
                    if (idx == 0) basePath.moveTo(x, y) else basePath.lineTo(x, y)
                }
                drawPath(
                    path = basePath,
                    color = baselineColor.copy(alpha = 0.7f),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                    )
                )
            }

            // Simulated area fill + line
            val simPath = Path()
            val fillPath = Path()
            val bottomY = size.height - padV
            pts.forEachIndexed { idx, pt ->
                val x = xAt(idx)
                val y = yAt(pt.simulatedCumulativeCents)
                if (idx == 0) {
                    simPath.moveTo(x, y)
                    fillPath.moveTo(x, bottomY)
                    fillPath.lineTo(x, y)
                } else {
                    simPath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(xAt(pts.lastIndex), bottomY)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(simColor.copy(alpha = 0.24f), simColor.copy(alpha = 0.02f)),
                    startY = padV,
                    endY = bottomY
                )
            )
            drawPath(
                path = simPath,
                color = simColor,
                style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            val dotStep = if (pts.size > 13) 2 else 1
            pts.forEachIndexed { idx, pt ->
                val isSelected = selectedIdx == idx
                if (isSelected || idx == 0 || idx == pts.lastIndex || idx % dotStep == 0) {
                    val center = Offset(xAt(idx), yAt(pt.simulatedCumulativeCents))
                    drawCircle(
                        color = simColor,
                        radius = if (isSelected) 6.dp.toPx() else 3.2.dp.toPx(),
                        center = center
                    )
                }
            }
        }

        Spacer(Modifier.height(4.dp))
        val tickIndices = remember(pts.size) {
            if (pts.size <= 5) {
                pts.indices.toList()
            } else {
                val last = pts.lastIndex
                listOf(0, (last * 0.33f).roundToInt(), (last * 0.66f).roundToInt(), last).distinct()
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            tickIndices.forEach { idx ->
                Text(
                    text = pts[idx].shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selectedIdx == idx) simColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (selectedIdx == idx) FontWeight.Bold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun PlannerRow(
    item: PlannerItem,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
    onEdit: () -> Unit = {}
) {
    val ext = LocalFinanceColors.current
    FinanceCard(
        onClick = onEdit,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Checkbox(checked = item.isEnabled, onCheckedChange = { onToggle() })
            Column(modifier = Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall)
                if (item.divisor > 1) {
                    Text(
                        "${CurrencyUtils.formatEuro(item.amountCents)} : ${item.divisor} Personen",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.accentText
                    )
                }
            }
            Text(
                text = CurrencyUtils.formatEuro(item.effectiveCents, showPlus = item.isIncome),
                style = MoneyAmountStyle,
                color = if (item.isIncome) ext.positive else MaterialTheme.colorScheme.onSurface
            )
            IconButton(onClick = onRemove) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = "Entfernen",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun AddPlannerItemDialog(
    type: String,
    initial: PlannerItem? = null,
    onDismiss: () -> Unit,
    onConfirm: (title: String, amountCents: Long, divisor: Int) -> Unit
) {
    var title by remember(initial) { mutableStateOf(initial?.title.orEmpty()) }
    var amountText by remember(initial) {
        mutableStateOf(initial?.amountCents?.takeIf { it > 0L }?.let { CurrencyUtils.centsToEditText(it) }.orEmpty())
    }
    var divisor by remember(initial) { mutableIntStateOf(initial?.divisor?.coerceIn(1, 4) ?: 1) }

    val heading = when {
        initial != null -> "Eintrag bearbeiten"
        type == "INCOME" -> "Hypothetische Einnahme"
        type == "BUDGET" -> "Hypothetisches Budget"
        else -> "Hypothetische Fixkosten"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = {
                        Text(
                            when (type) {
                                "INCOME" -> "z. B. Nebenjob"
                                "BUDGET" -> "z. B. Freizeit"
                                else -> "z. B. Miete oder Internet"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Monatsbetrag (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (type == "FIXED") {
                    ChoiceDropdown(
                        label = "Kosten teilen (z. B. WG / Partner)",
                        options = listOf(1, 2, 3, 4).map { d ->
                            DropdownOption(d, if (d == 1) "Alleine" else "Geteilt durch $d")
                        },
                        selected = divisor,
                        onSelect = { divisor = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
                    if (title.isNotBlank() && cents > 0L) {
                        onConfirm(title, cents, divisor)
                    }
                }
            ) {
                if (initial == null) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Hinzufügen")
                } else {
                    Text("Übernehmen")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        }
    )
}

/** "Aktuelle Planung" in the comparison dropdown: no saved scenario. */
private const val NO_COMPARE_SCENARIO = -1L
