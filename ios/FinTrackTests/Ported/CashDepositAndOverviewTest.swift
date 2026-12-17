import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/CashDepositAndOverviewTest.kt - expected values are the Kotlin ones.
final class CashDepositAndOverviewTest: XCTestCase {

    lazy var bank = AccountEntity(
        id: 1,
        name: "Commerzbank",
        accountType: AccountType.CHECKING,
        initialBalanceCents: 100_000
    )

    lazy var cash = AccountEntity(
        id: 2,
        name: "Bargeld",
        accountType: AccountType.CASH,
        initialBalanceCents: 0
    )

    lazy var accounts = [bank, cash]

    lazy var incomeCat = CategoryEntity(id: 10, name: "Nebeneinkommen", isIncome: true)

    func tx(id: Int, dateKey: Int, cents: Int, accountId: Int, merchant: String, purpose: String = "", type: String = TransactionType.INCOME, categoryId: Int?? = nil, hash: String? = nil) -> TransactionEntity {
        let categoryId = categoryId ?? incomeCat.id
        let ym = "%04d-%02d".kFormat(dateKey / 10_000, (dateKey / 100) % 100)
        return TransactionEntity(
            id: id,
            merchantName: merchant,
            rawPurpose: purpose,
            amountCents: cents,
            type: type,
            yearMonth: ym,
            dayOfMonth: dateKey % 100,
            dateKey: dateKey,
            accountId: accountId,
            categoryId: categoryId,
            externalHash: hash
        )
    }

    func applyOffsets(txs: [TransactionEntity]) -> [TransactionEntity] {
        let offsets = CashDepositMatcher.analyze(accounts, txs)
        let byOriginalId = offsets.associateBy { it in it.originalDeposit.id }
        let updated = txs.map { it in byOriginalId[it.id]?.updatedDeposit ?? it }
        var nextId = (txs.map(\.id).max() ?? 0) + 100
        let added = offsets.flatMap { it in it.cashTransfers }.map { it in defer { nextId += 1 }; return it.copy { c in c.id = nextId } }
        return updated + added
    }

    func test_larger_card_deposit_deducts_multi_month_cash_earnings_and_zeros_cash_account() throws {
        let txs = [
            tx(id: 1, dateKey: 20260905, cents: 5_000, accountId: cash.id, merchant: "Trinkgeld"),
            tx(id: 2, dateKey: 20261012, cents: 8_000, accountId: cash.id, merchant: "Nachhilfe"),
            tx(id: 3, dateKey: 20261103, cents: 7_000, accountId: cash.id, merchant: "Verkauf"),
            // User deposits 300 EUR onto Commerzbank (200 EUR was already earned in cash, 100 EUR is new)
            tx(id: 4, dateKey: 20261110, cents: 30_000, accountId: bank.id, merchant: "Bargeldeinzahlung", purpose: "BARGELDEINZAHLUNG KARTE 0", hash: "h_dep")
        ]

        let after = applyOffsets(txs: txs)
        let balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).kAssociate { it in ( it.account.id ,  it.balanceCents )}

        // Bargeld drops to 0 EUR; Commerzbank increases by the full 300 EUR
        XCTAssertEqual(0, balances[cash.id])
        XCTAssertEqual(130_000, balances[bank.id])

        // Deposit amount is reduced downward from 300 EUR to 100 EUR while keeping its externalHash
        let updatedDeposit = after.kSingle { it in it.id == 4 }
        XCTAssertEqual(TransactionType.INCOME, updatedDeposit.type)
        XCTAssertEqual(10_000, updatedDeposit.amountCents)
        XCTAssertEqual("h_dep", updatedDeposit.externalHash)
        XCTAssertTrue(updatedDeposit.isTransferReviewed)

        // Nov income = 70 EUR (cash) + 100 EUR (remaining deposit) = 170 EUR (NOT 370 EUR!)
        XCTAssertEqual(17_000, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", [], after, [incomeCat]))
        // YTD income = 50 + 80 + 70 + 100 = 300 EUR (exact total real earnings, zero double counting!)
        XCTAssertEqual(30_000, TrendAndForecastCalculations.computeYearToDateSummary(year: 2026, transactions: after).ongoingIncomeCents)

        // Running analyzer again is idempotent
        XCTAssertTrue(CashDepositMatcher.analyze(accounts, after).isEmpty)
    }

    func test_exact_card_deposit_converts_deposit_to_transfer_and_leaves_cash_at_zero() throws {
        let txs = [
            tx(id: 1, dateKey: 20260905, cents: 5_000, accountId: cash.id, merchant: "Trinkgeld"),
            tx(id: 2, dateKey: 20261012, cents: 15_000, accountId: cash.id, merchant: "Nebenjob"),
            tx(id: 3, dateKey: 20261110, cents: 20_000, accountId: bank.id, merchant: "Bargeldeinzahlung", purpose: "BARGELDEINZAHLUNG KARTE 0", hash: "h_exact")
        ]

        let after = applyOffsets(txs: txs)
        let balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).kAssociate { it in ( it.account.id ,  it.balanceCents )}

        XCTAssertEqual(0, balances[cash.id])
        XCTAssertEqual(120_000, balances[bank.id])

        let updatedDeposit = after.kSingle { it in it.id == 3 }
        XCTAssertTrue(updatedDeposit.isTransferCounterpart)
        XCTAssertEqual("h_exact", updatedDeposit.externalHash)

        // Deposit adds 0 EUR new income in November; total wealth unchanged at 1200 EUR
        XCTAssertEqual(0, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", [], after, [incomeCat]))
        XCTAssertEqual(20_000, TrendAndForecastCalculations.computeYearToDateSummary(year: 2026, transactions: after).ongoingIncomeCents)
    }

    func test_smaller_card_deposit_deducts_only_deposited_amount_and_keeps_remainder_in_cash() throws {
        let txs = [
            tx(id: 1, dateKey: 20260905, cents: 20_000, accountId: cash.id, merchant: "Trinkgeld"),
            tx(id: 2, dateKey: 20261110, cents: 15_000, accountId: bank.id, merchant: "Bareinzahlung")
        ]

        let after = applyOffsets(txs: txs)
        let balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).kAssociate { it in ( it.account.id ,  it.balanceCents )}

        XCTAssertEqual(5_000, balances[cash.id])
        XCTAssertEqual(115_000, balances[bank.id])
        XCTAssertEqual(0, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", [], after, [incomeCat]))
    }

    func test_cash_earned_after_deposit_and_cash_spent_before_deposit_are_respected_accurately() throws {
        let txs = [
            tx(id: 1, dateKey: 20260905, cents: 10_000, accountId: cash.id, merchant: "Trinkgeld"),
            tx(id: 2, dateKey: 20261001, cents: 2_500, accountId: cash.id, merchant: "Bäcker", type: TransactionType.EXPENSE, categoryId: .some(nil)),
            // On Nov 10, available cash is 100 - 25 = 75 EUR
            tx(id: 3, dateKey: 20261110, cents: 10_000, accountId: bank.id, merchant: "Bargeldeinzahlung", purpose: "BARGELDEINZAHLUNG KARTE 0", hash: "h3"),
            // Cash earned AFTER the deposit must NOT be consumed by Nov 10 deposit
            tx(id: 4, dateKey: 20261115, cents: 4_000, accountId: cash.id, merchant: "Nachhilfe")
        ]

        let after = applyOffsets(txs: txs)
        let balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).kAssociate { it in ( it.account.id ,  it.balanceCents )}

        // 75 EUR deducted on Nov 10, 40 EUR earned on Nov 15 -> Bargeld is 40 EUR
        XCTAssertEqual(4_000, balances[cash.id])
        // Bank gets full +100 EUR (75 transfer + 25 reduced income)
        XCTAssertEqual(110_000, balances[bank.id])
        // Reduced deposit is 100 - 75 = 25 EUR
        XCTAssertEqual(2_500, after.kSingle { it in it.id == 3 }.amountCents)
    }

    func test_overview_variable_expense_segments_exclude_fixed_costs_and_match_variable_total() throws {
        let cats = (1...6).map { id in
            CategoryEntity(id: id, name: "Kat \(id)", colorHex: "#00A89D")
        }
        let budgets = (1...5).map { id in
            BudgetEntity(
                id: id,
                name: "Budget \(id)",
                categoryId: id,
                limitCents: 20_000,
                period: BudgetPeriod.MONTHLY,
                colorHex: "#10B981"
            )
        }
        let fixedItems = [
            FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 300_000),
            FixedItemEntity(id: 2, title: "Miete", type: FixedItemType.EXPENSE, amountCents: 90_000, categoryId: 1)
        ]
        let txs = [
            tx(id: 1, dateKey: 20261102, cents: 12_000, accountId: bank.id, merchant: "REWE", type: TransactionType.EXPENSE, categoryId: 1),
            tx(id: 2, dateKey: 20261103, cents: 8_000, accountId: bank.id, merchant: "Zara", type: TransactionType.EXPENSE, categoryId: 2),
            tx(id: 3, dateKey: 20261104, cents: 6_000, accountId: bank.id, merchant: "Cafe", type: TransactionType.EXPENSE, categoryId: 3),
            tx(id: 4, dateKey: 20261105, cents: 5_000, accountId: bank.id, merchant: "Bahn", type: TransactionType.EXPENSE, categoryId: 4),
            tx(id: 5, dateKey: 20261106, cents: 4_000, accountId: bank.id, merchant: "Kino", type: TransactionType.EXPENSE, categoryId: 5),
            // Unbudgeted variable expense in category 6
            tx(id: 6, dateKey: 20261107, cents: 3_500, accountId: bank.id, merchant: "Sonstiges", type: TransactionType.EXPENSE, categoryId: 6)
        ]

        let overview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2026-11",
            financialMonthStartDay: 1,
            fixedItems: fixedItems,
            budgets: budgets,
            categories: cats,
            transactions: txs,
            allocations: []
        )

        let donutSegments = overview.variableExpenseSegments
        // Must NOT include Fixkosten or Frei
        XCTAssertFalse(donutSegments.contains { it in it.id == "fixed" || it.id == "free" })
        // Includes ALL 5 spent budgets individually plus the unbudgeted segment
        XCTAssertEqual(6, donutSegments.count)
        XCTAssertEqual(overview.variableExpensesCents, donutSegments.sumOf { it in it.amountCents })
        XCTAssertEqual(38_500, overview.variableExpensesCents)
        // Sorted descending by amount for clean pie chart presentation
        XCTAssertEqual([12_000, 8_000, 6_000, 5_000, 4_000, 3_500], donutSegments.map { it in it.amountCents })
    }
}
