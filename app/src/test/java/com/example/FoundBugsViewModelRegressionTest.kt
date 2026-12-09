package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.SnackbarEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ViewModel regression tests for the bugs found while simplifying the logic (December 2026).
 * Each test failed before its fix.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FoundBugsViewModelRegressionTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `saving a booking offers undo only after its database transaction is committed`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
            FinanceRepository(db.dao()).upsertAccount(AccountEntity(id = 1, name = "Giro"))
            // If the undo entry appeared inside the transaction, a later failing step would roll the booking back
            // and leave an undo entry (and a "saved" message) for a booking that does not exist
            val undoInsideTransaction = mutableListOf<Boolean>()
            val collector = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                vm.snackbarEvents.collect { if (it.canUndo) undoInsideTransaction += db.inTransaction() }
            }
            try {
                vm.saveTransactionNow(
                    existing = null, merchantInput = "Lohn", rawPurpose = "", amountCents = 200_000,
                    type = TransactionType.INCOME, yearMonth = "2026-11", dayOfMonth = 1, accountId = 1,
                    categoryId = null, allocationMode = ExpenseAllocationMode.SINGLE_MONTH, spreadMonthsCount = 1,
                    incomeAllocationScope = IncomeAllocationScope.MONTHLY, fixedItemId = null, rememberMerchantRule = false
                )
            } finally {
                collector.cancel()
            }
            assertEquals(listOf(false), undoInsideTransaction)
        } finally {
            db.close()
        }
    }

    private class Env(val vm: FinanzKompassViewModel, val db: AppDatabase, val repo: FinanceRepository, val events: MutableList<SnackbarEvent>)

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
                Env(vm, db, FinanceRepository(db.dao()), events).block()
            } finally {
                collector.cancel()
                vm.preferences.clearAll()
            }
        } finally {
            db.close()
        }
    }

    private suspend fun Env.deleteAccount(account: AccountEntity, moveTo: Long?): SnackbarEvent {
        val count = events.size
        vm.deleteAccount(account, moveTo)
        repeat(200) {
            if (events.size > count) return events[count]
            delay(25)
        }
        throw AssertionError("No snackbar event")
    }

    private suspend fun Env.seedTwoAccountsWithBooking() {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        repo.upsertAccount(AccountEntity(id = 2, name = "Tagesgeld"))
        repo.upsertTransaction(
            TransactionEntity(
                id = 10, merchantName = "Zinsen", amountCents = 500, type = TransactionType.INCOME, yearMonth = "2026-11",
                dayOfMonth = 3, dateKey = 20261103, accountId = 2, createdAt = 1L
            )
        )
    }

    @Test
    fun `deleting an account works with its stored state, not the one the screen passed in`() = withVm {
        seedTwoAccountsWithBooking()
        val shownOnScreen = AccountEntity(id = 2, name = "Alter Name")

        val event = deleteAccount(shownOnScreen, moveTo = 1)
        assertEquals("Konto „Tagesgeld“ gelöscht · 1 Buchungen → „Giro“", event.message)
        vm.undoLastActionNow()

        assertEquals("Tagesgeld", repo.getAccountsOnce().single { it.id == 2L }.name)
    }

    @Test
    fun `a failing account delete leaves the bookings where they were`() = withVm {
        seedTwoAccountsWithBooking()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_account_delete BEFORE DELETE ON accounts BEGIN SELECT RAISE(ABORT, 'test'); END"
        )

        val event = deleteAccount(repo.getAccountsOnce().single { it.id == 2L }, moveTo = 1)

        assertFalse(event.canUndo)
        assertEquals(2L, repo.getAllTransactionsOnce().single().accountId)
        assertEquals(2, repo.getAccountsOnce().size)
    }
}
