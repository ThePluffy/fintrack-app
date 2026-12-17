import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/LinkedIncomeCostsTest.kt - expected values are the Kotlin ones.
final class LinkedIncomeCostsTest: XCTestCase {

    lazy var ym = "2026-12"

    func income(id: Int, cents: Int, goalId: Int? = nil, day: Int = 10, categoryId: Int? = 1) -> TransactionEntity { TransactionEntity(
        id: id, merchantName: "Verkauf Jacke", amountCents: cents, type: TransactionType.INCOME,
        yearMonth: ym, dayOfMonth: day, dateKey: 20261200 + day, accountId: 1, categoryId: categoryId,
        incomeAllocationScope: ((goalId != nil) ? IncomeAllocationScope.SAVINGS_GOAL : IncomeAllocationScope.MONTHLY),
        savingsGoalId: goalId
    )
    }

    func expense(id: Int, cents: Int, costOf: Int? = nil, day: Int = 11, yearMonth: String? = nil) -> TransactionEntity {
        let yearMonth = yearMonth ?? ym
        return TransactionEntity(
        id: id, merchantName: "DHL Versand", amountCents: cents, type: TransactionType.EXPENSE,
        yearMonth: yearMonth, dayOfMonth: day, dateKey: yearMonth.kReplace("-", "").kInt() * 100 + day, accountId: 1,
        categoryId: 2, costOfIncomeTxId: costOf
    )
    }

    lazy var categories = [
        CategoryEntity(id: 1, name: "Verkäufe", isIncome: true),
        CategoryEntity(id: 2, name: "Versand")
    ]

    func overview(txs: [TransactionEntity], yearMonth: String? = nil) -> OverviewSummary {
        let yearMonth = yearMonth ?? ym
        return OverviewCalculations.computeOverviewSummary(
        selectedYearMonth: yearMonth,
        financialMonthStartDay: 1,
        fixedItems: [],
        budgets: [],
        categories: categories,
        transactions: txs,
        allocations: []
    )
    }

    // --- Calculator ---------------------------------------------------------------------------------------
    func test_cost_of_a_savings_goal_income_is_not_own_spending_and_the_goal_gets_the_net_amount() throws {
        let txs = [income(id: 1, cents: 2_100, goalId: 7), expense(id: 2, cents: 300, costOf: 1)]
        let maps = IouAndLinkedCostCalculations.buildLinkedCostMaps(txs)
        XCTAssertEqual([2 : 300], maps.coveredByExpense)
        XCTAssertEqual(1_800, IouAndLinkedCostCalculations.netGoalCreditCents(txs[0], maps.costByIncome))
        XCTAssertEqual(1_800, AnnualPoolCalculations.computeTotalSavedInYearCents(year: 2026, monthlySavings: [], transactions: txs))

        let o = overview(txs: txs)
        XCTAssertEqual(0, o.totalMonthlyIncomeCents)
        XCTAssertEqual(0, o.availableCents)
    }

    func test_cost_of_a_normal_income_makes_it_count_net() throws {
        let linked = overview(txs: [income(id: 1, cents: 2_100), expense(id: 2, cents: 300, costOf: 1)])
        XCTAssertEqual(1_800, linked.totalMonthlyIncomeCents)
        XCTAssertEqual(1_800, linked.availableCents)
        XCTAssertEqual(0, linked.unbudgetedVariableExpensesCents)

        // Without the link the shipping is an expense of its own
        let unlinked = overview(txs: [income(id: 1, cents: 2_100), expense(id: 2, cents: 300)])
        XCTAssertEqual(2_100, unlinked.totalMonthlyIncomeCents)
        XCTAssertEqual(300, unlinked.unbudgetedVariableExpensesCents)
    }

    func test_cost_paid_in_another_month_is_left_out_there_and_deducted_from_the_income() throws {
        let txs = [income(id: 1, cents: 2_100), expense(id: 2, cents: 300, costOf: 1, day: 28, yearMonth: "2026-11")]
        XCTAssertEqual(0, overview(txs: txs, yearMonth: "2026-11").unbudgetedVariableExpensesCents)
        XCTAssertEqual(1_800, overview(txs: txs).totalMonthlyIncomeCents)
    }

    func test_costs_beyond_the_income_stay_own_spending() throws {
        let txs = [income(id: 1, cents: 500), expense(id: 2, cents: 300, costOf: 1, day: 11), expense(id: 3, cents: 400, costOf: 1, day: 12)]
        let maps = IouAndLinkedCostCalculations.buildLinkedCostMaps(txs)
        XCTAssertEqual([2 : 300, 3 : 200], maps.coveredByExpense)
        XCTAssertEqual(500, maps.costByIncome[1])
        let o = overview(txs: txs)
        XCTAssertEqual(0, o.totalMonthlyIncomeCents)
        XCTAssertEqual(200, o.unbudgetedVariableExpensesCents)
    }

    func test_hidden_income_or_fixed_expense_carries_no_cost() throws {
        let hidden = [income(id: 1, cents: 2_100).copy { c in c.isHidden = true }, expense(id: 2, cents: 300, costOf: 1)]
        XCTAssertEqual([:] as [Int: Int], IouAndLinkedCostCalculations.buildLinkedCostMaps(hidden).coveredByExpense)
        let fixed = [income(id: 1, cents: 2_100), expense(id: 2, cents: 300, costOf: 1).copy { c in c.fixedItemId = 9 }]
        XCTAssertEqual([:] as [Int: Int], IouAndLinkedCostCalculations.buildLinkedCostMaps(fixed).coveredByExpense)
    }

    func test_backup_keeps_the_cost_link() throws {
        let txs = [income(id: 1, cents: 2_100), expense(id: 2, cents: 300, costOf: 1)]
        let payload = FullBackupPayload(
            accounts: [AccountEntity(id: 1, name: "Giro")], categories: categories, budgets: [],
            allocations: [], fixedItems: [], transactions: txs, rules: [],
            monthlySavings: [], savingsGoals: [], insuranceChecks: [], lifeProfile: nil
        )
        let restored = try BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload))
        XCTAssertEqual(1, restored.transactions.kSingle { it in it.id == 2 }.costOfIncomeTxId)
        XCTAssertNil(restored.transactions.kSingle { it in it.id == 1 }.costOfIncomeTxId)
    }
}
