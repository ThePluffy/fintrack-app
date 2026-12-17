import Foundation

/// Budget progress, reallocations (Umlegungen), category order by usage and the filter for AI budget suggestions.
enum BudgetCalculations {
    static func sortCategoriesByUsage(_ categories: [CategoryEntity], _ transactions: [TransactionEntity]) -> [CategoryEntity] {
        var usage: [Int: Int] = [:]
        for t in transactions where !t.isHidden { if let c = t.categoryId { usage[c, default: 0] += 1 } }
        func sorted(_ group: [CategoryEntity]) -> [CategoryEntity] {
            group.sortedStable {
                compare(usage[$1.id] ?? 0, usage[$0.id] ?? 0).then(compare($0.sortOrder, $1.sortOrder))
                    .then(compare($0.name.lowercased(), $1.name.lowercased()))
            }.enumerated().map { i, c in c.copy { $0.sortOrder = i } }
        }
        return sorted(categories.filter { !$0.isIncome }) + sorted(categories.filter(\.isIncome))
    }

    /// Whether a reallocation raises the budget in the month: an annual budget all year, a monthly one only in its target
    /// month (without one: the month it was made, or January when that lies in another year).
    static func allocationAppliesTo(_ alloc: BudgetAllocationEntity, _ budget: BudgetEntity, _ yearMonth: String) -> Bool {
        if alloc.budgetId != budget.id || alloc.year != DateUtils.yearOf(yearMonth) { return false }
        if budget.period == BudgetPeriod.ANNUAL { return true }
        if alloc.targetYearMonth.isNotBlank { return alloc.targetYearMonth == yearMonth }
        let made = DateUtils.yearMonthOfMillis(alloc.createdAt)
        return (DateUtils.yearOf(made) == alloc.year ? made : DateUtils.formatYearMonthKey(alloc.year, 1)) == yearMonth
    }

    /// Progress per budget for the month (or the full year for annual budgets). Fixed costs don't count against budgets.
    static func computeBudgetProgressList(
        budgets: [BudgetEntity], categories: [CategoryEntity], transactions: [TransactionEntity],
        allocations: [BudgetAllocationEntity], selectedYearMonth: String, iouShares: [IouShareEntity] = []
    ) -> [BudgetProgress] {
        let visible = transactions.filter { !$0.isHidden }
        let (fronted, repaid) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, visible)
        let shares = BookingImpactCalculations.buildRefundShares(visible)
        let catMap = categories.associateBy { $0.id }
        let year = DateUtils.yearOf(selectedYearMonth)
        let byCategory = Dictionary(grouping: visible.filter { $0.fixedItemId == nil && $0.categoryId != nil }) { $0.categoryId! }

        return budgets.map { budget in
            let extra = allocations.filter { allocationAppliesTo($0, budget, selectedYearMonth) }.sumOf { $0.amountCents }
            let monthly = budget.period == BudgetPeriod.MONTHLY
            var spent = 0, refunded = 0
            for tx in byCategory[budget.categoryId] ?? [] {
                switch tx.type {
                case TransactionType.EXPENSE:
                    let f = fronted[tx.id] ?? 0
                    spent += monthly
                        ? BookingImpactCalculations.expenseImpactForMonth(tx, selectedYearMonth, frontedCents: f)
                        : BookingImpactCalculations.expenseImpactForYear(tx, year, frontedCents: f)
                case TransactionType.REFUND:
                    let s = BookingImpactCalculations.refundShareOf(tx, shares)
                    refunded += monthly
                        ? BookingImpactCalculations.refundImpactForMonth(tx, selectedYearMonth, s)
                        : BookingImpactCalculations.refundImpactForYear(tx, year, s)
                case TransactionType.INCOME where !BookingImpactCalculations.isAssignedToSavingsGoal(tx):
                    let r = repaid[tx.id] ?? 0
                    if !monthly {
                        refunded += BookingImpactCalculations.incomeImpactForYear(tx, year, repaidCents: r)
                    } else if tx.incomeAllocationScope != IncomeAllocationScope.ANNUAL {
                        // Income assigned to the annual budget goes to the annual pool, not into this month's budget
                        refunded += BookingImpactCalculations.incomeImpactForMonth(tx, selectedYearMonth, repaidCents: r)
                    }
                default: break
                }
            }
            return BudgetProgress(
                budget: budget, category: catMap[budget.categoryId], baseLimitCents: budget.limitCents, extraAllocatedCents: extra,
                effectiveLimitCents: budget.limitCents + extra, spentCents: spent, refundedCents: refunded)
        }.sortedStable {
            compare($0.category?.sortOrder ?? Int.max, $1.category?.sortOrder ?? Int.max)
                .then(compare($0.budget.name.lowercased(), $1.budget.name.lowercased()))
        }
    }

    static func computeOverdrawnTotalCents(_ list: [BudgetProgress]) -> Int { list.sumOf { $0.overdrawnCents } }

    /// Keeps existing names, supports reallocations, never allows increases income cannot cover, drops no-op suggestions.
    static func filterValidBudgetSuggestions(
        suggestions: [AiBudgetSuggestion], categories: [CategoryEntity], existingBudgets: [BudgetEntity],
        monthlyIncomeCents: Int, monthlyFixedExpensesCents: Int, freeYearMoneyCents: Int = 0
    ) -> [AiBudgetSuggestion] {
        let expenseCategories = categories.filter { !$0.isIncome }
        var headroom = BudgetHeadroom(monthlyIncomeCents - monthlyFixedExpensesCents, existingBudgets, freeYearMoneyCents)
        let candidates = suggestions.compactMap { normalizeSuggestion($0, expenseCategories, existingBudgets) }
        let paired = pairStandaloneChanges(candidates, headroom)
        // Reductions and neutral reallocations before pure increases so freed headroom is always respected
        return acceptWithinHeadroom(paired.sortedByKey { $0.netDelta }, &headroom)
    }

    private struct BudgetCandidate: Copyable2 {
        var sug: AiBudgetSuggestion
        var targetCat: CategoryEntity
        var existingTarget: BudgetEntity?
        var reduceCat: CategoryEntity?
        var period: String
        var targetDelta: Int
        var freedByReduce: Int
        var netDelta: Int { targetDelta - freedByReduce }
        var isPlainIncrease: Bool { !sug.isReallocation && targetDelta > 0 }
    }

    private struct BudgetHeadroom {
        let available: Int
        let freeYearMoneyCents: Int
        let initialMonthly: Int
        let initialAnnual: Int
        var remainingMonthly: Int
        var remainingAnnual: Int
        init(_ available: Int, _ existing: [BudgetEntity], _ freeYear: Int) {
            self.available = available
            freeYearMoneyCents = freeYear
            initialMonthly = available - existing.filter { $0.period == BudgetPeriod.MONTHLY }.sumOf { $0.limitCents }
            initialAnnual = freeYear.atLeast(0) + initialMonthly.atLeast(0) * 12
            remainingMonthly = initialMonthly
            remainingAnnual = initialAnnual
        }
        private func hasMoneyFor(_ period: String) -> Bool {
            period == BudgetPeriod.MONTHLY ? available > 0 : available > 0 || freeYearMoneyCents > 0
        }
        func fitsAlone(_ c: BudgetCandidate) -> Bool {
            hasMoneyFor(c.period) && c.targetDelta <= (c.period == BudgetPeriod.MONTHLY ? initialMonthly : initialAnnual)
        }
        mutating func take(_ c: BudgetCandidate) -> Bool {
            let net = c.netDelta
            let monthly = c.period == BudgetPeriod.MONTHLY
            if net > 0 {
                if !hasMoneyFor(c.period) || net > (monthly ? remainingMonthly : remainingAnnual) { return false }
            } else if c.sug.isReallocation && monthly && net == 0 && available <= 0 {
                return false
            }
            if monthly { remainingMonthly -= net } else { remainingAnnual -= net }
            return true
        }
    }

    private static func matchExpenseCategory(_ raw: String, _ cats: [CategoryEntity]) -> CategoryEntity? {
        let needle = raw.trimmed
        if needle.isEmpty { return nil }
        return cats.first { $0.name.trimmed.equalsIgnoreCase(needle) }
            ?? cats.first { $0.name.containsIgnoreCase(needle) || needle.containsIgnoreCase($0.name) }
    }

    private static func normalizeSuggestion(_ sug: AiBudgetSuggestion, _ cats: [CategoryEntity], _ existing: [BudgetEntity]) -> BudgetCandidate? {
        let reason = sug.reason.trimmed
        if reason.isEmpty || sug.suggestedLimitCents <= 0 { return nil }
        guard let targetCat = matchExpenseCategory(sug.categoryName, cats) else { return nil }
        let period = sug.period.equalsIgnoreCase(BudgetPeriod.ANNUAL) ? BudgetPeriod.ANNUAL : BudgetPeriod.MONTHLY
        func budgetOf(_ cat: CategoryEntity) -> BudgetEntity? { existing.first { $0.categoryId == cat.id && $0.period == period } }
        let existingTarget = budgetOf(targetCat)
        let targetDelta = sug.suggestedLimitCents - (existingTarget?.limitCents ?? 0)
        let plain = BudgetCandidate(
            sug: sug.copy {
                $0.title = existingTarget?.name ?? targetCat.name
                $0.categoryName = targetCat.name
                $0.period = period
                $0.reason = reason
                $0.reduceCategoryName = ""
                $0.reduceToLimitCents = 0
                $0.reduceBudgetTitle = ""
            }, targetCat: targetCat, existingTarget: existingTarget, reduceCat: nil, period: period, targetDelta: targetDelta, freedByReduce: 0)
        if !sug.isReallocation { return abs(targetDelta) >= 100 ? plain : nil }

        guard let reduceCat = matchExpenseCategory(sug.reduceCategoryName, cats), reduceCat.id != targetCat.id,
              let existingReduce = budgetOf(reduceCat) else { return nil }
        let reduceLimit = sug.reduceToLimitCents.atLeast(100)
        let freed = existingReduce.limitCents - reduceLimit
        if freed < 100 || targetDelta < 100 { return nil }
        return plain.copy {
            $0.sug.reduceCategoryName = reduceCat.name
            $0.sug.reduceToLimitCents = reduceLimit
            $0.sug.reduceBudgetTitle = existingReduce.name
            $0.reduceCat = reduceCat
            $0.freedByReduce = freed
        }
    }

    /// Pairs a standalone reduction with a standalone increase that wouldn't fit on its own into one reallocation.
    private static func pairStandaloneChanges(_ candidates: [BudgetCandidate], _ headroom: BudgetHeadroom) -> [BudgetCandidate] {
        var consumed = Set<Int>()
        var paired: [BudgetCandidate] = []
        for (i, increase) in candidates.enumerated() {
            if consumed.contains(i) || !increase.isPlainIncrease || headroom.fitsAlone(increase) { continue }
            guard let j = candidates.indices.first(where: { $0 != i && !consumed.contains($0) && canFund(candidates[$0], increase) }) else { continue }
            consumed.formUnion([i, j])
            paired.append(combine(increase, candidates[j]))
        }
        return paired + candidates.enumerated().filter { !consumed.contains($0.offset) }.map(\.element)
    }
    private static func canFund(_ reducer: BudgetCandidate, _ increase: BudgetCandidate) -> Bool {
        !reducer.sug.isReallocation && reducer.period == increase.period && reducer.existingTarget != nil
            && reducer.targetCat.id != increase.targetCat.id && reducer.targetDelta < 0
    }
    private static func combine(_ increase: BudgetCandidate, _ reducer: BudgetCandidate) -> BudgetCandidate {
        var reducerReason = reducer.sug.reason
        while reducerReason.hasSuffix(".") { reducerReason.removeLast() }
        return increase.copy {
            if !increase.sug.reason.equalsIgnoreCase(reducer.sug.reason) { $0.sug.reason = "\(reducerReason) · \(increase.sug.reason)" }
            $0.sug.reduceCategoryName = reducer.targetCat.name
            $0.sug.reduceToLimitCents = reducer.sug.suggestedLimitCents
            $0.sug.reduceBudgetTitle = reducer.existingTarget!.name
            $0.reduceCat = reducer.targetCat
            $0.freedByReduce = -reducer.targetDelta
        }
    }
    private static func acceptWithinHeadroom(_ ordered: [BudgetCandidate], _ headroom: inout BudgetHeadroom) -> [AiBudgetSuggestion] {
        var touched = Set<String>()
        var accepted: [AiBudgetSuggestion] = []
        for c in ordered {
            let keys = [c.targetCat.id, c.reduceCat?.id].compactMap { $0 }.map { "\($0)|\(c.period)" }
            if keys.contains(where: touched.contains) || !headroom.take(c) { continue }
            touched.formUnion(keys)
            accepted.append(c.sug)
        }
        return accepted
    }
}
