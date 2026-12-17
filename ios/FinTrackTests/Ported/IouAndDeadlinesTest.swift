import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/IouAndDeadlinesTest.kt - expected values are the Kotlin ones.
final class IouAndDeadlinesTest: XCTestCase {

    func test_multi_person_iou_reduces_own_budget_immediately_while_keeping_real_bank_balance_and_neutralizes_repayment() throws {
        let giro = AccountEntity(id: 1, name: "Girokonto", initialBalanceCents: 100_000)
        let gastroCat = CategoryEntity(id: 5, name: "Freizeit", isIncome: false)
        let gastroBudget = BudgetEntity(id: 1, name: "Freizeit", categoryId: gastroCat.id, limitCents: 20_000)

        // Paid 30,00 € for dinner with Max (10 €) and Lisa (10 €) -> own share is 10,00 €
        let dinnerTx = TransactionEntity(
            id: 10,
            merchantName: "Pizzeria",
            amountCents: 3_000,
            type: TransactionType.EXPENSE,
            yearMonth: "2026-11",
            dayOfMonth: 10,
            dateKey: 20261110,
            accountId: giro.id,
            categoryId: gastroCat.id
        )
        let maxShare = IouShareEntity(
            id: 1,
            expenseTransactionId: dinnerTx.id,
            personName: "Max Mustermann",
            amountCents: 1_000,
            isSettled: false
        )
        let lisaShare = IouShareEntity(
            id: 2,
            expenseTransactionId: dinnerTx.id,
            personName: "Lisa",
            amountCents: 1_000,
            isSettled: false
        )

        // 1. Bank balance drops by full 30 € (to 970 €), but budget & overview count only own 10 €!
        let balancesBeforeRepay = AccountBalanceCalculations.computeAccountBalances(
            [giro],
            [dinnerTx],
            todayKey: 20261115
        )
        XCTAssertEqual(97_000, balancesBeforeRepay.kSingle().balanceCents)

        let progress = BudgetCalculations.computeBudgetProgressList(
            budgets: [gastroBudget],
            categories: [gastroCat],
            transactions: [dinnerTx],
            allocations: [],
            selectedYearMonth: "2026-11",
            iouShares: [maxShare, lisaShare]
        ).kSingle()
        XCTAssertEqual(1_000, progress.spentCents)

        // 2. Max sends 10,00 € back via bank transfer -> IouMatcher suggests pairing it!
        let maxRepaymentTx = TransactionEntity(
            id: 11,
            merchantName: "Max Mustermann",
            rawPurpose: "Pizza gestern",
            amountCents: 1_000,
            type: TransactionType.INCOME,
            yearMonth: "2026-11",
            dayOfMonth: 12,
            dateKey: 20261112,
            accountId: giro.id
        )
        let openItems = IouMatcher.buildOpenIouItems(
            [maxShare, lisaShare],
            [dinnerTx, maxRepaymentTx]
        )
        XCTAssertEqual(2, openItems.count)
        let maxOpenItem = openItems.kFirst { it in it.share.id == maxShare.id }
        XCTAssertNotNil(maxOpenItem.suggestedRepaymentTx)
        XCTAssertEqual(maxRepaymentTx.id, maxOpenItem.suggestedRepaymentTx!.id)

        // 3. Once linked, bank balance rises by +10 € (to 980 €), while monthly income remains 0 €!
        let settledMaxShare = maxShare.copy { c in c.isSettled = true; c.settledByTransactionId = maxRepaymentTx.id }
        let balancesAfterRepay = AccountBalanceCalculations.computeAccountBalances(
            [giro],
            [dinnerTx, maxRepaymentTx],
            todayKey: 20261115
        )
        XCTAssertEqual(98_000, balancesAfterRepay.kSingle().balanceCents)
        XCTAssertEqual(
            0,
            MonthlyTotalCalculations.computeMonthlyIncomeCents(
                "2026-11",
                [],
                [dinnerTx, maxRepaymentTx], [], [],
                [settledMaxShare, lisaShare]
            )
        )
    }

    func test_contract_deadline_warnings_trigger_at_14_and_3_days_skip_cancelled_contracts_and_extend_to_next_cycle() throws {
        let dslContract = FixedItemEntity(
            id: 4,
            title: "DSL Glasfaser",
            type: FixedItemType.EXPENSE,
            amountCents: 3_999,
            interval: BillingInterval.MONTHLY,
            isContract: true,
            cancellationNoticeDays: 30,
            contractEndDate: "31.12.2026", // Last cancellation day = 01.12.2026
            isCancelled: false
        )

        // 20 days before deadline -> no warning yet for 14-day window
        XCTAssertTrue(ContractDeadlines.computeActiveWarnings([dslContract], todayDateKey: 20261110, leadDays: 14).isEmpty)

        // 11 days before deadline -> active non-urgent warning
        let warn11 = ContractDeadlines.computeActiveWarnings([dslContract], todayDateKey: 20261120, leadDays: 14)
        XCTAssertEqual(1, warn11.count)
        XCTAssertEqual(11, warn11.kSingle().daysUntilDeadline)
        XCTAssertFalse(warn11.kSingle().isUrgent)

        // 2 days before deadline -> urgent warning!
        let warn2 = ContractDeadlines.computeActiveWarnings([dslContract], todayDateKey: 20261129, leadDays: 14)
        XCTAssertEqual(1, warn2.count)
        XCTAssertTrue(warn2.kSingle().isUrgent)

        // Marked as cancelled -> warning disappears immediately
        XCTAssertTrue(
            ContractDeadlines.computeActiveWarnings(
                [dslContract.copy { c in c.isCancelled = true }],
                todayDateKey: 20261129,
                leadDays: 14
            ).isEmpty
        )

        // Extend to next cycle -> 31.12.2027
        let nextEnd = ContractDeadlines.advanceContractEndDate(dslContract, 20261129)
        XCTAssertEqual("31.12.2027", nextEnd)
    }

    func test_daily_available_budget_divides_by_remaining_days_including_today_and_handles_last_day_of_month_safely() throws {
        let salary = FixedItemEntity(id: 1, title: "Gehalt", type: FixedItemType.INCOME, amountCents: 300_000)

        // 21.11.2026: 9 days after today -> 10 days including today -> 3.000 € / 10 = 300 €/day
        let midMonth = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2026-11",
            financialMonthStartDay: 1,
            fixedItems: [salary],
            budgets: [],
            categories: [],
            transactions: [],
            allocations: [],
            todayDateKey: 20261121
        )
        XCTAssertEqual(9, midMonth.remainingDays)
        XCTAssertEqual(30_000, midMonth.dailyAvailableCents)

        // 30.11.2026 (last day of month): remainingDays == 0 -> full availableCents for today, no division by zero
        let lastDay = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth: "2026-11",
            financialMonthStartDay: 1,
            fixedItems: [salary],
            budgets: [],
            categories: [],
            transactions: [],
            allocations: [],
            todayDateKey: 20261130
        )
        XCTAssertEqual(0, lastDay.remainingDays)
        XCTAssertEqual(300_000, lastDay.dailyAvailableCents)
    }
}
