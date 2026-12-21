import SwiftUI

struct UserSettings {
    var financialMonthStartDay = 1
    var keptDuplicatePairs = Set<String>()
    var contractDeadlineAlertsEnabled = true
    var contractDeadlineLeadDays = 14
}

@MainActor @Observable final class AppModel {
    let repository: FinanceRepository
    var committer: ImportCommitter { .init(repository: repository) }
    var state = FinTrackUiState()
    var message: String?
    var undoSteps = [UndoEntry]()
    var month = DateUtils.currentYearMonth() { didSet { refresh() } }

    init(path: String?) throws {
        repository = try FinanceRepository(path: path)
        try repository.atomically { repository.initializeDefaults() }
        refresh()
    }

    func refresh() {
        state = .compute(repository.data, UserSettings(), selectedYearMonth: month, todayDateKey: DateUtils.currentDateKey())
    }

    func perform(_ body: () -> Void) {
        let previous = undoSteps
        do {
            try repository.atomically(body)
            refresh()
        } catch {
            undoSteps = previous
            message = error.localizedDescription
        }
    }

    func emitMessage(_ text: String) { message = text }
    func pushUndo(_ label: String, _ action: @escaping @MainActor () -> Void) {
        undoSteps = [UndoEntry(label: label, revert: action)]
    }
    func checkBudgets(_ ym: String) {
        let budgets = BudgetCalculations.computeBudgetProgressList(budgets: repository.budgets, categories: repository.categories, transactions: repository.transactions.filter { !$0.isHidden }, allocations: repository.budgetAllocations, selectedYearMonth: ym, iouShares: repository.iouShares)
        let exceeded = budgets.filter { $0.overdrawnCents > 0 }.map { $0.budget.name }
        if !exceeded.isEmpty { message = "Budget überschritten · " + exceeded.joined(separator: ", ") }
    }
}
