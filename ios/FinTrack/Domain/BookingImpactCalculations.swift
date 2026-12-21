import Foundation

/// A refund offsets its category (`refundPartCents`); what goes beyond the linked expense is variable income.
struct RefundShare: Equatable {
    var refundPartCents: Int
    var excessCents: Int
    var spreadExpense: TransactionEntity? = nil
}

/// First month and number of months of a booking spread over several months.
struct MonthSpread: Equatable {
    var first: String
    var count: Int
}

/// How much of a single booking counts in a month or year.
enum BookingImpactCalculations {
    static func effectiveRefundYearMonth(_ tx: TransactionEntity) -> String {
        if let t = tx.refundTargetYearMonth, DateUtils.isYearMonth(t) { return t }
        return tx.yearMonth
    }

    /// Linked refunds fill the expense amount in chronological order, whatever goes beyond it is excess.
    static func buildRefundShares(_ transactions: [TransactionEntity]) -> [Int: RefundShare] {
        let refunds = transactions.filter { !$0.isHidden && $0.type == TransactionType.REFUND && $0.linkedRefundTxId != nil }
        if refunds.isEmpty { return [:] }
        let expensesById = transactions.filter { !$0.isHidden && $0.type == TransactionType.EXPENSE }.associateBy { $0.id }
        var result: [Int: RefundShare] = [:]
        for (expenseId, group) in refunds.groupByOrdered({ $0.linkedRefundTxId! }) {
            guard let expense = expensesById[expenseId] else { continue }
            let spread = allocationSpread(expense) != nil ? expense : nil
            var remaining = expense.amountCents.atLeast(0)
            for refund in group.sortedStable({ compare($0.dateKey, $1.dateKey).then(compare($0.id, $1.id)) }) {
                let amount = refund.amountCents.atLeast(0)
                let part = min(amount, remaining)
                remaining -= part
                result[refund.id] = RefundShare(refundPartCents: part, excessCents: amount - part, spreadExpense: spread)
            }
        }
        return result
    }
    static func refundShareOf(_ tx: TransactionEntity, _ shares: [Int: RefundShare]) -> RefundShare {
        shares[tx.id] ?? RefundShare(refundPartCents: tx.amountCents.atLeast(0), excessCents: 0)
    }

    /// Nil for a booking that counts in a single month.
    static func allocationSpread(_ tx: TransactionEntity) -> MonthSpread? {
        switch tx.allocationMode {
        case ExpenseAllocationMode.ANNUAL_SPREAD: MonthSpread(first: tx.spreadStartYearMonth.ifBlank(tx.yearMonth), count: 12)
        case ExpenseAllocationMode.CUSTOM_RANGE:
            MonthSpread(first: tx.spreadStartYearMonth.ifBlank(tx.yearMonth), count: tx.spreadMonthsCount.coerceIn(1, 60))
        default: nil
        }
    }
    /// Back payment over several months; incomes only use CUSTOM_RANGE.
    static func incomeSpread(_ tx: TransactionEntity) -> MonthSpread? {
        tx.type == TransactionType.INCOME && tx.allocationMode == ExpenseAllocationMode.CUSTOM_RANGE ? allocationSpread(tx) : nil
    }
    static func spreadMonths(_ s: MonthSpread) -> [String] { (0..<s.count).map { DateUtils.addMonths(s.first, $0) } }

    /// The cents that don't divide go to the first months, so that the months add up to exactly the amount.
    private static func evenSlice(_ amount: Int, _ count: Int, _ index: Int) -> Int {
        index < 0 || index >= count ? 0 : amount / count + (index < amount % count ? 1 : 0)
    }
    private static func sliceForMonth(_ amount: Int, _ s: MonthSpread, _ ym: String) -> Int {
        amount <= 0 ? 0 : evenSlice(amount, s.count, DateUtils.monthsBetween(s.first, ym))
    }
    private static func sliceForYear(_ amount: Int, _ s: MonthSpread, _ year: Int) -> Int {
        if amount <= 0 { return 0 }
        let startYear = DateUtils.yearOf(s.first)
        let endYear = DateUtils.yearOf(DateUtils.addMonths(s.first, s.count - 1))
        if year < startYear || year > endYear { return 0 }
        if startYear == year && endYear == year { return amount }
        return (1...12).sumOf { sliceForMonth(amount, s, DateUtils.formatYearMonthKey(year, $0)) }
    }

    static func refundImpactForMonth(_ tx: TransactionEntity, _ yearMonth: String, _ share: RefundShare) -> Int {
        guard tx.type == TransactionType.REFUND, share.refundPartCents > 0 else { return 0 }
        if let s = share.spreadExpense.flatMap(allocationSpread) { return sliceForMonth(share.refundPartCents, s, yearMonth) }
        return effectiveRefundYearMonth(tx) == yearMonth ? share.refundPartCents : 0
    }
    static func refundImpactForYear(_ tx: TransactionEntity, _ year: Int, _ share: RefundShare) -> Int {
        guard tx.type == TransactionType.REFUND, share.refundPartCents > 0 else { return 0 }
        if let s = share.spreadExpense.flatMap(allocationSpread) { return sliceForYear(share.refundPartCents, s, year) }
        return DateUtils.yearOf(effectiveRefundYearMonth(tx)) == year ? share.refundPartCents : 0
    }
    private static func refundExcessYearMonth(_ tx: TransactionEntity, _ share: RefundShare) -> String {
        share.spreadExpense != nil ? tx.yearMonth : effectiveRefundYearMonth(tx)
    }
    static func refundExcessForMonth(_ tx: TransactionEntity, _ yearMonth: String, _ share: RefundShare) -> Int {
        tx.type == TransactionType.REFUND && share.excessCents > 0 && refundExcessYearMonth(tx, share) == yearMonth ? share.excessCents : 0
    }
    static func refundExcessForYear(_ tx: TransactionEntity, _ year: Int, _ share: RefundShare) -> Int {
        tx.type == TransactionType.REFUND && share.excessCents > 0 && DateUtils.yearOf(refundExcessYearMonth(tx, share)) == year
            ? share.excessCents : 0
    }
    static func refundEffectMonths(_ tx: TransactionEntity, _ share: RefundShare) -> [String] {
        var months: [String] = []
        if share.refundPartCents > 0 {
            if let s = share.spreadExpense.flatMap(allocationSpread) { months += spreadMonths(s) } else { months.append(effectiveRefundYearMonth(tx)) }
        }
        if share.excessCents > 0 { months.append(refundExcessYearMonth(tx, share)) }
        return months.distinctBy { $0 }
    }

    /// Own share of an income in the month: its booking month, or a slice when spread as a back payment.
    static func incomeImpactForMonth(_ tx: TransactionEntity, _ yearMonth: String, repaidCents: Int = 0) -> Int {
        guard tx.type == TransactionType.INCOME else { return 0 }
        let own = effectiveOwnIncomeCents(tx, repaidCents)
        if let s = incomeSpread(tx) { return sliceForMonth(own, s, yearMonth) }
        return tx.yearMonth == yearMonth ? own : 0
    }
    static func incomeImpactForYear(_ tx: TransactionEntity, _ year: Int, repaidCents: Int = 0) -> Int {
        guard tx.type == TransactionType.INCOME else { return 0 }
        let own = effectiveOwnIncomeCents(tx, repaidCents)
        if let s = incomeSpread(tx) { return sliceForYear(own, s, year) }
        return DateUtils.yearOf(tx.yearMonth) == year ? own : 0
    }

    static func effectiveOwnExpenseCents(_ tx: TransactionEntity, frontedCents: Int = 0) -> Int {
        (tx.amountCents - frontedCents.atLeast(0)).atLeast(0)
    }
    private static func effectiveOwnIncomeCents(_ tx: TransactionEntity, _ repaidCents: Int) -> Int {
        (tx.amountCents - repaidCents.atLeast(0)).atLeast(0)
    }

    static func expenseImpactForMonth(_ tx: TransactionEntity, _ target: String, frontedCents: Int = 0) -> Int {
        guard tx.type == TransactionType.EXPENSE else { return 0 }
        let own = effectiveOwnExpenseCents(tx, frontedCents: frontedCents)
        if own <= 0 { return 0 }
        if let s = allocationSpread(tx) { return sliceForMonth(own, s, target) }
        return tx.yearMonth == target ? own : 0
    }
    static func expenseImpactForYear(_ tx: TransactionEntity, _ year: Int, frontedCents: Int = 0) -> Int {
        guard tx.type == TransactionType.EXPENSE else { return 0 }
        let own = effectiveOwnExpenseCents(tx, frontedCents: frontedCents)
        if own <= 0 { return 0 }
        if let s = allocationSpread(tx) { return sliceForYear(own, s, year) }
        return DateUtils.yearOf(tx.yearMonth) == year ? own : 0
    }

    /// Income and refunds positive, expenses (or their share) negative.
    static func signedImpactForMonth(
        _ tx: TransactionEntity, _ yearMonth: String, frontedCents: Int = 0, repaidCents: Int = 0, refundShare: RefundShare? = nil
    ) -> Int {
        switch tx.type {
        case TransactionType.EXPENSE: return -expenseImpactForMonth(tx, yearMonth, frontedCents: frontedCents)
        case TransactionType.REFUND:
            let share = refundShare ?? RefundShare(refundPartCents: tx.amountCents.atLeast(0), excessCents: 0)
            return refundImpactForMonth(tx, yearMonth, share) + refundExcessForMonth(tx, yearMonth, share)
        case TransactionType.INCOME: return incomeImpactForMonth(tx, yearMonth, repaidCents: repaidCents)
        default: return 0
        }
    }

    static func isAssignedToSavingsGoal(_ tx: TransactionEntity) -> Bool {
        tx.type == TransactionType.INCOME && (tx.savingsGoalId != nil || tx.incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL)
    }

    /// Only months with real data (or active spread slices / refund target months), always including the current month.
    static func computeAvailableYearMonths(_ transactions: [TransactionEntity]) -> [String] {
        let current = DateUtils.currentYearMonth()
        var months: Set<String> = [current]
        let shares = buildRefundShares(transactions)
        for tx in transactions where !tx.isHidden {
            if DateUtils.isYearMonth(tx.yearMonth) { months.insert(tx.yearMonth) }
            if tx.type == TransactionType.REFUND {
                for m in refundEffectMonths(tx, refundShareOf(tx, shares))
                where DateUtils.isYearMonth(m) && (m <= current || m == effectiveRefundYearMonth(tx)) { months.insert(m) }
            }
            if let s = incomeSpread(tx) {
                for m in spreadMonths(s) where DateUtils.isYearMonth(m) && m <= current { months.insert(m) }
            }
            if tx.type == TransactionType.EXPENSE, let s = allocationSpread(tx) {
                for m in spreadMonths(s) where m <= current { months.insert(m) }
            }
        }
        return months.sorted()
    }
}
