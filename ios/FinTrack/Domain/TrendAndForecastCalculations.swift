import Foundation

/// Six-month trend, forecast for the next month and the year-to-date summary.
enum TrendAndForecastCalculations {
    static func computeTrends(
        selectedYearMonth: String, fixedItems: [FixedItemEntity], transactions: [TransactionEntity], categories: [CategoryEntity] = [],
        budgets: [BudgetEntity] = [], iouShares: [IouShareEntity] = []
    ) -> [MonthlyTrendPoint] {
        typealias M = MonthlyTotalCalculations
        return (-5...0).map { offset in
            let ym = DateUtils.addMonths(selectedYearMonth, offset)
            let nets = M.computeMonthlyVariableCategoryNets(ym, transactions, categories, budgets, iouShares)
            let income = M.computeMonthlyFixedIncomeCents(ym, fixedItems, transactions) + nets.values.sumOf { $0.netIncomeCents }
            let fixedExp = M.computeMonthlyFixedExpensesCents(ym, fixedItems, transactions)
            return MonthlyTrendPoint(
                yearMonth: ym, label: DateUtils.formatShortMonthGerman(DateUtils.monthOf(ym)), incomeCents: income,
                expenseCents: (fixedExp + M.signedNetExpenseCents(nets.values)).atLeast(0))
        }
    }

    /// Payments already known for the next month replace the plan, exactly like the Overview will count them.
    static func computeNextMonthForecast(
        selectedYearMonth: String, fixedItems: [FixedItemEntity], budgets: [BudgetEntity], transactions: [TransactionEntity] = [],
        categories: [CategoryEntity] = [], allocations: [BudgetAllocationEntity] = [], iouShares: [IouShareEntity] = []
    ) -> NextMonthForecast {
        typealias M = MonthlyTotalCalculations
        let nextYm = DateUtils.addMonths(selectedYearMonth, 1)
        let fronted = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions).expense
        let income = M.computeMonthlyFixedIncomeCents(nextYm, fixedItems, transactions)
        let fixed = M.computeMonthlyFixedExpensesCents(nextYm, fixedItems, transactions)
        let annualCatIds = M.annualScopedCategoryIds(categories, budgets)
        var spreadByCategory: [Int?: Int] = [:]
        for t in transactions where !t.isHidden && t.fixedItemId == nil && t.allocationMode != ExpenseAllocationMode.SINGLE_MONTH
            && !(t.categoryId.map(annualCatIds.contains) ?? false) {
            spreadByCategory[t.categoryId, default: 0] += BookingImpactCalculations.expenseImpactForMonth(t, nextYm, frontedCents: fronted[t.id] ?? 0)
        }
        let monthly = budgets.filter { $0.period == BudgetPeriod.MONTHLY }
        let budgeted = Set(monthly.map(\.categoryId))
        let expectedBudgets = monthly.sumOf { budget in
            let extra = allocations.filter { BudgetCalculations.allocationAppliesTo($0, budget, nextYm) }.sumOf { $0.amountCents }
            return max(budget.limitCents + extra, spreadByCategory[budget.categoryId] ?? 0)
        }
        // Spread costs in a budgeted category are part of that budget
        let spread = spreadByCategory.filter { !($0.key.map(budgeted.contains) ?? false) }.values.sumOf { $0 }
        return NextMonthForecast(
            nextYearMonth: nextYm, expectedIncomeCents: income, expectedFixedExpensesCents: fixed, expectedBudgetsCents: expectedBudgets,
            expectedFreeCents: income - fixed - expectedBudgets - spread, expectedSpreadCents: spread)
    }

    static func computeYearToDateSummary(year: Int, transactions: [TransactionEntity], iouShares: [IouShareEntity] = []) -> YearToDateSummary {
        let visible = transactions.filter { !$0.isHidden }
        let (fronted, repaid) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        let keys = FixedItemCalculations.realFixedCoverageKeys(visible)
        let eligible = visible.filter { !$0.isProratedFixedShare && !FixedItemCalculations.isSupersededAutoPlaceholder($0, keys) }
        let shares = BookingImpactCalculations.buildRefundShares(eligible)
        var fixedCosts = 0, fixedIncome = 0
        var nets: [Int?: MonthlyTotalCalculations.CategoryPeriodNet] = [:]
        func add(_ cat: Int?, _ cents: Int, _ key: WritableKeyPath<MonthlyTotalCalculations.CategoryPeriodNet, Int>) {
            if cents > 0 { nets[cat, default: .init(categoryId: cat)][keyPath: key] += cents }
        }
        for tx in eligible {
            if tx.fixedItemId != nil {
                if tx.type == TransactionType.EXPENSE && DateUtils.yearOf(tx.yearMonth) == year {
                    fixedCosts += BookingImpactCalculations.effectiveOwnExpenseCents(tx, frontedCents: fronted[tx.id] ?? 0)
                } else if tx.type == TransactionType.INCOME {
                    fixedIncome += BookingImpactCalculations.incomeImpactForYear(tx, year, repaidCents: repaid[tx.id] ?? 0)
                }
                continue
            }
            switch tx.type {
            case TransactionType.EXPENSE:
                add(tx.categoryId, BookingImpactCalculations.expenseImpactForYear(tx, year, frontedCents: fronted[tx.id] ?? 0), \.grossExpenseCents)
            case TransactionType.REFUND:
                let share = BookingImpactCalculations.refundShareOf(tx, shares)
                add(tx.categoryId, BookingImpactCalculations.refundImpactForYear(tx, year, share), \.refundCents)
                add(nil, BookingImpactCalculations.refundExcessForYear(tx, year, share), \.variableIncomeCents)
            case TransactionType.INCOME:
                add(tx.categoryId, BookingImpactCalculations.incomeImpactForYear(tx, year, repaidCents: repaid[tx.id] ?? 0), \.variableIncomeCents)
            default: break
            }
        }
        return YearToDateSummary(
            year: year, fixedCostsCents: fixedCosts, fixedIncomeCents: fixedIncome,
            ongoingExpensesCents: MonthlyTotalCalculations.signedNetExpenseCents(nets.values).atLeast(0),
            ongoingIncomeCents: nets.values.sumOf { $0.netIncomeCents })
    }
}
