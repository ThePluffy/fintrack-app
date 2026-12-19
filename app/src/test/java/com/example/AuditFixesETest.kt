package com.example

import android.app.Application
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.PlannerScenarioEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.OverviewCalculations
import com.example.domain.PlannerCalculations
import com.example.domain.PlannerItem
import com.example.viewmodel.BankStatus
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Regression tests for the audit of 19.12.2026: widget with the carried minus, reset locks, planner scenarios. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditFixesETest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun <T> withVm(block: suspend CoroutineScope.(FinanzKompassViewModel, FinanceRepository) -> T): T = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
        try {
            block(this, vm, FinanceRepository(db.dao()))
        } finally {
            vm.preferences.clearAll()
            db.close()
        }
    }

    private suspend fun waitUntil(what: String, condition: suspend () -> Boolean) {
        repeat(100) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            delay(50)
        }
        throw AssertionError("Timed out waiting for: $what")
    }

    private fun expense(cents: Long, ym: String, day: Int, accountId: Long = 1L) = TransactionEntity(
        merchantName = "Laden", amountCents = cents, type = TransactionType.EXPENSE, yearMonth = ym,
        dayOfMonth = day, dateKey = ym.replace("-", "").toInt() * 100 + day, accountId = accountId
    )

    private fun income(cents: Long, ym: String, day: Int) = expense(cents, ym, day).copy(type = TransactionType.INCOME)

    // --- 1: the widget's overview takes the minus of the month before over, like the app ----------------------

    private fun overviewWithCarry(transactions: List<TransactionEntity>, off: Set<String> = emptySet()) =
        OverviewCalculations.computeOverviewWithCarry(
            selectedYearMonth = "2026-12",
            currentYearMonth = "2026-12",
            firstYearMonth = "2026-11",
            carryOffMonths = off,
            financialMonthStartDay = 1,
            fixedItems = emptyList(),
            budgets = emptyList(),
            categories = emptyList(),
            transactions = transactions,
            allocations = emptyList(),
            todayDateKey = 20261219,
            iouShares = emptyList()
        )

    @Test
    fun `overview with carry takes over the minus of the month before`() {
        val txs = listOf(income(100_000, "2026-11", 1), expense(130_000, "2026-11", 5), income(200_000, "2026-12", 1))
        val plain = OverviewCalculations.computeOverviewSummary(
            "2026-12", 1, emptyList(), emptyList(), emptyList(), txs, emptyList(), 20261219
        )
        val result = overviewWithCarry(txs)
        assertEquals(30_000L, result.carry.carriedCents)
        assertEquals(30_000L, result.overview.carriedDeficitCents)
        assertEquals(plain.availableCents - 30_000L, result.overview.availableCents)
        // Switched off for December: nothing taken over
        assertEquals(plain.availableCents, overviewWithCarry(txs, off = setOf("2026-12")).overview.availableCents)
    }

    // --- 3: deleting all bookings / all data waits for a running bank action -----------------------------------

    private fun actionLockOf(vm: FinanzKompassViewModel): Mutex {
        val field = FinanzKompassViewModel::class.java.getDeclaredField("bankStatus").apply { isAccessible = true }
        return (field.get(vm) as BankStatus).actionLock
    }

    @Test
    fun `deleting all bookings waits for a running bank action`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        repo.upsertTransaction(expense(1_000, "2026-11", 10, giro))
        val lock = actionLockOf(vm)
        lock.lock()
        val deleting = async { vm.deleteAllTransactionsOnlyNow() }
        delay(300)
        assertEquals("nothing is deleted while the bank action runs", 1, repo.getAllTransactionsOnce().size)
        lock.unlock()
        assertTrue(deleting.await())
        assertTrue(repo.getAllTransactionsOnce().isEmpty())
    }

    @Test
    fun `resetting all data and its undo wait for a running bank action`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        repo.upsertTransaction(expense(1_000, "2026-11", 10, giro))
        val lock = actionLockOf(vm)

        lock.lock()
        val resetting = async { vm.deleteEverythingAndResetNow() }
        delay(300)
        assertEquals(1, repo.getAllTransactionsOnce().size)
        lock.unlock()
        assertTrue(resetting.await())
        assertTrue(repo.getAllTransactionsOnce().isEmpty())

        lock.lock()
        val undoing = async { vm.undoLastActionNow() }
        delay(300)
        assertTrue("the undo does not write while the bank action runs", repo.getAllTransactionsOnce().isEmpty())
        lock.unlock()
        undoing.await()
        assertEquals(1, repo.getAllTransactionsOnce().size)
    }

    @Test
    fun `restoring a backup waits for a running bank action`() = withVm { vm, repo ->
        val giro = repo.upsertAccount(AccountEntity(name = "Giro"))
        repo.upsertTransaction(expense(1_000, "2026-11", 10, giro))
        val backup = vm.buildFullJsonBackupString()
        repo.upsertTransaction(expense(2_000, "2026-11", 11, giro))
        val lock = actionLockOf(vm)

        lock.lock()
        val restoring = async { vm.restoreFromJsonBackupNow(backup) }
        delay(300)
        assertEquals("nothing is replaced while the bank action runs", 2, repo.getAllTransactionsOnce().size)
        lock.unlock()
        restoring.await()
        assertEquals(1, repo.getAllTransactionsOnce().size)
    }

    // --- 4: the planner lets go of scenarios that a reset or restore replaced ---------------------------------

    @Test
    fun `planner forgets the compared and active scenario when a reset removes them`() = withVm { vm, repo ->
        val items = listOf(PlannerItem(id = "inc_1", title = "Gehalt", amountCents = 250_000, isIncome = true))
        val id = repo.upsertPlannerScenario(
            PlannerScenarioEntity(name = "Umzug", itemsJson = PlannerCalculations.itemsToJson(items), horizonMonths = 12)
        )
        waitUntil("scenario listed") { vm.plannerScenarios.value.any { it.id == id } }
        vm.loadPlannerScenario(id)
        vm.setPlannerCompareScenario(id)
        assertEquals(id, vm.plannerActiveScenarioId.value)
        assertNotNull(vm.plannerCompareScenario.value)

        vm.deleteEverythingAndResetNow()
        waitUntil("compare scenario dropped") { vm.plannerCompareScenario.value == null }
        assertNull(vm.plannerActiveScenarioId.value)
        assertFalse(vm.plannerProjection.value.hasBaselineDifference)
    }

    @Test
    fun `planner compares with the stored version of a scenario that was replaced`() = withVm { vm, repo ->
        val items = listOf(PlannerItem(id = "inc_1", title = "Gehalt", amountCents = 250_000, isIncome = true))
        val scenario = PlannerScenarioEntity(name = "Umzug", itemsJson = PlannerCalculations.itemsToJson(items), horizonMonths = 12)
        val id = repo.upsertPlannerScenario(scenario)
        waitUntil("scenario listed") { vm.plannerScenarios.value.any { it.id == id } }
        vm.setPlannerCompareScenario(id)

        // As a backup restore would: same id, other content
        val replaced = scenario.copy(id = id, name = "Umzug (Backup)", itemsJson = PlannerCalculations.itemsToJson(emptyList()))
        repo.upsertPlannerScenario(replaced)
        waitUntil("compare scenario replaced") { vm.plannerCompareScenario.value?.name == "Umzug (Backup)" }
        assertEquals(replaced.itemsJson, vm.plannerCompareScenario.value?.itemsJson)
    }

    // --- 5: small planner amounts stay as entered --------------------------------------------------------------

    @Test
    fun `planner keeps an amount below one euro`() = withVm { vm, _ ->
        vm.addPlannerItem("Kaffee-Abo", 50L, 1, isIncome = false, isBudget = false)
        assertEquals(50L, vm.plannerItems.value.single { it.title == "Kaffee-Abo" }.amountCents)
    }
}
