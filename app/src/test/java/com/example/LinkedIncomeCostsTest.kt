package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.AnnualPoolCalculations
import com.example.domain.BackupSerializer
import com.example.domain.FullBackupPayload
import com.example.domain.IouAndLinkedCostCalculations
import com.example.domain.OverviewCalculations
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Costs linked to an income ("Versand für Verkauf"): the income counts net, also towards its savings goal. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LinkedIncomeCostsTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val ym = "2026-12"

    private fun income(id: Long, cents: Long, goalId: Long? = null, day: Int = 10, categoryId: Long? = 1) = TransactionEntity(
        id = id, merchantName = "Verkauf Jacke", amountCents = cents, type = TransactionType.INCOME,
        yearMonth = ym, dayOfMonth = day, dateKey = 20261200 + day, accountId = 1, categoryId = categoryId,
        incomeAllocationScope = if (goalId != null) IncomeAllocationScope.SAVINGS_GOAL else IncomeAllocationScope.MONTHLY,
        savingsGoalId = goalId
    )

    private fun expense(id: Long, cents: Long, costOf: Long? = null, day: Int = 11, yearMonth: String = ym) = TransactionEntity(
        id = id, merchantName = "DHL Versand", amountCents = cents, type = TransactionType.EXPENSE,
        yearMonth = yearMonth, dayOfMonth = day, dateKey = yearMonth.replace("-", "").toInt() * 100 + day, accountId = 1,
        categoryId = 2, costOfIncomeTxId = costOf
    )

    private val categories = listOf(
        CategoryEntity(id = 1, name = "Verkäufe", isIncome = true),
        CategoryEntity(id = 2, name = "Versand")
    )

    private fun overview(txs: List<TransactionEntity>, yearMonth: String = ym) = OverviewCalculations.computeOverviewSummary(
        selectedYearMonth = yearMonth,
        financialMonthStartDay = 1,
        fixedItems = emptyList(),
        budgets = emptyList(),
        categories = categories,
        transactions = txs,
        allocations = emptyList()
    )

    // --- Calculator ---------------------------------------------------------------------------------------

    @Test
    fun `cost of a savings goal income is not own spending and the goal gets the net amount`() {
        val txs = listOf(income(1, 2_100, goalId = 7), expense(2, 300, costOf = 1))
        val maps = IouAndLinkedCostCalculations.buildLinkedCostMaps(txs)
        assertEquals(mapOf(2L to 300L), maps.coveredByExpense)
        assertEquals(1_800L, IouAndLinkedCostCalculations.netGoalCreditCents(txs[0], maps.costByIncome))
        assertEquals(1_800L, AnnualPoolCalculations.computeTotalSavedInYearCents(2026, emptyList(), txs))

        val o = overview(txs)
        assertEquals(0L, o.totalMonthlyIncomeCents)
        assertEquals(0L, o.availableCents)
    }

    @Test
    fun `cost of a normal income makes it count net`() {
        val linked = overview(listOf(income(1, 2_100), expense(2, 300, costOf = 1)))
        assertEquals(1_800L, linked.totalMonthlyIncomeCents)
        assertEquals(1_800L, linked.availableCents)
        assertEquals(0L, linked.unbudgetedVariableExpensesCents)

        // Without the link the shipping is an expense of its own
        val unlinked = overview(listOf(income(1, 2_100), expense(2, 300)))
        assertEquals(2_100L, unlinked.totalMonthlyIncomeCents)
        assertEquals(300L, unlinked.unbudgetedVariableExpensesCents)
    }

    @Test
    fun `cost paid in another month is left out there and deducted from the income`() {
        val txs = listOf(income(1, 2_100), expense(2, 300, costOf = 1, day = 28, yearMonth = "2026-11"))
        assertEquals(0L, overview(txs, "2026-11").unbudgetedVariableExpensesCents)
        assertEquals(1_800L, overview(txs).totalMonthlyIncomeCents)
    }

    @Test
    fun `costs beyond the income stay own spending`() {
        val txs = listOf(income(1, 500), expense(2, 300, costOf = 1, day = 11), expense(3, 400, costOf = 1, day = 12))
        val maps = IouAndLinkedCostCalculations.buildLinkedCostMaps(txs)
        assertEquals(mapOf(2L to 300L, 3L to 200L), maps.coveredByExpense)
        assertEquals(500L, maps.costByIncome[1L])
        val o = overview(txs)
        assertEquals(0L, o.totalMonthlyIncomeCents)
        assertEquals(200L, o.unbudgetedVariableExpensesCents)
    }

    @Test
    fun `hidden income or fixed expense carries no cost`() {
        val hidden = listOf(income(1, 2_100).copy(isHidden = true), expense(2, 300, costOf = 1))
        assertEquals(emptyMap<Long, Long>(), IouAndLinkedCostCalculations.buildLinkedCostMaps(hidden).coveredByExpense)
        val fixed = listOf(income(1, 2_100), expense(2, 300, costOf = 1).copy(fixedItemId = 9))
        assertEquals(emptyMap<Long, Long>(), IouAndLinkedCostCalculations.buildLinkedCostMaps(fixed).coveredByExpense)
    }

    // --- ViewModel: savings goal progress follows the links ---------------------------------------------------

    private fun <T> withVm(block: suspend (FinanzKompassViewModel, FinanceRepository) -> T): T = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            block(FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false), FinanceRepository(db.dao()))
        } finally {
            db.close()
        }
    }

    private suspend fun FinanzKompassViewModel.save(
        tx: TransactionEntity?,
        cents: Long,
        type: String,
        goalId: Long? = null,
        costIds: List<Long>? = null,
        merchant: String = tx?.merchantName ?: "Verkauf Jacke"
    ) = saveTransactionNow(
        existing = tx,
        merchantInput = merchant,
        rawPurpose = "",
        amountCents = cents,
        type = type,
        yearMonth = ym,
        dayOfMonth = tx?.dayOfMonth ?: 10,
        accountId = 1,
        categoryId = tx?.categoryId,
        allocationMode = ExpenseAllocationMode.SINGLE_MONTH,
        spreadMonthsCount = 1,
        incomeAllocationScope = if (goalId != null) IncomeAllocationScope.SAVINGS_GOAL else IncomeAllocationScope.MONTHLY,
        fixedItemId = null,
        rememberMerchantRule = false,
        savingsGoalId = goalId,
        linkedCostExpenseIds = costIds
    )

    private suspend fun goalCents(repo: FinanceRepository, id: Long) = repo.getSavingsGoalsOnce().single { it.id == id }.currentCents
    private suspend fun tx(repo: FinanceRepository, id: Long) = repo.getAllTransactionsOnce().single { it.id == id }

    @Test
    fun `linking shipping to a goal income credits only the net amount, undo restores`() = withVm { vm, repo ->
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val goal = repo.upsertSavingsGoal(SavingsGoalEntity(name = "Urlaub", targetCents = 100_000, currentCents = 5_000))
        val shippingId = repo.upsertTransaction(expense(0, 300))

        // New income with goal and shipping in one save
        vm.save(null, 2_100, TransactionType.INCOME, goalId = goal, costIds = listOf(shippingId))
        val incomeId = repo.getAllTransactionsOnce().single { it.type == TransactionType.INCOME }.id
        assertEquals(incomeId, tx(repo, shippingId).costOfIncomeTxId)
        assertEquals(6_800L, goalCents(repo, goal))

        // Saving the income again without touching the costs keeps them
        vm.save(tx(repo, incomeId), 2_100, TransactionType.INCOME, goalId = goal)
        assertEquals(6_800L, goalCents(repo, goal))

        // Shipping gets more expensive: the goal follows
        vm.save(tx(repo, shippingId), 450, TransactionType.EXPENSE)
        assertEquals(incomeId, tx(repo, shippingId).costOfIncomeTxId)
        assertEquals(6_650L, goalCents(repo, goal))
        vm.undoLastActionNow()
        assertEquals(6_800L, goalCents(repo, goal))

        // Releasing the cost credits the full sale
        vm.save(tx(repo, incomeId), 2_100, TransactionType.INCOME, goalId = goal, costIds = emptyList())
        assertNull(tx(repo, shippingId).costOfIncomeTxId)
        assertEquals(7_100L, goalCents(repo, goal))
        vm.undoLastActionNow()
        assertEquals(incomeId, tx(repo, shippingId).costOfIncomeTxId)
        assertEquals(6_800L, goalCents(repo, goal))
    }

    @Test
    fun `deleting the shipping or the income moves the goal and undo brings both back`() = withVm { vm, repo ->
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val goal = repo.upsertSavingsGoal(SavingsGoalEntity(name = "Urlaub", targetCents = 100_000, currentCents = 0))
        val shippingId = repo.upsertTransaction(expense(0, 300))
        vm.save(null, 2_100, TransactionType.INCOME, goalId = goal, costIds = listOf(shippingId))
        val incomeId = repo.getAllTransactionsOnce().single { it.type == TransactionType.INCOME }.id
        assertEquals(1_800L, goalCents(repo, goal))

        vm.deleteTransactionNow(tx(repo, shippingId))
        assertEquals(2_100L, goalCents(repo, goal))
        vm.undoLastActionNow()
        assertEquals(1_800L, goalCents(repo, goal))

        vm.deleteTransactionNow(tx(repo, incomeId))
        assertNull(tx(repo, shippingId).costOfIncomeTxId)
        assertEquals(0L, goalCents(repo, goal))
        vm.undoLastActionNow()
        assertEquals(incomeId, tx(repo, shippingId).costOfIncomeTxId)
        assertEquals(1_800L, goalCents(repo, goal))
    }

    @Test
    fun `switching the goal moves the net amount and turning the income into an expense releases its costs`() = withVm { vm, repo ->
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        val a = repo.upsertSavingsGoal(SavingsGoalEntity(name = "A", targetCents = 100_000, currentCents = 0))
        val b = repo.upsertSavingsGoal(SavingsGoalEntity(name = "B", targetCents = 100_000, currentCents = 0))
        val shippingId = repo.upsertTransaction(expense(0, 300))
        vm.save(null, 2_100, TransactionType.INCOME, goalId = a, costIds = listOf(shippingId))
        val incomeId = repo.getAllTransactionsOnce().single { it.type == TransactionType.INCOME }.id

        vm.save(tx(repo, incomeId), 2_100, TransactionType.INCOME, goalId = b)
        assertEquals(0L, goalCents(repo, a))
        assertEquals(1_800L, goalCents(repo, b))

        vm.save(tx(repo, incomeId), 2_100, TransactionType.EXPENSE)
        assertNull(tx(repo, shippingId).costOfIncomeTxId)
        assertEquals(0L, goalCents(repo, b))
    }

    // --- Migration and backup ------------------------------------------------------------------------------

    @Test
    fun `migration 14 to 15 adds the cost link and keeps bookings`() {
        val name = "migration-14-15.db"
        app.deleteDatabase(name)
        val schema = org.json.JSONObject(java.io.File("schemas/com.example.data.db.AppDatabase/14.json").readText()).getJSONObject("database")
        androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(app)
                .name(name)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(14) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        val entities = schema.getJSONArray("entities")
                        for (i in 0 until entities.length()) {
                            val entity = entities.getJSONObject(i)
                            val table = entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                            val indices = entity.optJSONArray("indices") ?: continue
                            for (j in 0 until indices.length()) {
                                db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                            }
                        }
                        val setup = schema.getJSONArray("setupQueries")
                        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
                        db.execSQL("INSERT INTO accounts (id, name, accountType, initialBalanceCents, iconKey, colorHex, sortOrder) VALUES (1, 'Giro', 'CHECKING', 0, 'a', '#000000', 0)")
                        db.execSQL("INSERT INTO transactions (id, merchantName, rawPurpose, amountCents, type, yearMonth, dayOfMonth, dateKey, accountId, allocationMode, spreadStartYearMonth, spreadMonthsCount, incomeAllocationScope, isAutoGeneratedFixed, isHidden, isCategoryManual, createdAt) VALUES (1, 'DHL', '', 300, 'EXPENSE', '2026-12', 5, 20261205, 1, 'SINGLE_MONTH', '2026-12', 1, 'MONTHLY', 0, 0, 0, 0)")
                    }

                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        ).use { it.writableDatabase }

        val db = Room.databaseBuilder(app, AppDatabase::class.java, name)
            .addMigrations(*AppDatabase.ALL_MIGRATIONS)
            .allowMainThreadQueries()
            .build()
        try {
            val tx = runBlocking { db.dao().getAllTransactionsOnce() }.single()
            assertNull(tx.costOfIncomeTxId)
            assertEquals(300L, tx.amountCents)
        } finally {
            db.close()
            app.deleteDatabase(name)
        }
    }

    @Test
    fun `backup keeps the cost link`() {
        val txs = listOf(income(1, 2_100), expense(2, 300, costOf = 1))
        val payload = FullBackupPayload(
            accounts = listOf(AccountEntity(id = 1, name = "Giro")), categories = categories, budgets = emptyList(),
            allocations = emptyList(), fixedItems = emptyList(), transactions = txs, rules = emptyList(),
            monthlySavings = emptyList(), savingsGoals = emptyList(), insuranceChecks = emptyList(), lifeProfile = null
        )
        val restored = BackupSerializer.parseFullJson(BackupSerializer.exportFullJson(payload))
        assertEquals(1L, restored.transactions.single { it.id == 2L }.costOfIncomeTxId)
        assertNull(restored.transactions.single { it.id == 1L }.costOfIncomeTxId)
    }
}
