import Foundation

/// The overview of a month: income, fixed costs, budgets and free money with the bar segments and the daily allowance.
enum OverviewCalculations {
    private static let MAX_INDIVIDUAL_BUDGET_SEGMENTS = 4
    private typealias Net = MonthlyTotalCalculations.CategoryPeriodNet

    static func computePlannedFreeMoneySummary(
        selectedYearMonth: String, fixedItems: [FixedItemEntity], overview: OverviewSummary, budgets: [BudgetEntity] = [],
        allocations: [BudgetAllocationEntity] = []
    ) -> PlannedFreeMoneySummary {
        func planned(_ type: String) -> Int {
            fixedItems.filter { $0.type == type && FixedItemCalculations.isFixedItemActiveInMonth($0, selectedYearMonth) }
                .sumOf { $0.monthlyEquivalentCents() }
        }
        let monthly = budgets.filter { $0.period == BudgetPeriod.MONTHLY }
        return PlannedFreeMoneySummary(
            plannedFixedIncomeCents: planned(FixedItemType.INCOME), plannedFixedExpensesCents: planned(FixedItemType.EXPENSE),
            plannedMonthlyBudgetsCents: monthly.sumOf { $0.limitCents },
            extraAllocatedMonthlyCents: allocations.filter { a in
                monthly.contains { BudgetCalculations.allocationAppliesTo(a, $0, selectedYearMonth) }
            }.sumOf { $0.amountCents },
            budgetSpentCents: overview.budgetSpentCents, unbudgetedSpentCents: overview.unbudgetedVariableExpensesCents,
            excessRefundCents: overview.unbudgetedExcessRefundCents)
    }

    static func computeOverviewSummary(
        selectedYearMonth: String, financialMonthStartDay: Int, fixedItems: [FixedItemEntity], budgets: [BudgetEntity],
        categories: [CategoryEntity], transactions: [TransactionEntity], allocations: [BudgetAllocationEntity],
        todayDateKey: Int = DateUtils.currentDateKey(), iouShares: [IouShareEntity] = []
    ) -> OverviewSummary {
        typealias M = MonthlyTotalCalculations
        let remainingDays = DateUtils.remainingDaysInFinancialMonth(
            selectedYearMonth, financialMonthStartDay: financialMonthStartDay, todayDateKey: todayDateKey)
        let nets = M.computeMonthlyVariableCategoryNets(selectedYearMonth, transactions, categories, budgets, iouShares)
        let income = M.computeMonthlyFixedIncomeCents(selectedYearMonth, fixedItems, transactions) + nets.values.sumOf { $0.netIncomeCents }
        let fixedExp = M.computeMonthlyFixedExpensesCents(selectedYearMonth, fixedItems, transactions)
        let progress = BudgetCalculations.computeBudgetProgressList(
            budgets: budgets.filter { $0.period == BudgetPeriod.MONTHLY }, categories: categories, transactions: transactions,
            allocations: allocations, selectedYearMonth: selectedYearMonth, iouShares: iouShares)
        let budgetSpent = progress.sumOf { $0.netSpentCents }
        let outside = spendingOutsideBudgets(nets, Set(progress.map(\.budget.categoryId)))
        let available = income - fixedExp - budgetSpent - outside.signedNetCents + outside.budgetedExcessRefundCents

        // Net annual-category expenses in the month (informational badge only)
        let annualNets = M.annualCategoryNets(.month(selectedYearMonth), transactions, iouShares, M.annualScopedCategoryIds(categories, budgets))
        let spentBudgets = progress.filter { $0.netSpentCents > 0 }
        let segments = barSegments(fixedExp, spentBudgets, outside, available)
        return OverviewSummary(
            selectedYearMonth: selectedYearMonth, remainingDays: remainingDays, totalMonthlyIncomeCents: income,
            fixedExpensesCents: fixedExp, budgetSpentCents: budgetSpent, unbudgetedVariableExpensesCents: outside.netCents,
            availableCents: available, segments: segments,
            annualCategoryExpensesInMonthCents: M.signedNetExpenseCents(annualNets.values).atLeast(0),
            annualCategoryIdsInMonth: Set(annualNets.keys.map(Optional.some)),
            variableCategoryIds: segments.filter { $0.id != "fixed" && $0.id != "free" }.reduce(into: []) { $0.formUnion($1.categoryIds) },
            variableExpenseSegments: variableExpenseSegments(spentBudgets, outside),
            unbudgetedExcessRefundCents: outside.allExcessRefundCents,
            dailyAvailableCents: dailyAllowanceCents(
                selectedYearMonth, remainingDays, available, fixedItems, todayDateKey, financialMonthStartDay))
    }

    private struct SpendingOutsideBudgets {
        /// Unbudgeted net expenses minus unbudgeted refunds beyond expenses; negative when those refunds are larger.
        var signedNetCents: Int
        var categoryIds: Set<Int?>
        /// Refunds beyond the expenses of budgeted categories.
        var budgetedExcessRefundCents: Int
        var netCents: Int { signedNetCents.atLeast(0) }
        var allExcessRefundCents: Int { (-signedNetCents).atLeast(0) + budgetedExcessRefundCents }
    }

    private static func spendingOutsideBudgets(_ nets: [Int?: Net], _ budgeted: Set<Int>) -> SpendingOutsideBudgets {
        func isBudgeted(_ id: Int?) -> Bool { id.map(budgeted.contains) ?? false }
        let outside = nets.filter { !isBudgeted($0.key) }.values
        return SpendingOutsideBudgets(
            signedNetCents: MonthlyTotalCalculations.signedNetExpenseCents(outside),
            categoryIds: Set(outside.filter { $0.netExpenseCents > 0 || $0.excessRefundCents > 0 }.map(\.categoryId)),
            budgetedExcessRefundCents: nets.filter { isBudgeted($0.key) }.values.sumOf { $0.excessRefundCents })
    }

    private static func barSegments(
        _ fixedExp: Int, _ spentBudgets: [BudgetProgress], _ outside: SpendingOutsideBudgets, _ available: Int
    ) -> [BarSegment] {
        var segments: [BarSegment] = []
        if fixedExp > 0 { segments.append(BarSegment(id: "fixed", label: "Fixkosten", amountCents: fixedExp, colorHex: "#857AF5", targetTab: 2)) }
        // Only money that is really spent; the unspent rest of a budget is still part of "Frei"
        segments += spentBudgets.prefix(MAX_INDIVIDUAL_BUDGET_SEGMENTS).map(budgetSegment)
        let rest = spentBudgets.dropFirst(MAX_INDIVIDUAL_BUDGET_SEGMENTS)
        let other = rest.sumOf { $0.netSpentCents } + outside.netCents
        if other > 0 {
            let restIds = Set(rest.map { Optional($0.budget.categoryId) })
            segments.append(BarSegment(
                id: "other", label: "Weitere Ausgaben", amountCents: other, colorHex: "#F59E0B", targetTab: 3,
                categoryIds: outside.netCents > 0 ? restIds.union(outside.categoryIds) : restIds))
        }
        if available > 0 { segments.append(BarSegment(id: "free", label: "Frei", amountCents: available, colorHex: "#34D3C5", targetTab: 1)) }
        return segments
    }

    private static func variableExpenseSegments(_ spentBudgets: [BudgetProgress], _ outside: SpendingOutsideBudgets) -> [BarSegment] {
        let s = spentBudgets.sortedByKeyDescending { $0.netSpentCents }.map(budgetSegment)
        if outside.netCents <= 0 { return s }
        return s + [BarSegment(
            id: "unbudgeted", label: "Weitere Ausgaben", amountCents: outside.netCents, colorHex: "#94A3B8", targetTab: 3,
            categoryIds: outside.categoryIds)]
    }
    private static func budgetSegment(_ p: BudgetProgress) -> BarSegment {
        BarSegment(
            id: "budget_\(p.budget.id)", label: p.budget.name, amountCents: p.netSpentCents, colorHex: p.budget.colorHex, targetTab: 3,
            targetBudgetId: p.budget.id, categoryIds: [p.budget.categoryId])
    }

    /// Free money per day left in the financial month, today included: 0 for past months and when nothing is free.
    private static func dailyAllowanceCents(
        _ selected: String, _ remainingDays: Int, _ available: Int, _ fixedItems: [FixedItemEntity], _ today: Int, _ startDay: Int
    ) -> Int {
        let todayYm = yearMonthOfDateKey(today)
        if selected < todayYm { return 0 }
        let isCurrent = selected == todayYm
        let days = (isCurrent ? remainingDays + 1 : remainingDays).atLeast(1)
        let money = isCurrent ? available + financialPeriodFixedAdjustment(fixedItems, today, startDay) : available
        return money <= 0 ? 0 : kRound(Double(money) / Double(days))
    }
    private static func yearMonthOfDateKey(_ k: Int) -> String { DateUtils.formatYearMonthKey(k / 10000, (k / 100) % 100) }

    /// Correction of the calendar month's free money to the financial period (month start other than the 1st):
    /// Fixposten belong to the period in which they are due.
    static func financialPeriodFixedAdjustment(_ fixedItems: [FixedItemEntity], _ todayDateKey: Int, _ startDay: Int) -> Int {
        let start = startDay.coerceIn(1, 28)
        if start == 1 { return 0 }
        let todayYm = yearMonthOfDateKey(todayDateKey)
        func signed(_ i: FixedItemEntity) -> Int { i.type == FixedItemType.INCOME ? i.monthlyEquivalentCents() : -i.monthlyEquivalentCents() }
        if todayDateKey % 100 < start {
            return -fixedItems.filter { FixedItemCalculations.isFixedItemActiveInMonth($0, todayYm) && $0.dayOfMonth >= start }.sumOf(signed)
        }
        let nextYm = DateUtils.addMonths(todayYm, 1)
        return fixedItems.filter { FixedItemCalculations.isFixedItemActiveInMonth($0, nextYm) && $0.dayOfMonth < start }.sumOf(signed)
    }
}
