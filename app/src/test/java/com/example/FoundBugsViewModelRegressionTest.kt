package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
}
