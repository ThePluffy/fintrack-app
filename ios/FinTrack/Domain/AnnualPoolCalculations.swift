import Foundation

/// The annual pool ("Freies Geld dieses Jahr") and its breakdown, plus the total saved in a year.
enum AnnualPoolCalculations {
    private typealias Net = MonthlyTotalCalculations.CategoryPeriodNet

    /// Monthly surpluses of the year + annual incomes - annual expenses - reallocations. Saved amounts are protected
    /// and not part of it.
    static func computeAnnualPoolBreakdown(
        year: Int, fixedItems: [FixedItemEntity], transactions: [TransactionEntity], monthlySavings: [MonthlySavingsEntity],
        allocations: [BudgetAllocationEntity], categories: [CategoryEntity] = [], budgets: [BudgetEntity] = [],
        currentYearMonth: String = DateUtils.currentYearMonth(), iouShares: [IouShareEntity] = []
    ) -> AnnualPoolBreakdown {
        typealias M = MonthlyTotalCalculations
        let visible = transactions.filter { !$0.isHidden }
        let annualCatIds = M.annualScopedCategoryIds(categories, budgets)
        let monthlyBudgetCatIds = Set(budgets.filter { $0.period == BudgetPeriod.MONTHLY }.map(\.categoryId))
        let annualBudgetedCatIds = Set(budgets.filter { $0.period == BudgetPeriod.ANNUAL }.map(\.categoryId))
        let savingsByMonth = monthlySavings.associateBy { $0.yearMonth }

        var surplus = 0, credits = 0
        for ym in accrualMonths(year, currentYearMonth, visible, monthlySavings, annualCatIds) {
            // Income and fixed costs need the hidden bookings too: a removed auto-booking means nothing is due
            let nets = M.computeMonthlyVariableCategoryNets(ym, visible, categories, budgets, iouShares)
            let income = M.computeMonthlyFixedIncomeCents(ym, fixedItems, transactions) + nets.values.sumOf { $0.netIncomeCents }
            let fixedExp = M.computeMonthlyFixedExpensesCents(ym, fixedItems, transactions)
            let variable = nets.values.sumOf { $0.netExpenseCents }
            let excess = nets.values.sumOf { $0.excessRefundCents }
            if ym < currentYearMonth && !monthlyBudgetCatIds.isEmpty {
                // Completed month: a budget that ended negative gives its credit directly to the yearly pool
                let budgeted = nets.filter { $0.key.map(monthlyBudgetCatIds.contains) ?? false }.values
                let excessRefund = budgeted.sumOf { $0.excessRefundCents }, excessIncome = budgeted.sumOf { $0.netIncomeCents }
                credits += excessRefund + excessIncome
                surplus += (income - excessIncome).atLeast(0) - fixedExp - variable + (excess - excessRefund)
            } else {
                surplus += income - fixedExp - variable + excess
            }
            surplus -= savingsByMonth[ym]?.savedCents ?? 0
        }
        surplus = surplus.atLeast(0)

        let annualNets = M.annualCategoryNets(.year(year), transactions, iouShares, annualCatIds)
        let annualIncome = annualNets.values.sumOf { $0.netIncomeCents }
            + annualScopedIncomeOutsideAnnualCategories(year, transactions, iouShares, annualCatIds)
        let annualExpenses = M.signedNetExpenseCents(annualNets.values).atLeast(0)
        let unbudgeted = M.signedNetExpenseCents(annualNets.filter { !annualBudgetedCatIds.contains($0.key) }.values).atLeast(0)
        let transferred = allocations.filter { $0.year == year }.sumOf { $0.amountCents }
        return AnnualPoolBreakdown(
            freeYearMoneyCents: (surplus + credits + annualIncome - annualExpenses - transferred).atLeast(0),
            annualScopedIncomeCents: annualIncome, annualCategoryExpensesCents: annualExpenses,
            unbudgetedAnnualExpensesCents: unbudgeted, negativeBudgetCreditsCents: credits)
    }

    /// Past years accrue all active months, the current year only up to today's month, future years nothing.
    private static func accrualMonths(
        _ year: Int, _ currentYearMonth: String, _ visible: [TransactionEntity], _ savings: [MonthlySavingsEntity], _ annualCatIds: Set<Int>
    ) -> [String] {
        let currentYear = DateUtils.yearOf(currentYearMonth)
        if year > currentYear { return [] }
        let maxYm = year < currentYear ? "\(year)-12" : currentYearMonth
        let shares = BookingImpactCalculations.buildRefundShares(visible)
        var months = Set<String>()
        for tx in visible { months.formUnion(monthsWithEffect(tx, shares, annualCatIds)) }
        months.formUnion(savings.filter { $0.savedCents > 0 }.map(\.yearMonth))
        var result = months.filter { DateUtils.isYearMonth($0) && DateUtils.yearOf($0) == year && $0 <= maxYm }
        if year == currentYear { result.insert(currentYearMonth) }
        return result.sorted()
    }

    private static func monthsWithEffect(_ tx: TransactionEntity, _ shares: [Int: RefundShare], _ annualCatIds: Set<Int>) -> [String] {
        var months = [tx.yearMonth]
        if tx.type == TransactionType.REFUND {
            months += BookingImpactCalculations.refundEffectMonths(tx, BookingImpactCalculations.refundShareOf(tx, shares))
        }
        if let s = BookingImpactCalculations.incomeSpread(tx) { months += BookingImpactCalculations.spreadMonths(s) }
        // Spread expenses in annual categories belong to the year, not to the months they are spread over
        if tx.type == TransactionType.EXPENSE, let s = BookingImpactCalculations.allocationSpread(tx),
           !(tx.categoryId.map(annualCatIds.contains) ?? false) {
            months += BookingImpactCalculations.spreadMonths(s)
        }
        return months
    }

    private static func annualScopedIncomeOutsideAnnualCategories(
        _ year: Int, _ transactions: [TransactionEntity], _ iouShares: [IouShareEntity], _ annualCatIds: Set<Int>
    ) -> Int {
        let repaid = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions).income
        return transactions.filter {
            !$0.isHidden && $0.fixedItemId == nil && $0.type == TransactionType.INCOME
                && !($0.categoryId.map(annualCatIds.contains) ?? false)
                && !BookingImpactCalculations.isAssignedToSavingsGoal($0) && $0.incomeAllocationScope == IncomeAllocationScope.ANNUAL
        }.sumOf { BookingImpactCalculations.incomeImpactForYear($0, year, repaidCents: repaid[$0.id] ?? 0) }
    }

    static func computeFreeYearMoneyCents(
        year: Int, fixedItems: [FixedItemEntity], transactions: [TransactionEntity], monthlySavings: [MonthlySavingsEntity],
        allocations: [BudgetAllocationEntity], categories: [CategoryEntity] = [], budgets: [BudgetEntity] = [],
        currentYearMonth: String = DateUtils.currentYearMonth(), iouShares: [IouShareEntity] = []
    ) -> Int {
        computeAnnualPoolBreakdown(
            year: year, fixedItems: fixedItems, transactions: transactions, monthlySavings: monthlySavings, allocations: allocations,
            categories: categories, budgets: budgets, currentYearMonth: currentYearMonth, iouShares: iouShares).freeYearMoneyCents
    }

    static func computeTotalSavedInYearCents(year: Int, monthlySavings: [MonthlySavingsEntity], transactions: [TransactionEntity] = []) -> Int {
        let costs = IouAndLinkedCostCalculations.buildLinkedCostMaps(transactions).costByIncome
        return monthlySavings.filter { DateUtils.yearOf($0.yearMonth) == year }.sumOf { $0.savedCents }
            + transactions.filter {
                !$0.isHidden && BookingImpactCalculations.isAssignedToSavingsGoal($0) && DateUtils.yearOf($0.yearMonth) == year && $0.amountCents > 0
            }.sumOf { IouAndLinkedCostCalculations.netGoalCreditCents($0, costs) }
    }
}
