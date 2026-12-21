import Foundation

/// Totals of one month: fixed income and costs per Fixposten and the net variable income/expense per category.
enum MonthlyTotalCalculations {
    /// Refunds offset the expenses first, then variable income of the same category offsets what is left.
    struct CategoryPeriodNet: Equatable {
        var categoryId: Int?
        var grossExpenseCents = 0
        var refundCents = 0
        var variableIncomeCents = 0
        var offsetByRefundCents: Int { min(grossExpenseCents, refundCents) }
        var remainingExpAfterRefundCents: Int { grossExpenseCents - offsetByRefundCents }
        var excessRefundCents: Int { refundCents - offsetByRefundCents }
        var offsetByIncomeCents: Int { categoryId == nil ? 0 : min(remainingExpAfterRefundCents, variableIncomeCents) }
        var netExpenseCents: Int { remainingExpAfterRefundCents - offsetByIncomeCents }
        var netIncomeCents: Int { variableIncomeCents - offsetByIncomeCents }
    }

    /// Negative when refunds beyond the expenses are larger.
    static func signedNetExpenseCents<S: Sequence>(_ nets: S) -> Int where S.Element == CategoryPeriodNet {
        nets.sumOf { $0.netExpenseCents - $0.excessRefundCents }
    }

    enum Period {
        case month(String)
        case year(Int)

        fileprivate func expense(_ tx: TransactionEntity, _ fronted: Int) -> Int {
            switch self {
            case .month(let ym): BookingImpactCalculations.expenseImpactForMonth(tx, ym, frontedCents: fronted)
            case .year(let y): BookingImpactCalculations.expenseImpactForYear(tx, y, frontedCents: fronted)
            }
        }
        fileprivate func refund(_ tx: TransactionEntity, _ share: RefundShare) -> Int {
            switch self {
            case .month(let ym): BookingImpactCalculations.refundImpactForMonth(tx, ym, share)
            case .year(let y): BookingImpactCalculations.refundImpactForYear(tx, y, share)
            }
        }
        fileprivate func income(_ tx: TransactionEntity, _ repaid: Int) -> Int {
            switch self {
            case .month(let ym): BookingImpactCalculations.incomeImpactForMonth(tx, ym, repaidCents: repaid)
            case .year(let y): BookingImpactCalculations.incomeImpactForYear(tx, y, repaidCents: repaid)
            }
        }
    }

    /// Net amounts per ANNUAL-scoped category of the visible variable bookings in the period.
    static func annualCategoryNets(
        _ period: Period, _ transactions: [TransactionEntity], _ iouShares: [IouShareEntity], _ annualCatIds: Set<Int>
    ) -> [Int: CategoryPeriodNet] {
        let (fronted, repaid) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        let shares = BookingImpactCalculations.buildRefundShares(transactions)
        var nets: [Int: CategoryPeriodNet] = [:]
        func add(_ cat: Int, _ cents: Int, _ key: WritableKeyPath<CategoryPeriodNet, Int>) {
            if cents > 0 { nets[cat, default: CategoryPeriodNet(categoryId: cat)][keyPath: key] += cents }
        }
        for tx in transactions where !tx.isHidden && tx.fixedItemId == nil {
            guard let cat = tx.categoryId, annualCatIds.contains(cat) else { continue }
            switch tx.type {
            case TransactionType.EXPENSE: add(cat, period.expense(tx, fronted[tx.id] ?? 0), \.grossExpenseCents)
            case TransactionType.REFUND: add(cat, period.refund(tx, BookingImpactCalculations.refundShareOf(tx, shares)), \.refundCents)
            case TransactionType.INCOME:
                if !BookingImpactCalculations.isAssignedToSavingsGoal(tx) { add(cat, period.income(tx, repaid[tx.id] ?? 0), \.variableIncomeCents) }
            default: break
            }
        }
        return nets
    }

    /// Categories whose variable bookings belong to the annual pool rather than the monthly budget.
    static func annualScopedCategoryIds(_ categories: [CategoryEntity], _ budgets: [BudgetEntity] = []) -> Set<Int> {
        let monthly = Set(budgets.filter { $0.period == BudgetPeriod.MONTHLY }.map(\.categoryId))
        return Set(categories.filter { $0.budgetPeriod == BudgetPeriod.ANNUAL }.map(\.id))
            .union(budgets.filter { $0.period == BudgetPeriod.ANNUAL }.map(\.categoryId))
            .subtracting(monthly)
    }

    /// Net income and expense per category for all MONTHLY-scoped variable bookings in the month.
    static func computeMonthlyVariableCategoryNets(
        _ yearMonth: String, _ transactions: [TransactionEntity], _ categories: [CategoryEntity], _ budgets: [BudgetEntity],
        _ iouShares: [IouShareEntity] = []
    ) -> [Int?: CategoryPeriodNet] {
        let annualCatIds = annualScopedCategoryIds(categories, budgets)
        let (fronted, repaid) = IouAndLinkedCostCalculations.buildExclusionMaps(iouShares, transactions)
        let shares = BookingImpactCalculations.buildRefundShares(transactions)
        var nets: [Int?: CategoryPeriodNet] = [:]
        func add(_ cat: Int?, _ cents: Int, _ key: WritableKeyPath<CategoryPeriodNet, Int>) {
            if cents > 0 { nets[cat, default: CategoryPeriodNet(categoryId: cat)][keyPath: key] += cents }
        }
        for tx in transactions where !tx.isHidden && tx.fixedItemId == nil {
            let cat = tx.categoryId
            if tx.type == TransactionType.REFUND {
                // Refunded beyond the linked expense: plain variable income, kept without category so it isn't netted again
                add(nil, BookingImpactCalculations.refundExcessForMonth(tx, yearMonth, BookingImpactCalculations.refundShareOf(tx, shares)), \.variableIncomeCents)
            }
            if let cat, annualCatIds.contains(cat) { continue }
            switch tx.type {
            case TransactionType.EXPENSE:
                add(cat, BookingImpactCalculations.expenseImpactForMonth(tx, yearMonth, frontedCents: fronted[tx.id] ?? 0), \.grossExpenseCents)
            case TransactionType.REFUND:
                add(cat, BookingImpactCalculations.refundImpactForMonth(tx, yearMonth, BookingImpactCalculations.refundShareOf(tx, shares)), \.refundCents)
            case TransactionType.INCOME:
                if tx.incomeAllocationScope != IncomeAllocationScope.ANNUAL && !BookingImpactCalculations.isAssignedToSavingsGoal(tx) {
                    add(cat, BookingImpactCalculations.incomeImpactForMonth(tx, yearMonth, repaidCents: repaid[tx.id] ?? 0), \.variableIncomeCents)
                }
            default: break
            }
        }
        return nets
    }

    /// Fixposten whose auto-booking the user removed in the month. Needs the hidden bookings.
    private static func dismissedFixedIds(_ yearMonth: String, _ type: String, _ transactions: [TransactionEntity]) -> Set<Int> {
        Set(transactions.filter { $0.isHidden && $0.isAutoGeneratedFixed && $0.yearMonth == yearMonth && $0.type == type }.compactMap(\.fixedItemId))
    }

    /// A real booking (or edited auto-booking) replaces the planned monthly value of its Fixposten.
    static func computeMonthlyFixedIncomeCents(_ yearMonth: String, _ fixedItems: [FixedItemEntity], _ transactions: [TransactionEntity]) -> Int {
        let active = fixedItems.filter { $0.type == FixedItemType.INCOME && FixedItemCalculations.isFixedItemActiveInMonth($0, yearMonth) }
        let activeIds = Set(active.map(\.id))
        let linked = transactions.filter { !$0.isHidden && $0.type == TransactionType.INCOME && $0.fixedItemId != nil }
        let byFixed = Dictionary(grouping: linked) { $0.fixedItemId! }
        let dismissed = dismissedFixedIds(yearMonth, TransactionType.INCOME, transactions)
        var total = 0
        for fixed in active {
            let months = BillingInterval.monthsCovered(fixed.interval)
            let all = byFixed[fixed.id] ?? []
            let real = all.filter { !$0.isAutoGeneratedFixed }
            // A back payment spread over several months is the real payment of each of those months
            let spreadTxs = real.filter { BookingImpactCalculations.incomeSpread($0) != nil }
            let spreadInMonth = spreadTxs.sumOf { BookingImpactCalculations.incomeImpactForMonth($0, yearMonth) }
            let hasSpread = spreadTxs.contains { BookingImpactCalculations.spreadMonths(BookingImpactCalculations.incomeSpread($0)!).contains(yearMonth) }
            let covering = real.filter {
                BookingImpactCalculations.incomeSpread($0) == nil && (0..<months).contains(DateUtils.monthsBetween($0.yearMonth, yearMonth))
            }
            let auto = all.filter { $0.isAutoGeneratedFixed && $0.yearMonth == yearMonth }
            if !covering.isEmpty || hasSpread {
                total += covering.sumOf { BillingInterval.monthlyEquivalent($0.amountCents, fixed.interval) } + spreadInMonth
            } else if !auto.isEmpty {
                total += auto.sumOf { $0.amountCents }
            } else if !dismissed.contains(fixed.id) {
                total += fixed.monthlyEquivalentCents()
            }
        }
        return total + linked.filter { !$0.isAutoGeneratedFixed && !activeIds.contains($0.fixedItemId!) }
            .sumOf { BookingImpactCalculations.incomeImpactForMonth($0, yearMonth) }
    }

    /// Fixed income plus netted variable monthly income.
    static func computeMonthlyIncomeCents(
        _ yearMonth: String, _ fixedItems: [FixedItemEntity], _ transactions: [TransactionEntity], _ categories: [CategoryEntity] = [],
        _ budgets: [BudgetEntity] = [], _ iouShares: [IouShareEntity] = []
    ) -> Int {
        computeMonthlyFixedIncomeCents(yearMonth, fixedItems, transactions)
            + computeMonthlyVariableCategoryNets(yearMonth, transactions, categories, budgets, iouShares).values.sumOf { $0.netIncomeCents }
    }

    /// Booked costs override the plan (lower or higher); unbooked ones keep it unless the auto-booking was removed.
    static func computeMonthlyFixedExpensesCents(_ yearMonth: String, _ fixedItems: [FixedItemEntity], _ transactions: [TransactionEntity]) -> Int {
        let active = fixedItems.filter { $0.type == FixedItemType.EXPENSE && FixedItemCalculations.isFixedItemActiveInMonth($0, yearMonth) }
        let activeIds = Set(active.map(\.id))
        let linked: [(tx: TransactionEntity, impact: Int)] = transactions.compactMap { tx in
            guard !tx.isHidden, tx.type == TransactionType.EXPENSE, tx.fixedItemId != nil else { return nil }
            let impact = BookingImpactCalculations.expenseImpactForMonth(tx, yearMonth)
            return impact > 0 ? (tx, impact) : nil
        }
        let byFixed = Dictionary(grouping: linked) { $0.tx.fixedItemId! }
        let dismissed = dismissedFixedIds(yearMonth, TransactionType.EXPENSE, transactions)
        var total = 0
        for fixed in active {
            let pairs = byFixed[fixed.id] ?? []
            let real = pairs.filter { !$0.tx.isAutoGeneratedFixed }
            let booked = real.isEmpty ? pairs : real
            if !booked.isEmpty { total += booked.sumOf { $0.impact } } else if !dismissed.contains(fixed.id) { total += fixed.monthlyEquivalentCents() }
        }
        // Real bookings of Fixposten that are no longer (or not yet) active
        return total + linked.filter { !$0.tx.isAutoGeneratedFixed && !activeIds.contains($0.tx.fixedItemId!) }.sumOf { $0.impact }
    }
}
