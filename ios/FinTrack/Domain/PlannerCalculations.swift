import Foundation

/// The what-if planner: monthly result with recommendations and the projection against the baseline.
enum PlannerCalculations {
    static func computePlannerResult(_ allItems: [PlannerItem], _ yearMonth: String? = nil) -> PlannerResult {
        // Items that start later or already ended don't count in the month
        let items = yearMonth.map { ym in allItems.filter { $0.isActiveInMonth(ym) || !$0.isEnabled } } ?? allItems
        let income = items.filter(\.isIncome).sumOf { $0.effectiveCents }
        let fixed = items.filter { !$0.isIncome && !$0.isBudget }.sumOf { $0.effectiveCents }
        let budgets = items.filter(\.isBudget).sumOf { $0.effectiveCents }
        let net = income - fixed - budgets
        let missing = CurrencyUtils.formatEuro(-net)
        var recs: [String] = []
        if net < 0 {
            let top = items.filter { !$0.isIncome && !$0.isBudget && $0.isEnabled }.maxBy { $0.effectiveCents }
            if let top, income > 0, Double(top.effectiveCents) > Double(income) * 0.4 {
                recs.append("\(top.title) macht über 40 % deiner Einnahmen aus – prüfe Kostenteilung (z. B. :2) oder günstigere Alternativen.")
            } else {
                recs.append("Fixkosten oder Budgets sind um \(missing) zu hoch für die geplanten Einnahmen.")
            }
            if budgets > 0 && budgets >= -net {
                recs.append("Alternativ könntest du variable Budgets um \(missing) reduzieren oder Zusatzeinkommen einplanen.")
            } else {
                recs.append("Zusätzliche Einnahmen (z. B. Nebenjob/Gehaltsanpassung) von mindestens \(missing) monatlich gleichen das Minus aus.")
            }
        } else if income > 0 {
            let rate = kRound(Double(net) / Double(income) * 100)
            recs.append("Starkes Ergebnis: Du bleibst \(CurrencyUtils.formatEuro(net)) im Plus (Sparquote ca. \(rate) %).")
        } else {
            recs.append("Füge Einnahmen, Fixkosten oder Budgets hinzu, um deine persönliche Prognose zu simulieren.")
        }
        return PlannerResult(
            totalIncomeCents: income, totalFixedExpensesCents: fixed, totalBudgetsCents: budgets, netBalanceCents: net,
            isInDeficit: net < 0, recommendations: recs)
    }

    static func computePlannerProjection(
        startYearMonth: String, startingWealthCents: Int, simulatedItems: [PlannerItem], baselineItems: [PlannerItem] = [], horizonMonths: Int = 12
    ) -> PlannerProjection {
        let horizon = horizonMonths.coerceIn(1, 60)
        var sim = startingWealthCents, base = startingWealthCents
        var points = [PlannerMonthPoint(
            monthOffset: 0, yearMonth: startYearMonth, shortLabel: "Start", simulatedIncomeCents: 0, simulatedExpensesCents: 0,
            simulatedNetCents: 0, simulatedCumulativeCents: sim, baselineNetCents: 0, baselineCumulativeCents: base)]
        func total(_ items: [PlannerItem], _ income: Bool, _ ym: String) -> Int {
            items.filter { $0.isIncome == income && $0.isActiveInMonth(ym) }.sumOf { $0.effectiveCents }
        }
        for offset in 1...horizon {
            let ym = DateUtils.addMonths(startYearMonth, offset)
            let inc = total(simulatedItems, true, ym), exp = total(simulatedItems, false, ym)
            let baseNet = baselineItems.isEmpty ? inc - exp : total(baselineItems, true, ym) - total(baselineItems, false, ym)
            sim += inc - exp
            base += baseNet
            points.append(PlannerMonthPoint(
                monthOffset: offset, yearMonth: ym, shortLabel: DateUtils.formatShortMonthYear(ym), simulatedIncomeCents: inc,
                simulatedExpensesCents: exp, simulatedNetCents: inc - exp, simulatedCumulativeCents: sim, baselineNetCents: baseNet,
                baselineCumulativeCents: base))
        }
        let hasDiff = !baselineItems.isEmpty && points.contains {
            $0.simulatedCumulativeCents != $0.baselineCumulativeCents || $0.simulatedNetCents != $0.baselineNetCents
        }
        return PlannerProjection(
            startYearMonth: startYearMonth, startingWealthCents: startingWealthCents, horizonMonths: horizon, points: points,
            hasBaselineDifference: hasDiff)
    }
}
