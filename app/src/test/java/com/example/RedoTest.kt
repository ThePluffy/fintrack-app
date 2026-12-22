package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.IouShareEntity
import com.example.data.model.MonthSettingEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.DataChangedMeanwhileException
import com.example.data.repository.DatabaseChangeRecorder
import com.example.data.repository.FinanceRepository
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.SnackbarEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "Wiederholen" brings back exactly what the last "Rückgängig" took away – all tables and the settings stored outside
 * the database – and never overwrites or orphans something newer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RedoTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private class Env(
        val vm: FinanzKompassViewModel,
        val repo: FinanceRepository,
        val events: MutableList<SnackbarEvent>
    )

    private fun withVm(block: suspend Env.() -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            vm.preferences.clearAll()
            val events = java.util.Collections.synchronizedList(mutableListOf<SnackbarEvent>())
            val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                vm.snackbarEvents.collect { events += it }
            }
            try {
                Env(vm, FinanceRepository(db.dao(), db), events).block()
            } finally {
                collector.cancel()
                vm.preferences.clearAll()
            }
        } finally {
            db.close()
        }
    }

    /** All tables and the settings that undo steps touch. */
    private suspend fun Env.dump(): String = buildString {
        repo.getAccountsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getCategoriesOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getBudgetsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getBudgetAllocationsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getFixedItemsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getAllTransactionsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getIouSharesOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getMerchantRulesOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getMonthlySavingsOnce().sortedBy { it.yearMonth }.forEach { appendLine(it) }
        repo.getMonthSettingsOnce().sortedBy { it.yearMonth }.forEach { appendLine(it) }
        repo.getPlannerScenariosOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getSavingsGoalsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getInsuranceChecksOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getAllTariffAlertsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        appendLine(repo.getLifeProfileOnce())
        val settings = vm.preferences.getSettingsOnce()
        appendLine("TR=${settings.tradeRepublicAccountId} ref=${settings.tradeRepublicReferenceAccountId}")
        appendLine("live=${settings.liveCaptureBankAccounts} kept=${settings.keptDuplicatePairs}")
        appendLine("budgetKeys=${vm.preferences.getNotifiedBudgetKeys().sorted()} paypal=${vm.preferences.getPayPalNotifications()}")
    }

    /** Runs an action that reports its undo step in a snackbar and waits for it. */
    private suspend fun Env.act(action: suspend () -> Unit) {
        val count = events.size
        action()
        withTimeout(10_000) { while (events.size <= count) delay(10) }
        assertTrue(events.last().message, events.last().canUndo)
    }

    /** [action], undo, redo, undo, redo: each time exactly the state before or after the action. */
    private suspend fun Env.assertRedoable(action: suspend () -> Unit) {
        val before = dump()
        act(action)
        val label = events.last().message
        val after = dump()
        assertNotEquals(before, after)
        repeat(2) {
            vm.undoLastActionNow()
            assertEquals(SnackbarEvent("Rückgängig gemacht: $label", canRedo = true), events.last())
            assertEquals(before, dump())
            vm.redoLastActionNow()
            assertEquals(SnackbarEvent("Wiederholt: $label", canUndo = true), events.last())
            assertEquals(after, dump())
        }
    }

    private fun booking(accountId: Long, cents: Long = 100, merchant: String = "X", categoryId: Long? = null) = TransactionEntity(
        merchantName = merchant, amountCents = cents, type = TransactionType.EXPENSE, yearMonth = "2026-11", dayOfMonth = 3,
        dateKey = 20261103, accountId = accountId, categoryId = categoryId, createdAt = 1L
    )

    /** Two accounts and at least one row in the tables the big deletes and the restore replace. */
    private suspend fun Env.seed() {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro", initialBalanceCents = 1_000))
        repo.upsertAccount(AccountEntity(id = 2, name = "TR"))
        repo.upsertCategory(CategoryEntity(id = 1, name = "Essen"))
        repo.upsertCategory(CategoryEntity(id = 2, name = "Freizeit"))
        repo.upsertBudget(BudgetEntity(id = 1, name = "Essen", categoryId = 1, limitCents = 10_000))
        repo.upsertFixedItem(FixedItemEntity(id = 1, title = "Miete", amountCents = 50_000, accountId = 2))
        val expense = repo.upsertTransaction(booking(1, 300, "Markt", categoryId = 1))
        repo.upsertTransaction(booking(2, 200, "Kino", categoryId = 1))
        repo.upsertIouShare(IouShareEntity(expenseTransactionId = expense, personName = "A", amountCents = 100, createdAt = 1L))
        repo.upsertMonthSetting(MonthSettingEntity("2026-11", carryDeficit = false))
        // Restoring all data fills an empty list with the default insurances
        repo.upsertInsuranceCheck(InsuranceCheckEntity(id = 1, insuranceType = "Haftpflicht", description = "D"))
        repo.upsertSavingsGoal(SavingsGoalEntity(id = 1, name = "Urlaub", targetCents = 100_000))
        vm.preferences.setTradeRepublicAccountId(2)
        vm.preferences.setLiveCaptureBankAccounts(mapOf("dkb" to 1L, "ing" to 2L))
        vm.preferences.setPayPalNotifications("n")
        vm.preferences.claimBudgetKey("k1")
    }

    @Test
    fun `deleting a booking with its shares can be redone`() = withVm {
        seed()
        assertRedoable { vm.deleteTransactionNow(repo.getAllTransactionsOnce().first { it.merchantName == "Markt" }) }
    }

    @Test
    fun `deleting a category with its budget and bookings can be redone`() = withVm {
        seed()
        assertRedoable { vm.deleteCategoryAndReassign(repo.getCategoriesOnce().first { it.id == 1L }, 2) }
    }

    @Test
    fun `deleting an account can be redone together with the live capture settings`() = withVm {
        seed()
        assertRedoable { vm.deleteAccount(repo.getAccountsOnce().first { it.id == 2L }, 1) }
        assertEquals(1L, vm.preferences.getSettingsOnce().tradeRepublicAccountId)
    }

    @Test
    fun `deleting all bookings can be redone`() = withVm {
        seed()
        assertRedoable { vm.deleteAllTransactionsOnlyNow() }
        assertTrue(repo.getAllTransactionsOnce().isEmpty())
    }

    @Test
    fun `deleting all data can be redone`() = withVm {
        seed()
        assertRedoable { vm.deleteEverythingAndResetNow() }
        assertTrue(repo.getAllTransactionsOnce().isEmpty())
        assertNull(vm.preferences.getSettingsOnce().tradeRepublicAccountId)
    }

    @Test
    fun `several steps are redone in the order they were made`() = withVm {
        seed()
        val states = mutableListOf(dump())
        listOf("A", "B", "C").forEach { name ->
            act { vm.saveSavingsGoal(null, name, 5_000, 0, "savings", "#000000") }
            states += dump()
        }
        (2 downTo 0).forEach { step ->
            vm.undoLastActionNow()
            assertEquals(states[step], dump())
        }
        (1..3).forEach { step ->
            vm.redoLastActionNow()
            assertEquals(states[step], dump())
        }
        // Nothing left: no message, no change
        val count = events.size
        vm.redoLastActionNow()
        assertEquals(count, events.size)
        assertEquals(states[3], dump())
    }

    @Test
    fun `the button shows only while something can be redone and a new action ends it`() = withVm {
        seed()
        suspend fun awaitButtons(undo: Boolean, redo: Boolean) =
            withTimeout(10_000) { vm.uiState.first { it.canUndo == undo && it.canRedo == redo } }
        awaitButtons(undo = false, redo = false)
        act { vm.saveSavingsGoal(null, "A", 5_000, 0, "savings", "#000000") }
        awaitButtons(undo = true, redo = false)
        vm.undoLastActionNow()
        awaitButtons(undo = false, redo = true)
        vm.redoLastActionNow()
        awaitButtons(undo = true, redo = false)
        vm.undoLastActionNow()
        act { vm.saveSavingsGoal(null, "B", 5_000, 0, "savings", "#000000") }
        awaitButtons(undo = true, redo = false)
        val state = dump()
        vm.redoLastActionNow()
        assertEquals(state, dump())
    }

    @Test
    fun `a row changed since the undo is not overwritten`() = withVm {
        seed()
        val markt = repo.getAllTransactionsOnce().first { it.merchantName == "Markt" }
        act { vm.saveSavingsGoal(null, "A", 5_000, 0, "savings", "#000000") }
        act { vm.deleteTransactionNow(markt) }
        vm.undoLastActionNow()
        repo.upsertTransaction(markt.copy(amountCents = 999))
        val state = dump()
        vm.redoLastActionNow()
        assertEquals(state, dump())
        assertFalse(events.last().canUndo || events.last().canRedo)
        assertTrue(events.last().message.startsWith("Wiederholen nicht möglich"))
        // The refused step is gone, the older one can still be undone
        vm.undoLastActionNow()
        assertEquals("Rückgängig gemacht: Sparziel „A“ angelegt", events.last().message)
    }

    @Test
    fun `a booking that arrived since the undo keeps its account`() = withVm {
        seed()
        act { vm.deleteAccount(repo.getAccountsOnce().first { it.id == 2L }, 1) }
        vm.undoLastActionNow()
        repo.upsertTransaction(booking(2, 777, "Live"))
        val state = dump()
        vm.redoLastActionNow()
        assertEquals(state, dump())
        assertTrue(events.last().message.startsWith("Wiederholen nicht möglich"))
    }

    @Test
    fun `resetting the app forgets the redo steps`() = withVm {
        seed()
        act { vm.saveSavingsGoal(null, "A", 5_000, 0, "savings", "#000000") }
        vm.undoLastActionNow()
        vm.resetAppCompletelyNow()
        val state = dump()
        vm.redoLastActionNow()
        assertEquals(state, dump())
    }

    @Test
    fun `sets of settings keep entries added since the undo`() = withVm {
        val prefs = vm.preferences
        prefs.claimBudgetKey("a")
        val before = prefs.snapshot()
        prefs.clearNotifiedBudgetKeys()
        prefs.claimBudgetKey("b")
        val after = prefs.snapshot()
        prefs.claimBudgetKey("c")
        prefs.revertChange(before, after)
        assertEquals(setOf("a", "c"), prefs.getNotifiedBudgetKeys())
    }

    @Test
    fun `the recorder covers added, changed and removed rows and reverts all or nothing`() = withVm {
        seed()
        val recorder = DatabaseChangeRecorder(repo)
        val before = dump()
        val change = recorder.record {
            repo.upsertInsuranceCheck(InsuranceCheckEntity(id = 9, insuranceType = "Hausrat", description = "D"))
            repo.upsertTariffAlert(TariffAlertEntity(id = 9, title = "T", summary = "S"))
            repo.upsertMonthSetting(MonthSettingEntity("2026-12"))
            repo.upsertAccount(repo.getAccountsOnce().first { it.id == 1L }.copy(name = "Neu"))
            repo.deleteIouShare(repo.getIouSharesOnce().single())
            repo.upsertLifeProfile(repo.getLifeProfileOnce().copy(housingType = "WG"))
        }
        val goal = repo.upsertSavingsGoal(SavingsGoalEntity(name = "Später", targetCents = 1_000))
        recorder.revert(change)
        // Rows nobody recorded stay
        repo.deleteSavingsGoal(repo.getSavingsGoalsOnce().single { it.id == goal })
        assertEquals(before, dump())

        val state = dump()
        try {
            recorder.revert(change)
            fail("The rows are no longer as recorded")
        } catch (_: DataChangedMeanwhileException) {
            assertEquals(state, dump())
        }
    }
}
