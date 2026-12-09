package com.example

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.BudgetCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvBankImporter
import com.example.domain.MonthlyTotalCalculations
import com.example.domain.OverviewCalculations
import com.example.domain.TrendAndForecastCalculations
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.TransactionSplitSpec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CashDepositAndOverviewTest {

    private val bank = AccountEntity(
        id = 1L,
        name = "Commerzbank",
        accountType = AccountType.CHECKING,
        initialBalanceCents = 100_000L
    )
    private val cash = AccountEntity(
        id = 2L,
        name = "Bargeld",
        accountType = AccountType.CASH,
        initialBalanceCents = 0L
    )
    private val accounts = listOf(bank, cash)
    private val incomeCat = CategoryEntity(id = 10L, name = "Nebeneinkommen", isIncome = true)

    private fun tx(
        id: Long,
        dateKey: Int,
        cents: Long,
        accountId: Long,
        merchant: String,
        purpose: String = "",
        type: String = TransactionType.INCOME,
        categoryId: Long? = incomeCat.id,
        hash: String? = null
    ): TransactionEntity {
        val ym = "%04d-%02d".format(dateKey / 10_000, (dateKey / 100) % 100)
        return TransactionEntity(
            id = id,
            merchantName = merchant,
            rawPurpose = purpose,
            amountCents = cents,
            type = type,
            yearMonth = ym,
            dayOfMonth = dateKey % 100,
            dateKey = dateKey,
            accountId = accountId,
            categoryId = categoryId,
            externalHash = hash
        )
    }

    private fun applyOffsets(txs: List<TransactionEntity>): List<TransactionEntity> {
        val offsets = CashDepositMatcher.analyze(accounts, txs)
        val byOriginalId = offsets.associateBy { it.originalDeposit.id }
        val updated = txs.map { byOriginalId[it.id]?.updatedDeposit ?: it }
        var nextId = (txs.maxOfOrNull { it.id } ?: 0L) + 100L
        val added = offsets.flatMap { it.cashTransfers }.map { it.copy(id = nextId++) }
        return updated + added
    }

    @Test
    fun `larger card deposit deducts multi-month cash earnings and zeros cash account`() {
        val txs = listOf(
            tx(1, 20260905, 5_000L, cash.id, "Trinkgeld"),
            tx(2, 20261012, 8_000L, cash.id, "Nachhilfe"),
            tx(3, 20261103, 7_000L, cash.id, "Verkauf"),
            // User deposits 300 EUR onto Commerzbank (200 EUR was already earned in cash, 100 EUR is new)
            tx(4, 20261110, 30_000L, bank.id, "Bargeldeinzahlung", "BARGELDEINZAHLUNG KARTE 0", hash = "h_dep")
        )

        val after = applyOffsets(txs)
        val balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).associate { it.account.id to it.balanceCents }

        // Bargeld drops to 0 EUR; Commerzbank increases by the full 300 EUR
        assertEquals(0L, balances[cash.id])
        assertEquals(130_000L, balances[bank.id])

        // Deposit amount is reduced downward from 300 EUR to 100 EUR while keeping its externalHash
        val updatedDeposit = after.single { it.id == 4L }
        assertEquals(TransactionType.INCOME, updatedDeposit.type)
        assertEquals(10_000L, updatedDeposit.amountCents)
        assertEquals("h_dep", updatedDeposit.externalHash)
        assertTrue(updatedDeposit.isTransferReviewed)

        // Nov income = 70 EUR (cash) + 100 EUR (remaining deposit) = 170 EUR (NOT 370 EUR!)
        assertEquals(17_000L, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", emptyList(), after, listOf(incomeCat)))
        // YTD income = 50 + 80 + 70 + 100 = 300 EUR (exact total real earnings, zero double counting!)
        assertEquals(30_000L, TrendAndForecastCalculations.computeYearToDateSummary(2026, after).ongoingIncomeCents)

        // Running analyzer again is idempotent
        assertTrue(CashDepositMatcher.analyze(accounts, after).isEmpty())
    }

    @Test
    fun `exact card deposit converts deposit to transfer and leaves cash at zero`() {
        val txs = listOf(
            tx(1, 20260905, 5_000L, cash.id, "Trinkgeld"),
            tx(2, 20261012, 15_000L, cash.id, "Nebenjob"),
            tx(3, 20261110, 20_000L, bank.id, "Bargeldeinzahlung", "BARGELDEINZAHLUNG KARTE 0", hash = "h_exact")
        )

        val after = applyOffsets(txs)
        val balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).associate { it.account.id to it.balanceCents }

        assertEquals(0L, balances[cash.id])
        assertEquals(120_000L, balances[bank.id])

        val updatedDeposit = after.single { it.id == 3L }
        assertTrue(updatedDeposit.isTransferCounterpart)
        assertEquals("h_exact", updatedDeposit.externalHash)

        // Deposit adds 0 EUR new income in November; total wealth unchanged at 1200 EUR
        assertEquals(0L, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", emptyList(), after, listOf(incomeCat)))
        assertEquals(20_000L, TrendAndForecastCalculations.computeYearToDateSummary(2026, after).ongoingIncomeCents)
    }

    @Test
    fun `smaller card deposit deducts only deposited amount and keeps remainder in cash`() {
        val txs = listOf(
            tx(1, 20260905, 20_000L, cash.id, "Trinkgeld"),
            tx(2, 20261110, 15_000L, bank.id, "Bareinzahlung")
        )

        val after = applyOffsets(txs)
        val balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).associate { it.account.id to it.balanceCents }

        assertEquals(5_000L, balances[cash.id])
        assertEquals(115_000L, balances[bank.id])
        assertEquals(0L, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", emptyList(), after, listOf(incomeCat)))
    }

    @Test
    fun `cash earned after deposit and cash spent before deposit are respected accurately`() {
        val txs = listOf(
            tx(1, 20260905, 10_000L, cash.id, "Trinkgeld"),
            tx(2, 20261001, 2_500L, cash.id, "Bäcker", type = TransactionType.EXPENSE, categoryId = null),
            // On Nov 10, available cash is 100 - 25 = 75 EUR
            tx(3, 20261110, 10_000L, bank.id, "Bargeldeinzahlung", "BARGELDEINZAHLUNG KARTE 0", hash = "h3"),
            // Cash earned AFTER the deposit must NOT be consumed by Nov 10 deposit
            tx(4, 20261115, 4_000L, cash.id, "Nachhilfe")
        )

        val after = applyOffsets(txs)
        val balances = AccountBalanceCalculations.computeAccountBalances(accounts, after).associate { it.account.id to it.balanceCents }

        // 75 EUR deducted on Nov 10, 40 EUR earned on Nov 15 -> Bargeld is 40 EUR
        assertEquals(4_000L, balances[cash.id])
        // Bank gets full +100 EUR (75 transfer + 25 reduced income)
        assertEquals(110_000L, balances[bank.id])
        // Reduced deposit is 100 - 75 = 25 EUR
        assertEquals(2_500L, after.single { it.id == 3L }.amountCents)
    }

    @Test
    fun `csv import, re-import deduplication, manual reconciliation and undo work end-to-end`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val cobaId = repo.upsertAccount(bank.copy(id = 0))
            val cashId = repo.upsertAccount(cash.copy(id = 0))
            val catId = repo.upsertCategory(incomeCat.copy(id = 0))
            val committer = ImportCommitter(repo)

            // Cash earned over two months: 60 + 40 = 100 EUR
            repo.upsertTransaction(tx(0, 20260910, 6_000L, cashId, "Trinkgeld", categoryId = catId))
            repo.upsertTransaction(tx(0, 20261015, 4_000L, cashId, "Nachhilfe", categoryId = catId))

            val csv = """
                Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                10.11.2026;10.11.2026;Einzahlung;BARGELDEINZAHLUNG KARTE 0;150,00
            """.trimIndent()

            val storedAccounts = repo.getAccountsOnce()
            val cobaAccount = storedAccounts.first { it.id == cobaId }
            val parsed = CsvBankImporter.parseCsv(
                csvContent = csv,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = repo.getCategoriesOnce(),
                rules = emptyList(),
                existingTransactions = repo.getAllTransactionsOnce(),
                existingHashes = repo.getAllExternalHashes()
            )
            committer.commit(parsed.items, rememberCategoriesAsRules = false)
            val undoStep = committer.offsetCashDeposits()
            assertNotNull(undoStep)

            val balancesAfter = AccountBalanceCalculations.computeAccountBalances(storedAccounts, repo.getAllTransactionsOnce())
                .associate { it.account.id to it.balanceCents }
            assertEquals(0L, balancesAfter[cashId])
            assertEquals(115_000L, balancesAfter[cobaId])

            val reducedDeposit = repo.getAllTransactionsOnce().single { it.accountId == cobaId }
            assertEquals(5_000L, reducedDeposit.amountCents)
            assertEquals(TransactionType.INCOME, reducedDeposit.type)

            // Re-importing the exact same CSV must detect the reduced deposit as a duplicate!
            val reimported = CsvBankImporter.parseCsv(
                csvContent = csv,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = repo.getCategoriesOnce(),
                rules = emptyList(),
                existingTransactions = repo.getAllTransactionsOnce(),
                existingHashes = repo.getAllExternalHashes()
            )
            assertTrue(reimported.items.single().isDuplicate)

            // Undo reverts both the cash transfer and the deposit reduction
            undoStep!!.revert()
            val balancesUndone = AccountBalanceCalculations.computeAccountBalances(storedAccounts, repo.getAllTransactionsOnce())
                .associate { it.account.id to it.balanceCents }
            assertEquals(10_000L, balancesUndone[cashId])
            assertEquals(115_000L, balancesUndone[cobaId])
            assertEquals(15_000L, repo.getAllTransactionsOnce().single { it.accountId == cobaId }.amountCents)
            // After undo, the user's decision is respected and not re-applied automatically
            assertTrue(CashDepositMatcher.analyze(storedAccounts, repo.getAllTransactionsOnce()).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun `manual cash deposit already offset reconciles cleanly when bank csv arrives later`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val cobaId = repo.upsertAccount(bank.copy(id = 0))
            val cashId = repo.upsertAccount(cash.copy(id = 0))
            val catId = repo.upsertCategory(incomeCat.copy(id = 0))
            val committer = ImportCommitter(repo)

            repo.upsertTransaction(tx(0, 20261005, 10_000L, cashId, "Trinkgeld", categoryId = catId))
            // User manually logs 150 EUR Bareinzahlung on Nov 6 -> immediately offset by 100 EUR cash -> 50 EUR income
            repo.upsertTransaction(tx(0, 20261106, 15_000L, cobaId, "Bareinzahlung", "Bargeld am Automaten", categoryId = catId))
            assertNotNull(committer.offsetCashDeposits())

            // 4 days later Commerzbank CSV arrives with the same 150 EUR deposit
            val csv = """
                Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                10.11.2026;10.11.2026;Einzahlung;BARGELDEINZAHLUNG KARTE 0;150,00
            """.trimIndent()
            val storedAccounts = repo.getAccountsOnce()
            val cobaAccount = storedAccounts.first { it.id == cobaId }
            val parsed = CsvBankImporter.parseCsv(
                csvContent = csv,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = repo.getCategoriesOnce(),
                rules = emptyList(),
                existingTransactions = repo.getAllTransactionsOnce(),
                existingHashes = repo.getAllExternalHashes()
            )
            assertEquals(1, parsed.reconciledManualCount)
            assertNotNull(parsed.items.single().reconcileTargetTxId)

            committer.commit(parsed.items, rememberCategoriesAsRules = false)
            committer.offsetCashDeposits()

            val balances = AccountBalanceCalculations.computeAccountBalances(storedAccounts, repo.getAllTransactionsOnce())
                .associate { it.account.id to it.balanceCents }
            assertEquals(0L, balances[cashId])
            assertEquals(115_000L, balances[cobaId])
            // Still only 50 EUR income on Commerzbank (no duplication!)
            assertEquals(5_000L, repo.getAllTransactionsOnce().single { it.accountId == cobaId }.amountCents)
        } finally {
            db.close()
        }
    }

    @Test
    fun `overview variable expense segments exclude fixed costs and match variable total`() {
        val cats = (1L..6L).map { id ->
            CategoryEntity(id = id, name = "Kat $id", colorHex = "#00A89D")
        }
        val budgets = (1L..5L).map { id ->
            BudgetEntity(
                id = id,
                name = "Budget $id",
                categoryId = id,
                limitCents = 20_000L,
                period = BudgetPeriod.MONTHLY,
                colorHex = "#10B981"
            )
        }
        val fixedItems = listOf(
            FixedItemEntity(id = 1L, title = "Gehalt", type = FixedItemType.INCOME, amountCents = 300_000L),
            FixedItemEntity(id = 2L, title = "Miete", type = FixedItemType.EXPENSE, amountCents = 90_000L, categoryId = 1L)
        )
        val txs = listOf(
            tx(1, 20261102, 12_000L, bank.id, "REWE", type = TransactionType.EXPENSE, categoryId = 1L),
            tx(2, 20261103, 8_000L, bank.id, "Zara", type = TransactionType.EXPENSE, categoryId = 2L),
            tx(3, 20261104, 6_000L, bank.id, "Cafe", type = TransactionType.EXPENSE, categoryId = 3L),
            tx(4, 20261105, 5_000L, bank.id, "Bahn", type = TransactionType.EXPENSE, categoryId = 4L),
            tx(5, 20261106, 4_000L, bank.id, "Kino", type = TransactionType.EXPENSE, categoryId = 5L),
            // Unbudgeted variable expense in category 6
            tx(6, 20261107, 3_500L, bank.id, "Sonstiges", type = TransactionType.EXPENSE, categoryId = 6L)
        )

        val overview = OverviewCalculations.computeOverviewSummary(
            selectedYearMonth = "2026-11",
            financialMonthStartDay = 1,
            fixedItems = fixedItems,
            budgets = budgets,
            categories = cats,
            transactions = txs,
            allocations = emptyList()
        )

        val donutSegments = overview.variableExpenseSegments
        // Must NOT include Fixkosten or Frei
        assertFalse(donutSegments.any { it.id == "fixed" || it.id == "free" })
        // Includes ALL 5 spent budgets individually plus the unbudgeted segment
        assertEquals(6, donutSegments.size)
        assertEquals(overview.variableExpensesCents, donutSegments.sumOf { it.amountCents })
        assertEquals(38_500L, overview.variableExpensesCents)
        // Sorted descending by amount for clean pie chart presentation
        assertEquals(listOf(12_000L, 8_000L, 6_000L, 5_000L, 4_000L, 3_500L), donutSegments.map { it.amountCents })
    }

    @Test
    fun `cash withdrawal creates transfer to auto-created cash account, keeps wealth neutral, and undoes cleanly`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val cobaId = repo.upsertAccount(bank.copy(id = 0))

            // User creates a cash withdrawal ("Geld abheben") without an existing Bargeld account and with blank title
            vm.saveTransactionNow(
                existing = null,
                merchantInput = "",
                rawPurpose = "",
                amountCents = 8_000L,
                type = TransactionType.TRANSFER,
                yearMonth = "2026-11",
                dayOfMonth = 12,
                accountId = cobaId,
                categoryId = null,
                allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
                spreadMonthsCount = 1,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY,
                fixedItemId = null,
                rememberMerchantRule = false,
                transferAccountId = CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
            )

            val storedAccounts = repo.getAccountsOnce()
            val createdCash = storedAccounts.single { CashDepositMatcher.isCashAccount(it) }
            val storedTx = repo.getAllTransactionsOnce().single()
            assertEquals("Geld abheben", storedTx.merchantName)
            assertEquals(TransactionType.TRANSFER, storedTx.type)
            assertEquals(cobaId, storedTx.accountId)
            assertEquals(createdCash.id, storedTx.transferAccountId)

            val balances = AccountBalanceCalculations.computeAccountBalances(storedAccounts, listOf(storedTx), 20261130)
                .associate { it.account.id to it.balanceCents }
            assertEquals(92_000L, balances[cobaId])
            assertEquals(8_000L, balances[createdCash.id])
            assertEquals(100_000L, balances.values.sum())

            val overview = OverviewCalculations.computeOverviewSummary(
                selectedYearMonth = "2026-11",
                financialMonthStartDay = 1,
                fixedItems = emptyList(),
                budgets = emptyList(),
                categories = emptyList(),
                transactions = listOf(storedTx),
                allocations = emptyList(),
                todayDateKey = 20261130
            )
            assertEquals(0L, overview.variableExpensesCents)
            assertEquals(0L, overview.totalMonthlyIncomeCents)

            // Single undo removes both the withdrawal and the auto-created Bargeld account
            vm.undoLastActionNow()
            assertTrue(repo.getAllTransactionsOnce().isEmpty())
            assertFalse(repo.getAccountsOnce().any { CashDepositMatcher.isCashAccount(it) })
        } finally {
            db.close()
        }
    }

    @Test
    fun `csv import auto-detects atm cash withdrawals and reconciles with manual withdrawals without double debit`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val cobaId = repo.upsertAccount(bank.copy(id = 0))
            val cashId = repo.upsertAccount(cash.copy(id = 0))
            val committer = ImportCommitter(repo)

            // Manual ATM withdrawal entered earlier on Nov 5 (50 EUR)
            repo.upsertTransaction(
                TransactionEntity(
                    merchantName = "Automat Bahnhof",
                    amountCents = 5_000L,
                    type = TransactionType.TRANSFER,
                    yearMonth = "2026-11",
                    dayOfMonth = 5,
                    dateKey = 20261105,
                    accountId = cobaId,
                    transferAccountId = cashId,
                    isTransferReviewed = true
                )
            )

            // Bank CSV arrives with two ATM withdrawals: the 50 EUR one (reconciled) and a new 100 EUR one
            val csv = """
                Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                06.11.2026;06.11.2026;Auszahlung;BARGELDAUSZAHLUNG GA NR00123456;-50,00
                14.11.2026;14.11.2026;Auszahlung;GA NR00987654 GELDAUTOMAT SPARKASSE;-100,00
            """.trimIndent()

            val storedAccounts = repo.getAccountsOnce()
            val cobaAccount = storedAccounts.first { it.id == cobaId }
            val parsed = CsvBankImporter.parseCsv(
                csvContent = csv,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = emptyList(),
                rules = emptyList(),
                existingTransactions = repo.getAllTransactionsOnce(),
                existingHashes = repo.getAllExternalHashes()
            )
            assertEquals(2, parsed.items.size)
            assertTrue(parsed.items.all { it.type == TransactionType.TRANSFER && it.transferAccountId == cashId && !it.needsCategoryReview })
            assertEquals(1, parsed.reconciledManualCount)

            committer.commit(parsed.items, rememberCategoriesAsRules = false)

            val allTxs = repo.getAllTransactionsOnce()
            assertEquals(2, allTxs.size)
            assertTrue(allTxs.any { it.merchantName == "Automat Bahnhof" && !it.externalHash.isNullOrBlank() })

            val balances = AccountBalanceCalculations.computeAccountBalances(storedAccounts, allTxs, 20261130)
                .associate { it.account.id to it.balanceCents }
            // Commerzbank: 1000 - 50 - 100 = 850 EUR; Bargeld: +150 EUR
            assertEquals(85_000L, balances[cobaId])
            assertEquals(15_000L, balances[cashId])
        } finally {
            db.close()
        }
    }

    @Test
    fun `splitting supermarket booking into expense and cash withdrawal preserves csv duplicate protection and undo`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val committer = ImportCommitter(repo)
            val cobaId = repo.upsertAccount(bank.copy(id = 0))
            val cashId = repo.upsertAccount(cash.copy(id = 0))
            val foodCatId = repo.upsertCategory(CategoryEntity(name = "Lebensmittel", isIncome = false))

            val csv = """
                Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                15.11.2026;15.11.2026;Kartenzahlung;REWE SAGT DANKE;-73,50
            """.trimIndent()

            val storedAccounts = repo.getAccountsOnce()
            val cobaAccount = storedAccounts.first { it.id == cobaId }
            val initialParsed = CsvBankImporter.parseCsv(
                csvContent = csv,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = repo.getCategoriesOnce(),
                rules = emptyList(),
                existingTransactions = emptyList(),
                existingHashes = emptySet()
            )
            committer.commit(initialParsed.items, rememberCategoriesAsRules = false)

            val importedRewe = repo.getAllTransactionsOnce().single()
            assertEquals(7_350L, importedRewe.amountCents)

            // Split off 50,00 EUR as cash withdrawal at the checkout -> 23,50 EUR groceries + 50,00 EUR -> Bargeld
            vm.saveTransactionNow(
                existing = importedRewe,
                merchantInput = importedRewe.merchantName,
                rawPurpose = importedRewe.rawPurpose,
                amountCents = importedRewe.amountCents,
                type = TransactionType.EXPENSE,
                yearMonth = importedRewe.yearMonth,
                dayOfMonth = importedRewe.dayOfMonth,
                accountId = cobaId,
                categoryId = foodCatId,
                allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
                spreadMonthsCount = 1,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY,
                fixedItemId = null,
                rememberMerchantRule = false,
                splitSpec = TransactionSplitSpec(
                    splitAmountCents = 5_000L,
                    splitType = TransactionType.TRANSFER,
                    splitMerchantName = "",
                    splitTransferTargetAccountId = cashId
                )
            )

            val afterSplit = repo.getAllTransactionsOnce()
            assertEquals(2, afterSplit.size)
            val reducedRewe = afterSplit.single { it.id == importedRewe.id }
            val cashPart = afterSplit.single { it.id != importedRewe.id }
            assertEquals(2_350L, reducedRewe.amountCents)
            assertEquals(importedRewe.externalHash, reducedRewe.externalHash)
            assertEquals(5_000L, cashPart.amountCents)
            assertEquals(TransactionType.TRANSFER, cashPart.type)
            assertEquals(cashId, cashPart.transferAccountId)

            val balances = AccountBalanceCalculations.computeAccountBalances(storedAccounts, afterSplit, 20261130)
                .associate { it.account.id to it.balanceCents }
            assertEquals(100_000L - 7_350L, balances[cobaId])
            assertEquals(5_000L, balances[cashId])

            val foodBudget = BudgetEntity(id = 1L, name = "Lebensmittel", categoryId = foodCatId, limitCents = 20_000L)
            val progress = BudgetCalculations.computeBudgetProgressList(
                budgets = listOf(foodBudget),
                categories = repo.getCategoriesOnce(),
                transactions = afterSplit,
                allocations = emptyList(),
                selectedYearMonth = "2026-11"
            ).single()
            assertEquals(2_350L, progress.spentCents)

            // Re-importing the exact same CSV (Tier 1 hash) AND with an altered hash (Tier 2 originalBankAmountCents) must skip as duplicate!
            val reimportedHash = CsvBankImporter.parseCsv(
                csvContent = csv,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = repo.getCategoriesOnce(),
                rules = emptyList(),
                existingTransactions = afterSplit,
                existingHashes = repo.getAllExternalHashes()
            )
            assertTrue(reimportedHash.items.single().isDuplicate)

            val alteredHashTxs = afterSplit.map { if (it.id == reducedRewe.id) it.copy(externalHash = "legacy_other_hash") else it }
            val reimportedContent = CsvBankImporter.parseCsv(
                csvContent = csv,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = repo.getCategoriesOnce(),
                rules = emptyList(),
                existingTransactions = alteredHashTxs,
                existingHashes = setOf("legacy_other_hash")
            )
            assertTrue(reimportedContent.items.single().isDuplicate)

            // Undo merges the split back into the original 73,50 EUR booking
            vm.undoLastActionNow()
            val afterUndo = repo.getAllTransactionsOnce()
            assertEquals(1, afterUndo.size)
            assertEquals(7_350L, afterUndo.single().amountCents)
        } finally {
            db.close()
        }
    }

    @Test
    fun `manual bargeld to bank without bargeld in title works as transfer and as income flag and reconciles with bank csv`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            val committer = ImportCommitter(repo)
            val cobaId = repo.upsertAccount(bank.copy(id = 0))
            val cashId = repo.upsertAccount(cash.copy(id = 0, initialBalanceCents = 25_000L))
            val catId = repo.upsertCategory(incomeCat.copy(id = 0))

            // Way A: Direct manual transfer Bargeld -> Commerzbank with title "Flohmarkt" (NO "Bargeld" in title!)
            vm.saveTransactionNow(
                existing = null,
                merchantInput = "Flohmarkt",
                rawPurpose = "",
                amountCents = 15_000L,
                type = TransactionType.TRANSFER,
                yearMonth = "2026-11",
                dayOfMonth = 6,
                accountId = cashId,
                categoryId = null,
                allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
                spreadMonthsCount = 1,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY,
                fixedItemId = null,
                rememberMerchantRule = false,
                transferAccountId = cobaId
            )

            var storedAccounts = repo.getAccountsOnce()
            var balances = AccountBalanceCalculations.computeAccountBalances(storedAccounts, repo.getAllTransactionsOnce(), 20261130)
                .associate { it.account.id to it.balanceCents }
            assertEquals(10_000L, balances[cashId])
            assertEquals(115_000L, balances[cobaId])
            assertEquals("Flohmarkt", repo.getAllTransactionsOnce().single().merchantName)

            // 4 days later Commerzbank CSV arrives with BARGELDEINZAHLUNG KARTE 0 for 150,00 EUR -> reconciles without double counting!
            val csv1 = """
                Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                10.11.2026;10.11.2026;Einzahlung;BARGELDEINZAHLUNG KARTE 0;150,00
            """.trimIndent()
            val cobaAccount = storedAccounts.first { it.id == cobaId }
            val parsed1 = CsvBankImporter.parseCsv(
                csvContent = csv1,
                targetAccount = cobaAccount,
                allAccounts = storedAccounts,
                categories = repo.getCategoriesOnce(),
                rules = emptyList(),
                existingTransactions = repo.getAllTransactionsOnce(),
                existingHashes = repo.getAllExternalHashes()
            )
            assertEquals(1, parsed1.reconciledManualCount)
            committer.commit(parsed1.items, rememberCategoriesAsRules = false)
            committer.offsetCashDeposits()

            balances = AccountBalanceCalculations.computeAccountBalances(storedAccounts, repo.getAllTransactionsOnce(), 20261130)
                .associate { it.account.id to it.balanceCents }
            assertEquals(10_000L, balances[cashId])
            assertEquals(115_000L, balances[cobaId])
            assertTrue(repo.getAllTransactionsOnce().any { it.merchantName == "Flohmarkt" })

            // Way B: Manual Einnahme on Commerzbank titled "Verkauf Sofa" (160 EUR, NO "Bargeld" in title!) with isManualCashDeposit = true
            // Remaining cash is 100 EUR -> 100 EUR deducted from Bargeld, 60 EUR kept as new income titled "Verkauf Sofa"
            vm.saveTransactionNow(
                existing = null,
                merchantInput = "Verkauf Sofa",
                rawPurpose = "",
                amountCents = 16_000L,
                type = TransactionType.INCOME,
                yearMonth = "2026-11",
                dayOfMonth = 18,
                accountId = cobaId,
                categoryId = catId,
                allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
                spreadMonthsCount = 1,
                incomeAllocationScope = IncomeAllocationScope.MONTHLY,
                fixedItemId = null,
                rememberMerchantRule = false,
                isManualCashDeposit = true
            )

            storedAccounts = repo.getAccountsOnce()
            val allAfterWayB = repo.getAllTransactionsOnce()
            balances = AccountBalanceCalculations.computeAccountBalances(storedAccounts, allAfterWayB, 20261130)
                .associate { it.account.id to it.balanceCents }
            assertEquals(0L, balances[cashId])
            assertEquals(131_000L, balances[cobaId])
            val sofaBooking = allAfterWayB.single { it.merchantName == "Verkauf Sofa" }
            assertEquals(6_000L, sofaBooking.amountCents)
            assertEquals(TransactionType.INCOME, sofaBooking.type)
        } finally {
            db.close()
        }
    }
}
