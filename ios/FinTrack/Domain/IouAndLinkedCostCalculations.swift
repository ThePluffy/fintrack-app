import Foundation

/// Money in a booking that is not the user's own: shares fronted for others (IOUs) and costs paid out of an income.
enum IouAndLinkedCostCalculations {
    struct LinkedCostMaps: Equatable {
        /// Cents of each cost expense paid out of its income (no longer own spending).
        var coveredByExpense: [Int: Int]
        /// Cents deducted from each income, which then counts net (also towards its savings goal).
        var costByIncome: [Int: Int]
    }

    private static func buildIouShareMaps(_ iouShares: [IouShareEntity]) -> ([Int: Int], [Int: Int]) {
        var fronted: [Int: Int] = [:], repaid: [Int: Int] = [:]
        for share in iouShares where share.amountCents > 0 {
            fronted[share.expenseTransactionId, default: 0] += share.amountCents
            if share.isSettled, let inc = share.settledByTransactionId { repaid[inc, default: 0] += share.amountCents }
        }
        return (fronted, repaid)
    }

    private static func canCarryCosts(_ tx: TransactionEntity) -> Bool {
        !tx.isHidden && tx.type == TransactionType.INCOME && tx.fixedItemId == nil
    }
    /// Whether `tx` can be linked as a cost of an income: a visible variable expense.
    static func canBeIncomeCost(_ tx: TransactionEntity) -> Bool {
        !tx.isHidden && tx.type == TransactionType.EXPENSE && tx.fixedItemId == nil
    }

    /// The costs fill the income amount in chronological order; what goes beyond it stays normal own spending.
    static func buildLinkedCostMaps(_ transactions: [TransactionEntity]) -> LinkedCostMaps {
        let linked = transactions.filter { $0.costOfIncomeTxId != nil && canBeIncomeCost($0) }
        if linked.isEmpty { return LinkedCostMaps(coveredByExpense: [:], costByIncome: [:]) }
        let incomesById = transactions.filter(canCarryCosts).associateBy { $0.id }
        var covered: [Int: Int] = [:], costs: [Int: Int] = [:]
        for (incomeId, expenses) in linked.groupByOrdered({ $0.costOfIncomeTxId! }) {
            guard let income = incomesById[incomeId] else { continue }
            var remaining = income.amountCents.atLeast(0)
            for e in expenses.sortedStable({ compare($0.dateKey, $1.dateKey).then(compare($0.id, $1.id)) }) {
                let part = min(e.amountCents.atLeast(0), remaining)
                remaining -= part
                if part > 0 {
                    covered[e.id] = part
                    costs[incomeId, default: 0] += part
                }
            }
        }
        return LinkedCostMaps(coveredByExpense: covered, costByIncome: costs)
    }

    /// First: cents per expense that are not own spending. Second: cents per income that are not own income.
    static func buildExclusionMaps(_ iouShares: [IouShareEntity], _ transactions: [TransactionEntity]) -> (expense: [Int: Int], income: [Int: Int]) {
        let (fronted, repaid) = buildIouShareMaps(iouShares)
        let costs = buildLinkedCostMaps(transactions)
        return (fronted.merging(costs.coveredByExpense, uniquingKeysWith: +), repaid.merging(costs.costByIncome, uniquingKeysWith: +))
    }

    /// What a savings-goal income credits to its goal: its amount minus the costs linked to it.
    static func netGoalCreditCents(_ income: TransactionEntity, _ costByIncome: [Int: Int]) -> Int {
        (income.amountCents - (costByIncome[income.id] ?? 0)).atLeast(0)
    }
}
