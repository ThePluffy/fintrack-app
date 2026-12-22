package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.InsuranceStatus
import com.example.domain.BarSegment
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.MonthlyTrendPoint
import com.example.ui.components.CategoryIconBadge
import com.example.ui.components.ExpandableSectionCard
import com.example.ui.components.FinanceCard
import com.example.ui.components.SectionHeaderRow
import com.example.ui.components.SegmentedFinanceBar
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.MoneyAmountStyle
import com.example.viewmodel.AiAuxiliaryState
import com.example.viewmodel.FinanzKompassUiState
import kotlin.math.max

@Composable
fun ForecastScreen(
    state: FinanzKompassUiState,
    aiState: AiAuxiliaryState,
    onAddAccount: () -> Unit,
    onEditAccount: (AccountEntity) -> Unit,
    onOpenPlanner: () -> Unit,
    onUploadContract: () -> Unit,
    onSubmitLifeAnswers: (Map<String, String>) -> Unit,
    onOpenInsuranceAdoptDialog: (InsuranceCheckEntity) -> Unit,
    onOpenLifeProfile: () -> Unit,
    onTakeOverBalances: () -> Unit = {}
) {
    val ext = LocalFinanceColors.current
    val next = state.nextMonthForecast
    val ytd = state.yearToDate
    val fixedMap = state.fixedExpenseItems.associateBy { it.id }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("forecast_screen"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Wealth & Accounts (all of the user's own accounts)
        item {
            SectionHeaderRow(
                title = "Vermögen & Konten",
                subtitle = "Gesamt: ${CurrencyUtils.formatEuro(state.totalWealthCents)}",
                onAddClick = onAddAccount,
                addContentDescription = "Konto hinzufügen",
                addTestTag = "add_account_btn",
                extraAction = {
                    IconButton(
                        onClick = onTakeOverBalances,
                        modifier = Modifier.testTag("take_over_balances_btn")
                    ) {
                        Icon(
                            Icons.Rounded.Sync,
                            contentDescription = "Kontostände übernehmen",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            )
            FinanceCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (CashDepositMatcher.firstNonCashAccount(state.accounts.map { it.account }) == null) {
                        Text(
                            "Mit + ein Konto anlegen, mit heutigem Kontostand",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    state.accounts.forEachIndexed { idx, accSummary ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onEditAccount(accSummary.account) }
                                .padding(vertical = 4.dp)
                                .testTag("account_row_${accSummary.account.id}"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CategoryIconBadge(
                                iconKey = accSummary.account.iconKey,
                                colorHex = accSummary.account.colorHex,
                                size = 36.dp,
                                iconSize = 18.dp
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = accSummary.account.name,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = AccountType.labelGerman(accSummary.account.accountType),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (accSummary.upcomingDebitCents > 0L) {
                                    Text(
                                        text = "PayPal bucht noch ${CurrencyUtils.formatEuro(accSummary.upcomingDebitCents)} ab",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.testTag("account_upcoming_debit_${accSummary.account.id}")
                                    )
                                }
                            }
                            Text(
                                text = CurrencyUtils.formatEuro(accSummary.balanceCents),
                                style = MoneyAmountStyle,
                                color = if (accSummary.balanceCents < 0L) ext.negative else MaterialTheme.colorScheme.onSurface
                            )
                            IconButton(onClick = { onEditAccount(accSummary.account) }) {
                                Icon(Icons.Rounded.Edit, contentDescription = "Konto & Kontostand bearbeiten", modifier = Modifier.size(18.dp))
                            }
                        }
                        if (idx < state.accounts.lastIndex) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }

        // Prominent What-If Planner Sandbox entry card
        item {
            FinanceCard(onClick = onOpenPlanner) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_planner_card"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CategoryIconBadge("trending_up", "#857AF5", size = 44.dp, iconSize = 22.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Was-wäre-wenn-Planer", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Fixkosten, Einnahmen oder Budgets simulieren",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "Planer öffnen",
                        tint = ext.accentText
                    )
                }
            }
        }

        // Trends Chart (6 Months Income vs Expense)
        item {
            FinanceCard {
                Text("Trends (letzte 6 Monate)", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("■ Einnahmen", style = MaterialTheme.typography.labelSmall, color = ext.positive)
                    Text("■ Ausgaben", style = MaterialTheme.typography.labelSmall, color = ext.fixedCost)
                }
                Spacer(Modifier.height(12.dp))
                TrendsBarChart(points = state.trends)
            }
        }

        // Next Month Forecast
        item {
            FinanceCard {
                Text(
                    text = "Prognose für ${DateUtils.formatMonthYearGerman(next.nextYearMonth)}",
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(Modifier.height(10.dp))
                val forecastSegments = buildList {
                    if (next.expectedFixedExpensesCents > 0L) {
                        add(BarSegment("nf_fix", "Fixkosten", next.expectedFixedExpensesCents, "#857AF5", 2))
                    }
                    if (next.expectedBudgetsCents > 0L) {
                        add(BarSegment("nf_bud", "Budgets", next.expectedBudgetsCents, "#F59E0B", 1))
                    }
                    if (next.expectedSpreadCents > 0L) {
                        add(BarSegment("nf_spread", "Verteilte Ausgaben", next.expectedSpreadCents, "#94A3B8", 3))
                    }
                    if (next.expectedFreeCents > 0L) {
                        add(BarSegment("nf_free", "Frei", next.expectedFreeCents, "#34D3C5", 0))
                    }
                }
                SegmentedFinanceBar(segments = forecastSegments, onSegmentClick = null)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Erwartete Einnahmen", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(CurrencyUtils.formatEuro(next.expectedIncomeCents), style = MoneyAmountStyle, color = ext.positive)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Voraussichtlich übrig", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        CurrencyUtils.formatEuro(next.expectedFreeCents),
                        style = MoneyAmountStyle,
                        color = if (next.expectedFreeCents < 0L) ext.negative else ext.freeMoney
                    )
                }
            }
        }

        // Collapsible Jahresübersicht Stand: heute (incl. Überschuss / Fehlbetrag)
        item {
            val ytdNetLabel = if (ytd.isSurplus) "Überschuss" else "Fehlbetrag"
            val ytdNetColor = if (ytd.isSurplus) ext.positive else ext.negative
            val ytdNetFormatted = CurrencyUtils.formatEuro(ytd.netBalanceCents, showPlus = ytd.netBalanceCents > 0L)
            ExpandableSectionCard(
                title = "Jahresübersicht ${ytd.year}",
                subtitle = "Stand: heute · $ytdNetLabel: $ytdNetFormatted",
                initiallyExpanded = false
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    YtdRow("Fixkosten", ytd.fixedCostsCents, ext.negative)
                    YtdRow("Feste Einnahmen", ytd.fixedIncomeCents, ext.positive)
                    YtdRow("Laufende Ausgaben", ytd.ongoingExpensesCents, MaterialTheme.colorScheme.onSurface)
                    YtdRow("Laufende Einnahmen", ytd.ongoingIncomeCents, ext.positive)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ytd_net_balance_row"),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = ytdNetLabel,
                            style = MaterialTheme.typography.titleSmall,
                            color = ytdNetColor,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = ytdNetFormatted,
                            style = MoneyAmountStyle,
                            color = ytdNetColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        // Collapsible Versicherungscheck + Life-Situation AI Q&A
        item {
            val coveredCount = state.insuranceChecks.count { it.status == InsuranceStatus.COVERED }
            ExpandableSectionCard(
                title = "Versicherungscheck & Lebenssituation",
                subtitle = "$coveredCount von ${state.insuranceChecks.size} abgedeckt · Tarif-Check in den Einstellungen",
                initiallyExpanded = aiState.missingLifeQuestions.isNotEmpty()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (state.settings.aiFeaturesEnabled) Button(
                            onClick = onUploadContract,
                            enabled = !aiState.isAnalyzingContract,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("forecast_upload_contract_btn")
                        ) {
                            if (aiState.isAnalyzingContract) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Lese Vertrag…")
                            } else {
                                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Vertrag hochladen", maxLines = 1)
                            }
                        }
                        OutlinedButton(onClick = onOpenLifeProfile) {
                            Text("Profil")
                        }
                    }

                    Text(
                        text = "Unverbindliche KI-Einschätzung, keine Finanz- oder Versicherungsberatung",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    aiState.contractUploadError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                    }

                    aiState.contractCheckError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                    }

                    aiState.contractCheckSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        ) {
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    // Dynamic follow-up questions when AI needs life-situation details!
                    if (aiState.missingLifeQuestions.isNotEmpty()) {
                        val answerMap = remember(aiState.missingLifeQuestions) { mutableStateMapOf<String, String>() }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "Kurze Rückfragen für eine genauere Einschätzung:",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ext.accentText
                                )
                                aiState.missingLifeQuestions.forEach { q ->
                                    OutlinedTextField(
                                        value = answerMap[q.key].orEmpty(),
                                        onValueChange = { answerMap[q.key] = it },
                                        label = { Text(q.question) },
                                        placeholder = { if (q.placeholder.isNotBlank()) Text(q.placeholder) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                                Button(
                                    onClick = { onSubmitLifeAnswers(answerMap.toMap()) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Antworten speichern & neu prüfen")
                                }
                            }
                        }
                    }

                    state.insuranceChecks.forEach { ins ->
                        val linkedFixed = ins.linkedFixedItemId?.let { fixedMap[it] }
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        if (ins.status == InsuranceStatus.COVERED) {
                                            Icon(
                                                Icons.Rounded.CheckCircle,
                                                contentDescription = "Abgedeckt",
                                                tint = ext.positive,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                        }
                                        Text(ins.insuranceType, style = MaterialTheme.typography.titleSmall)
                                    }
                                    FilledTonalButton(
                                        onClick = { onOpenInsuranceAdoptDialog(ins) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            if (linkedFixed != null) "Gekoppelt" else "Als Fixposten",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                                Text(
                                    text = if (linkedFixed != null) {
                                        "Verknüpft mit ${linkedFixed.title} (${CurrencyUtils.formatEuro(linkedFixed.monthlyEquivalentCents())}/Monat)"
                                    } else {
                                        ins.description
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (ins.aiAssessment.isNotBlank() &&
                                    (ins.status == InsuranceStatus.REVIEW_NEEDED || ins.aiSavingsHintCents > 0L)
                                ) {
                                    Text(
                                        text = ins.aiAssessment,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = ext.accentText
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun YtdRow(label: String, cents: Long, color: androidx.compose.ui.graphics.Color) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(CurrencyUtils.formatEuro(cents), style = MoneyAmountStyle, color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun TrendsBarChart(points: List<MonthlyTrendPoint>) {
    val ext = LocalFinanceColors.current
    val maxVal = max(1L, points.maxOfOrNull { max(it.incomeCents, it.expenseCents) } ?: 1L)

    Column(modifier = Modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(120.dp)
        ) {
            if (points.isEmpty()) return@Canvas
            val groupWidth = size.width / points.size.toFloat()
            val barWidth = (groupWidth * 0.28f).coerceIn(8.dp.toPx(), 18.dp.toPx())
            val gap = 4.dp.toPx()

            points.forEachIndexed { idx, pt ->
                val centerX = groupWidth * idx + groupWidth / 2f
                val incHeight = (pt.incomeCents.toFloat() / maxVal.toFloat()) * (size.height - 8.dp.toPx())
                val expHeight = (pt.expenseCents.toFloat() / maxVal.toFloat()) * (size.height - 8.dp.toPx())

                drawRoundRect(
                    color = ext.positive,
                    topLeft = Offset(centerX - barWidth - gap / 2f, size.height - incHeight),
                    size = Size(barWidth, incHeight.coerceAtLeast(3.dp.toPx())),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                )
                drawRoundRect(
                    color = ext.fixedCost,
                    topLeft = Offset(centerX + gap / 2f, size.height - expHeight),
                    size = Size(barWidth, expHeight.coerceAtLeast(3.dp.toPx())),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            points.forEach { pt ->
                Text(
                    text = pt.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
