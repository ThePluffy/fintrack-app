package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.AutoGraph
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DocumentScanner
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.domain.BudgetProgress
import com.example.domain.ContractDeadlineWarning
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.OpenIouItem
import com.example.domain.displayName
import com.example.domain.OwnTransferMatcher
import com.example.ui.components.ExpandableSectionCard
import com.example.ui.components.FinanceCard
import com.example.ui.components.MonthSelectorBar
import com.example.ui.components.MonthlyDistributionDonutChart
import com.example.ui.components.SectionHeaderRow
import com.example.ui.components.iconForKey
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyHeroStyle
import com.example.ui.theme.budgetProgressColor
import com.example.ui.theme.parseHexColor
import com.example.viewmodel.FinanzKompassUiState

@Composable
fun OverviewScreen(
    state: FinanzKompassUiState,
    onNavigateToTab: (Int) -> Unit,
    onOpenCategoryTransactions: (Set<Long?>) -> Unit = { onNavigateToTab(3) },
    onStepMonth: (Int) -> Unit = {},
    onSelectMonth: (String) -> Unit = {},
    onOpenPlanner: () -> Unit,
    onOpenAddTransaction: () -> Unit,
    onOpenCsvImport: () -> Unit,
    onOpenReceiptScan: () -> Unit,
    onOpenAddBudget: () -> Unit,
    onDismissTariffAlert: (Long) -> Unit,
    onJumpToCurrentMonth: () -> Unit = {},
    onConfirmBestTariff: (fixedItemId: Long, reason: String) -> Unit = { _, _ -> },
    onResolveHiddenTransfers: (List<OwnTransferMatcher.TransferPair>, Boolean) -> Unit = { _, _ -> },
    onResolvePayPalDebits: (List<TransactionEntity>, Boolean) -> Unit = { _, _ -> },
    onResolvePossibleDuplicates: (List<TransactionEntity>, Boolean) -> Unit = { _, _ -> },
    onResolvePayPalReleases: (List<TransactionEntity>, Boolean) -> Unit = { _, _ -> },
    onOpenLentMoney: () -> Unit = {},
    onOpenSettleIou: (OpenIouItem) -> Unit = {},
    onQuickLinkIouRepayment: (OpenIouItem, TransactionEntity) -> Unit = { _, _ -> },
    onMarkContractCancelled: (Long) -> Unit = {},
    onExtendContractNextCycle: (Long) -> Unit = {}
) {
    val ext = LocalFinanceColors.current
    val overview = state.overview
    var bestTariffAlert by remember { mutableStateOf<TariffAlertEntity?>(null) }
    bestTariffAlert?.let { alert ->
        BestTariffDialog(
            onDismiss = { bestTariffAlert = null },
            onConfirm = { reason ->
                alert.fixedItemId?.let { onConfirmBestTariff(it, reason) }
                bestTariffAlert = null
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("overview_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            MonthSelectorBar(
                selectedYearMonth = state.selectedYearMonth,
                availableYearMonths = state.availableYearMonths,
                onStepMonth = onStepMonth,
                onSelectMonth = onSelectMonth
            )
        }

        // Hero Available Money Card
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(
                        Brush.linearGradient(listOf(ext.heroStart, ext.heroEnd))
                    )
                    .padding(20.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val currentYm = DateUtils.currentYearMonth()
                    val isPastMonth = overview.selectedYearMonth < currentYm
                    val isNonCurrentMonth = overview.selectedYearMonth != currentYm
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = DateUtils.formatMonthYearGerman(state.selectedYearMonth),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White.copy(alpha = 0.78f)
                        )
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = Color.White.copy(alpha = 0.14f),
                            modifier = if (isNonCurrentMonth) {
                                Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable(onClick = onJumpToCurrentMonth)
                            } else {
                                Modifier
                            }
                        ) {
                            Text(
                                text = when {
                                    isPastMonth -> "Monat abgeschlossen · Zu heute"
                                    overview.remainingDays == 0 -> "Letzter Tag im Monat"
                                    overview.remainingDays == 1 -> "Der Monat hat noch 1 Tag"
                                    else -> "Der Monat hat noch ${overview.remainingDays} Tage"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }

                    Text(
                        text = CurrencyUtils.formatEuro(overview.availableCents),
                        style = MoneyHeroStyle,
                        color = if (overview.availableCents < 0L) Color(0xFFFF8FA3) else Color.White,
                        modifier = Modifier.testTag("overview_available_amount")
                    )
                    Text(
                        text = when {
                            overview.availableCents < 0L -> "über dem verfügbaren Rahmen"
                            !isPastMonth && overview.dailyAvailableCents > 0L ->
                                "verfügbar · ≈ ${CurrencyUtils.formatEuro(overview.dailyAvailableCents)} / Tag frei"
                            else -> "verfügbar"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.82f),
                        modifier = Modifier.testTag("overview_daily_available_label")
                    )

                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        HeroMiniMetric("Einnahmen", CurrencyUtils.formatEuroCompact(overview.totalMonthlyIncomeCents))
                        HeroMiniMetric(
                            label = "Fixkosten",
                            value = CurrencyUtils.formatEuroCompact(overview.fixedExpensesCents),
                            onClick = { onNavigateToTab(2) }
                        )
                        HeroMiniMetric(
                            label = "Gesamtvermögen",
                            value = CurrencyUtils.formatEuroCompact(state.totalWealthCents),
                            onClick = { onNavigateToTab(4) }
                        )
                    }
                }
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

        if (state.iouShares.isNotEmpty()) {
            item {
                OpenIouOverviewCard(
                    openItems = state.openIouItems,
                    onOpenLentMoney = onOpenLentMoney,
                    onOpenSettleDialog = onOpenSettleIou,
                    onQuickLinkRepayment = onQuickLinkIouRepayment
                )
            }
        }

        // Variable Expenses Donut Chart (without Fixed Costs)
        item {
            FinanceCard {
                Text(
                    text = "Monatsverteilung",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(10.dp))
                if (overview.variableExpenseSegments.isEmpty()) {
                    Text(
                        text = "Noch keine variablen Ausgaben in diesem Monat.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    MonthlyDistributionDonutChart(
                        segments = overview.variableExpenseSegments,
                        totalVariableCents = overview.variableExpensesCents,
                        onOpenSegmentTransactions = { seg ->
                            if (seg.categoryIds.isNotEmpty()) {
                                onOpenCategoryTransactions(seg.categoryIds)
                            } else {
                                onNavigateToTab(seg.targetTab)
                            }
                        },
                        onOpenAllVariableTransactions = {
                            onOpenCategoryTransactions(overview.variableCategoryIds)
                        }
                    )
                }
            }
        }

        // Same booking twice or two real purchases? Only the user can tell (e.g. two coffees at the same bakery)
        if (state.possibleDuplicates.isNotEmpty()) {
            item {
                PayPalReviewCard(
                    title = "Mögliche doppelte Buchungen",
                    subtitle = "${state.possibleDuplicates.size} gleich wie eine andere Buchung (Tag, Betrag, Händler)",
                    explanation = "Diese Buchungen gleichen einer anderen Buchung desselben Kontos und wurden getrennt " +
                        "erfasst, z. B. durch zwei Importe oder zwei Benachrichtigungen. Doppelt: Die Wiederholung wird " +
                        "gelöscht. Beide behalten: Es waren zwei echte Zahlungen, die Frage kommt nicht wieder.",
                    bookings = state.possibleDuplicates.map { it.duplicate },
                    yesLabel = "Doppelt – löschen",
                    noLabel = "Beide behalten",
                    onResolve = onResolvePossibleDuplicates
                )
            }
        }

        // PayPal debits that couldn't be matched to a purchase: the user decides, until then they don't count
        if (state.payPalDebitsToReview.isNotEmpty()) {
            item {
                PayPalReviewCard(
                    title = "PayPal-Abbuchungen prüfen",
                    subtitle = "${state.payPalDebitsToReview.size} ohne eindeutig passenden PayPal-Einkauf",
                    explanation = "Umbuchung: Der Einkauf steht schon im PayPal-Konto und zählt nur dort. " +
                        "Ausgabe: Die Abbuchung zählt selbst als Ausgabe. Bis du entscheidest, zählt sie nicht als Ausgabe.",
                    bookings = state.payPalDebitsToReview,
                    yesLabel = "Umbuchung",
                    noLabel = "Ausgabe",
                    onResolve = onResolvePayPalDebits
                )
            }
        }
        if (state.payPalReleasesToReview.isNotEmpty()) {
            item {
                PayPalReviewCard(
                    title = "PayPal-Rückbuchungen prüfen",
                    subtitle = "${state.payPalReleasesToReview.size} vermutlich nur aufgelöste Reservierungen",
                    explanation = "Meist wird nur eine Reservierung aufgelöst, dann ist es keine Einnahme und wird versteckt. " +
                        "Hast du das Geld wirklich zurückbekommen, behalte sie.",
                    bookings = state.payPalReleasesToReview,
                    yesLabel = "Verstecken",
                    noLabel = "Behalten",
                    onResolve = { list, hide -> onResolvePayPalReleases(list, !hide) }
                )
            }
        }

        if (state.hiddenTransfersToReview.isNotEmpty()) {
            item {
                PayPalReviewCard(
                    title = "Versteckte Umbuchungen prüfen",
                    subtitle = "${state.hiddenTransfersToReview.size} zwischen deinen eigenen Konten",
                    explanation = "Versteckte Buchungen fehlen im Kontostand beider Konten. Als Umbuchung stimmen die " +
                        "Kontostände und es zählt trotzdem weder als Ausgabe noch als Einnahme.",
                    bookings = state.hiddenTransfersToReview.map { it.outgoing },
                    yesLabel = "Umbuchung",
                    noLabel = "Versteckt lassen",
                    onResolve = { list, asTransfer ->
                        val ids = list.map { it.id }.toSet()
                        onResolveHiddenTransfers(state.hiddenTransfersToReview.filter { it.outgoing.id in ids }, asTransfer)
                    }
                )
            }
        }

        // Compact Budgets Ring Strip (clickable header with subtle chevron)
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeaderRow(
                    title = "Budgets",
                    subtitle = if (state.monthlyOverdrawnTotalCents > 0L) {
                        "Überzogen: ${CurrencyUtils.formatEuro(state.monthlyOverdrawnTotalCents)}"
                    } else null,
                    onTitleClick = { onNavigateToTab(1) }
                )

                if (state.monthlyBudgets.isEmpty()) {
                    FinanceCard(onClick = { onNavigateToTab(1) }) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Noch keine Monatsbudgets", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Erstelle Budgets für Lebensmittel, Shopping & Co.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = null,
                                tint = ext.accentText
                            )
                        }
                    }
                } else {
                    val budgetsByLimit = remember(state.monthlyBudgets) {
                        state.monthlyBudgets.sortedByDescending { it.limitProximity }
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(vertical = 2.dp)
                    ) {
                        items(budgetsByLimit, key = { it.budget.id }) { bp ->
                            BudgetRingTile(
                                progress = bp,
                                onClick = { onOpenCategoryTransactions(setOf(bp.budget.categoryId)) }
                            )
                        }
                    }
                }
            }
        }

        // Tariff Alerts (only shown when there is an actual actionable saving recommendation!)
        val actionableTariffAlerts = state.activeTariffAlerts.filter {
            it.estimatedMonthlySavingsCents > 0L && it.summary.isNotBlank()
        }
        if (actionableTariffAlerts.isNotEmpty()) {
            item {
                ExpandableSectionCard(
                    title = "Vertrags- & Sparhinweise",
                    subtitle = "${actionableTariffAlerts.size} aktive Empfehlung(en)",
                    badgeText = "Neu",
                    initiallyExpanded = false
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        actionableTariffAlerts.forEach { alert ->
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Icon(
                                        Icons.Rounded.NotificationsActive,
                                        contentDescription = null,
                                        tint = ext.accentText,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(alert.title, style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            alert.summary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        if (alert.estimatedMonthlySavingsCents > 0L) {
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                "Sparpotenzial ca. ${CurrencyUtils.formatEuro(alert.estimatedMonthlySavingsCents)}/Monat",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = ext.positive
                                            )
                                        }
                                        if (alert.fixedItemId != null) {
                                            TextButton(
                                                onClick = { bestTariffAlert = alert },
                                                modifier = Modifier.testTag("tariff_alert_best_${alert.id}")
                                            ) { Text("Mein Tarif ist besser") }
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surface,
                                        modifier = Modifier.clickable { onDismissTariffAlert(alert.id) }
                                    ) {
                                        Text(
                                            "OK",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Collapsible Quick Actions so Overview stays visually clean
        item {
            ExpandableSectionCard(
                title = "Schnellaktionen",
                subtitle = "Buchung erfassen, CSV importieren, Beleg scannen oder Planer",
                initiallyExpanded = state.allTransactions.isEmpty()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenAddTransaction,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("overview_quick_add_tx")
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Buchung", maxLines = 1)
                        }
                        if (state.settings.aiFeaturesEnabled) {
                            FilledTonalButton(
                                onClick = onOpenReceiptScan,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("overview_quick_scan")
                            ) {
                                Icon(Icons.Rounded.DocumentScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Beleg-Scan", maxLines = 1)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        FilledTonalButton(
                            onClick = onOpenCsvImport,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("overview_quick_csv")
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("CSV-Import", maxLines = 1)
                        }
                        FilledTonalButton(
                            onClick = onOpenPlanner,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("overview_quick_planner")
                        ) {
                            Icon(Icons.Rounded.AutoGraph, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Planer", maxLines = 1)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun HeroMiniMetric(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null
) {
    Column(
        modifier = if (onClick != null) {
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onClick)
        } else {
            Modifier
        }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.68f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun BudgetRingTile(
    progress: BudgetProgress,
    onClick: () -> Unit
) {
    val ext = LocalFinanceColors.current
    val statusColor = budgetProgressColor(progress.progressRatio, ext.isDark)
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val iconColor = parseHexColor(progress.budget.colorHex)

    Surface(
        modifier = Modifier
            .width(104.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, ext.cardBorder.copy(alpha = 0.7f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.size(54.dp), contentAlignment = Alignment.Center) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val stroke = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        style = stroke
                    )
                    drawArc(
                        color = statusColor,
                        startAngle = -90f,
                        sweepAngle = (progress.progressRatio.coerceIn(0f, 1f) * 360f),
                        useCenter = false,
                        style = stroke
                    )
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(iconColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = iconForKey(progress.budget.iconKey),
                        contentDescription = progress.budget.name,
                        tint = iconColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(
                text = progress.budget.name,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (progress.excessCreditCents > 0L) {
                    "+${CurrencyUtils.formatEuroCompact(progress.excessCreditCents)}"
                } else {
                    "${progress.percentInt} %"
                },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (progress.excessCreditCents > 0L) ext.positive else statusColor
            )
        }
    }
}

@Composable
private fun BestTariffDialog(onDismiss: () -> Unit, onConfirm: (reason: String) -> Unit) {
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mein Tarif ist besser") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Die Vertragsanalyse schlägt für diesen Vertrag ein Jahr lang keinen Wechsel vor.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text("Was entfällt beim Wechsel?") },
                    placeholder = { Text("z. B. Young-Driver-Hochstufung") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(reason) }) { Text("Merken") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

private const val MAX_PAYPAL_REVIEW_ROWS = 15

@Composable
private fun PayPalReviewCard(
    title: String,
    subtitle: String,
    explanation: String,
    bookings: List<TransactionEntity>,
    yesLabel: String,
    noLabel: String,
    onResolve: (List<TransactionEntity>, Boolean) -> Unit
) {
    ExpandableSectionCard(
        title = title,
        subtitle = subtitle,
        badgeText = "${bookings.size}",
        initiallyExpanded = false
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            bookings.sortedByDescending { it.dateKey }.take(MAX_PAYPAL_REVIEW_ROWS).forEach { tx ->
                Column(modifier = Modifier.fillMaxWidth().testTag("paypal_review_${tx.id}")) {
                    Text(
                        "${DateUtils.formatDateGerman(tx.dateKey)} · ${tx.merchantName} · ${CurrencyUtils.formatEuro(tx.amountCents)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onResolve(listOf(tx), true) }) { Text(yesLabel) }
                        TextButton(onClick = { onResolve(listOf(tx), false) }) { Text(noLabel) }
                    }
                }
            }
            if (bookings.size > MAX_PAYPAL_REVIEW_ROWS) {
                Text(
                    "${bookings.size - MAX_PAYPAL_REVIEW_ROWS} weitere erscheinen danach.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (bookings.size > 1) {
                FilledTonalButton(
                    onClick = { onResolve(bookings, true) },
                    modifier = Modifier.fillMaxWidth().testTag("paypal_review_all_$yesLabel")
                ) { Text("Alle ${bookings.size}: $yesLabel") }
            }
        }
    }
}

@Composable
internal fun ContractDeadlineWarningsCard(
    warnings: List<ContractDeadlineWarning>,
    onMarkCancelled: (Long) -> Unit,
    onExtendNextCycle: (Long) -> Unit
) {
    val ext = LocalFinanceColors.current
    FinanceCard(modifier = Modifier.testTag("contract_deadline_warnings_card")) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Alarm,
                contentDescription = null,
                tint = if (warnings.any { it.isUrgent }) ext.negative else ext.warning,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text("Kündigungswecker", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(
                    text = "${warnings.size} Vertrag${if (warnings.size == 1) "" else "e"} kurz vor Kündigungsschluss",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            warnings.forEach { w ->
                val tone = if (w.isUrgent) ext.negative else ext.warning
                val daysText = when (w.daysUntilDeadline) {
                    0 -> "Heute letzter Kündigungstag!"
                    1 -> "Noch 1 Tag zum Kündigen"
                    else -> "Noch ${w.daysUntilDeadline} Tage zum Kündigen"
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tone.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = w.item.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${CurrencyUtils.formatEuro(w.item.monthlyEquivalentCents())}/Monat",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                        Text(
                            text = "$daysText (bis ${DateUtils.formatDateGerman(w.deadlineDateKey)} · Laufzeit bis ${w.item.contractEndDate})",
                            style = MaterialTheme.typography.bodySmall,
                            color = tone,
                            fontWeight = FontWeight.Medium
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onMarkCancelled(w.item.id) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("deadline_mark_cancelled_${w.item.id}")
                            ) {
                                Text("Ist gekündigt", maxLines = 1)
                            }
                            FilledTonalButton(
                                onClick = { onExtendNextCycle(w.item.id) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("deadline_extend_${w.item.id}")
                            ) {
                                Text("Behalten / Verlängert", maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OpenIouOverviewCard(
    openItems: List<OpenIouItem>,
    onOpenLentMoney: () -> Unit,
    onOpenSettleDialog: (OpenIouItem) -> Unit,
    onQuickLinkRepayment: (OpenIouItem, TransactionEntity) -> Unit
) {
    val ext = LocalFinanceColors.current
    val totalOpenCents = openItems.sumOf { it.share.amountCents }
    FinanceCard(onClick = onOpenLentMoney, modifier = Modifier.testTag("overview_open_ious_card")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Groups,
                    contentDescription = null,
                    tint = ext.accentText,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text("Verliehenes Geld", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        text = if (openItems.isEmpty()) "Alles zurückbekommen · Liste öffnen" else "${openItems.size} × noch offen · Liste öffnen",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = CurrencyUtils.formatEuro(totalOpenCents),
                style = MaterialTheme.typography.titleMedium,
                color = ext.accentText,
                fontWeight = FontWeight.Bold
            )
        }
        if (openItems.isNotEmpty()) Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            openItems.forEach { item ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.share.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${item.expenseTx.merchantName} · ${DateUtils.formatDateGerman(item.expenseTx.dateKey)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = CurrencyUtils.formatEuro(item.share.amountCents),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        val suggested = item.suggestedRepaymentTx
                        if (suggested != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Passender Eingang: ${suggested.merchantName} (+${CurrencyUtils.formatEuro(suggested.amountCents)})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ext.positive,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(6.dp))
                                FilledTonalButton(
                                    onClick = { onQuickLinkRepayment(item, suggested) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("overview_iou_quick_link_${item.share.id}")
                                ) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Verknüpfen", style = MaterialTheme.typography.labelMedium)
                                }
                                TextButton(onClick = { onOpenSettleDialog(item) }) {
                                    Text("Mehr", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                OutlinedButton(
                                    onClick = { onOpenSettleDialog(item) },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.testTag("overview_iou_settle_${item.share.id}")
                                ) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Zurückbekommen", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
