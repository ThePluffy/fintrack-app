package com.example.domain

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToLong

/**
 * The what-if planner: monthly result with recommendations and the multi-month projection against the baseline.
 * Uses no other calculation object.
 */
object PlannerCalculations {

    fun computePlannerResult(allItems: List<PlannerItem>, yearMonth: String? = null): PlannerResult {
        // The monthly result is about [yearMonth]: items that start later or already ended don't count there
        val items = if (yearMonth == null) allItems else allItems.filter { it.isActiveInMonth(yearMonth) || !it.isEnabled }
        val income = items.filter { it.isIncome }.sumOf { it.effectiveCents }
        val fixed = items.filter { !it.isIncome && !it.isBudget }.sumOf { it.effectiveCents }
        val budgets = items.filter { it.isBudget }.sumOf { it.effectiveCents }
        val net = income - fixed - budgets
        val inDeficit = net < 0L

        val recs = mutableListOf<String>()
        if (inDeficit) {
            val topFixed = items.filter { !it.isIncome && !it.isBudget && it.isEnabled }
                .maxByOrNull { it.effectiveCents }
            if (topFixed != null && income > 0 && topFixed.effectiveCents > income * 0.4) {
                recs.add("${topFixed.title} macht über 40 % deiner Einnahmen aus – prüfe Kostenteilung (z. B. :2) oder günstigere Alternativen.")
            } else {
                recs.add("Fixkosten oder Budgets sind um ${CurrencyUtils.formatEuro(-net)} zu hoch für die geplanten Einnahmen.")
            }
            if (budgets > 0 && budgets >= -net) {
                recs.add("Alternativ könntest du variable Budgets um ${CurrencyUtils.formatEuro(-net)} reduzieren oder Zusatzeinkommen einplanen.")
            } else {
                recs.add("Zusätzliche Einnahmen (z. B. Nebenjob/Gehaltsanpassung) von mindestens ${CurrencyUtils.formatEuro(-net)} monatlich gleichen das Minus aus.")
            }
        } else if (income > 0) {
            val savingsRate = ((net.toDouble() / income.toDouble()) * 100.0).roundToLong()
            recs.add("Starkes Ergebnis: Du bleibst ${CurrencyUtils.formatEuro(net)} im Plus (Sparquote ca. $savingsRate %).")
        } else {
            recs.add("Füge Einnahmen, Fixkosten oder Budgets hinzu, um deine persönliche Prognose zu simulieren.")
        }

        return PlannerResult(
            totalIncomeCents = income,
            totalFixedExpensesCents = fixed,
            totalBudgetsCents = budgets,
            netBalanceCents = net,
            isInDeficit = inDeficit,
            recommendations = recs
        )
    }

    /**
     * Multi-month projection for the What-If Planner comparing simulated items against the unmodified baseline
     * over [horizonMonths] (starting from [startingWealthCents] at [startYearMonth]).
     */
    fun computePlannerProjection(
        startYearMonth: String,
        startingWealthCents: Long,
        simulatedItems: List<PlannerItem>,
        baselineItems: List<PlannerItem> = emptyList(),
        horizonMonths: Int = 12
    ): PlannerProjection {
        val safeHorizon = horizonMonths.coerceIn(1, 60)
        val points = mutableListOf<PlannerMonthPoint>()
        var simCum = startingWealthCents
        var baseCum = startingWealthCents

        points.add(
            PlannerMonthPoint(
                monthOffset = 0,
                yearMonth = startYearMonth,
                shortLabel = "Start",
                simulatedIncomeCents = 0L,
                simulatedExpensesCents = 0L,
                simulatedNetCents = 0L,
                simulatedCumulativeCents = startingWealthCents,
                baselineNetCents = 0L,
                baselineCumulativeCents = startingWealthCents
            )
        )

        for (offset in 1..safeHorizon) {
            val ym = DateUtils.addMonths(startYearMonth, offset)
            val simInc = simulatedItems.filter { it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val simExp = simulatedItems.filter { !it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val simNet = simInc - simExp
            simCum += simNet

            val baseInc = baselineItems.filter { it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val baseExp = baselineItems.filter { !it.isIncome && it.isActiveInMonth(ym) }.sumOf { it.effectiveCents }
            val baseNet = if (baselineItems.isEmpty()) simNet else (baseInc - baseExp)
            baseCum += baseNet

            points.add(
                PlannerMonthPoint(
                    monthOffset = offset,
                    yearMonth = ym,
                    shortLabel = DateUtils.formatShortMonthYear(ym),
                    simulatedIncomeCents = simInc,
                    simulatedExpensesCents = simExp,
                    simulatedNetCents = simNet,
                    simulatedCumulativeCents = simCum,
                    baselineNetCents = baseNet,
                    baselineCumulativeCents = baseCum
                )
            )
        }

        val hasDiff = baselineItems.isNotEmpty() && points.any {
            it.simulatedCumulativeCents != it.baselineCumulativeCents || it.simulatedNetCents != it.baselineNetCents
        }
        return PlannerProjection(
            startYearMonth = startYearMonth,
            startingWealthCents = startingWealthCents,
            horizonMonths = safeHorizon,
            points = points,
            hasBaselineDifference = hasDiff
        )
    }

    /** Planner items of a saved scenario as JSON. */
    fun itemsToJson(items: List<PlannerItem>): String = JSONArray().apply {
        items.forEach { item ->
            put(JSONObject().apply {
                put("id", item.id); put("title", item.title); put("amountCents", item.amountCents)
                put("divisor", item.divisor); put("isIncome", item.isIncome); put("isBudget", item.isBudget)
                put("isEnabled", item.isEnabled); put("startYearMonth", item.startYearMonth)
                put("endYearMonth", item.endYearMonth)
            })
        }
    }.toString()

    /** Planner items of a saved scenario; entries that can't be read are left out. */
    fun itemsFromJson(json: String): List<PlannerItem> {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val o = array.optJSONObject(index) ?: return@mapNotNull null
            val title = o.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            PlannerItem(
                id = o.optString("id").ifBlank { "custom_$index" },
                title = title,
                amountCents = o.optLong("amountCents"),
                divisor = o.optInt("divisor", 1).coerceIn(1, 12),
                isIncome = o.optBoolean("isIncome"),
                isBudget = o.optBoolean("isBudget"),
                isEnabled = o.optBoolean("isEnabled", true),
                startYearMonth = o.optString("startYearMonth"),
                endYearMonth = o.optString("endYearMonth")
            )
        }
    }
}
