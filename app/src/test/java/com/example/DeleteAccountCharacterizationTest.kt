package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.FixedItemEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.domain.AccountBalanceCalculations
import com.example.domain.DateUtils
import com.example.viewmodel.FinanzKompassViewModel
import com.example.viewmodel.SnackbarEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Characterization tests of `deleteAccount`: refusals, moving bookings (collapsing transfers between the two
 * accounts), keeping the total wealth (starting balance or balance anchor), Fixposten, Trade Republic and live
 * capture settings, the undo label and a full undo.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeleteAccountCharacterizationTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    private class Env(val vm: FinanzKompassViewModel, val repo: FinanceRepository, val events: MutableList<SnackbarEvent>)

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
                Env(vm, FinanceRepository(db.dao()), events).block()
            } finally {
                collector.cancel()
                vm.preferences.clearAll()
            }
        } finally {
            db.close()
        }
    }

    private suspend fun Env.dump(): String = buildString {
        repo.getAccountsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getAllTransactionsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        repo.getFixedItemsOnce().sortedBy { it.id }.forEach { appendLine(it) }
        val settings = vm.preferences.getSettingsOnce()
        appendLine("TR=${settings.tradeRepublicAccountId} ref=${settings.tradeRepublicReferenceAccountId} live=${settings.liveCaptureBankAccounts}")
    }

    private suspend fun Env.awaitEvent(countBefore: Int): SnackbarEvent {
        repeat(200) {
            if (events.size > countBefore) return events[countBefore]
            delay(25)
        }
        throw AssertionError("No snackbar event")
    }

    private suspend fun Env.delete(account: AccountEntity, moveTo: Long?): SnackbarEvent {
        val count = events.size
        vm.deleteAccount(account, moveTo)
        return awaitEvent(count)
    }

    private suspend fun Env.deleteAndUndo(account: AccountEntity, moveTo: Long?, expectedLabel: String, afterDelete: suspend () -> Unit) {
        val before = dump()
        val event = delete(account, moveTo)
        assertTrue(event.canUndo)
        assertEquals(expectedLabel, event.message)
        afterDelete()
        vm.undoLastActionNow()
        assertEquals(before, dump())
    }

    private suspend fun Env.account(id: Long) = repo.getAccountsOnce().single { it.id == id }
    private suspend fun Env.tx(id: Long) = repo.getAllTransactionsOnce().single { it.id == id }

    private fun booking(accountId: Long, cents: Long, type: String = TransactionType.EXPENSE, transferTo: Long? = null, hash: String? = null) =
        TransactionEntity(
            merchantName = "X", amountCents = cents, type = type, yearMonth = "2026-11", dayOfMonth = 3, dateKey = 20261103,
            accountId = accountId, transferAccountId = transferTo, externalHash = hash, createdAt = 1L
        )

    @Test
    fun `the last account and an account with bookings but no target are refused`() = withVm {
        val only = AccountEntity(id = 1, name = "Giro")
        repo.upsertAccount(only)
        val before = dump()
        val refused = delete(only, null)
        assertFalse(refused.canUndo)
        assertEquals("Das letzte Konto kann nicht gelöscht werden.", refused.message)
        assertEquals(before, dump())

        val other = AccountEntity(id = 2, name = "Bar")
        repo.upsertAccount(other)
        repo.upsertTransaction(booking(1, 100))
        val one = delete(only, 1)
        assertEquals("„Giro“ hat noch 1 Buchung – bitte ein Zielkonto zum Umbuchen wählen.", one.message)
        repo.upsertTransaction(booking(2, 100, TransactionType.TRANSFER, transferTo = 1))
        val two = delete(only, 99)
        assertEquals("„Giro“ hat noch 2 Buchungen – bitte ein Zielkonto zum Umbuchen wählen.", two.message)
        assertEquals(2, repo.getAccountsOnce().size)
    }

    @Test
    fun `bookings move to the target, transfers between both collapse, the starting balance moves along`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Alt", initialBalanceCents = 1_000))
        repo.upsertAccount(AccountEntity(id = 2, name = "Neu", initialBalanceCents = 500))
        repo.upsertAccount(AccountEntity(id = 3, name = "Depot"))
        val expense = repo.upsertTransaction(booking(1, 300))
        val incoming = repo.upsertTransaction(booking(3, 200, TransactionType.TRANSFER, transferTo = 1))
        val manualTransfer = repo.upsertTransaction(booking(1, 400, TransactionType.TRANSFER, transferTo = 2))
        val importedTransfer = repo.upsertTransaction(booking(2, 50, TransactionType.TRANSFER, transferTo = 1, hash = "h"))
        val untouched = repo.upsertTransaction(booking(3, 70))
        val fixed = repo.upsertFixedItem(FixedItemEntity(title = "Miete", amountCents = 1, accountId = 1))
        val otherFixed = repo.upsertFixedItem(FixedItemEntity(title = "Strom", amountCents = 1, accountId = 3))
        val totalBefore = AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), repo.getAllTransactionsOnce(), 20261231)
            .sumOf { it.balanceCents }
        deleteAndUndo(account(1), 2, "Konto „Alt“ gelöscht · 4 Buchungen → „Neu“") {
            assertTrue(repo.getAccountsOnce().none { it.id == 1L })
            assertEquals(1_500L, account(2).initialBalanceCents)
            assertNull(account(2).balanceAnchorCents)
            assertEquals(2L, tx(expense).accountId)
            assertEquals(2L, tx(incoming).transferAccountId)
            assertTrue(repo.getAllTransactionsOnce().none { it.id == manualTransfer })
            val collapsed = tx(importedTransfer)
            assertEquals(2L, collapsed.accountId)
            assertNull(collapsed.transferAccountId)
            assertTrue(collapsed.isHidden)
            assertTrue(collapsed.isTransferReviewed)
            assertEquals(3L, tx(untouched).accountId)
            assertEquals(2L, repo.getFixedItemsOnce().single { it.id == fixed }.accountId)
            assertEquals(3L, repo.getFixedItemsOnce().single { it.id == otherFixed }.accountId)
            val totalAfter = AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), repo.getAllTransactionsOnce(), 20261231)
                .sumOf { it.balanceCents }
            assertEquals(totalBefore, totalAfter)
        }
    }

    @Test
    fun `with a real balance on one side the target's anchor becomes the sum of both balances`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Alt", initialBalanceCents = 1_000))
        repo.upsertAccount(
            AccountEntity(
                id = 2, name = "Neu", balanceAnchorCents = 5_000, balanceAnchorDateKey = 20260101,
                balanceAnchorMillis = 1L, balanceAnchorSource = BalanceAnchorSource.BANK_SYNC
            )
        )
        repo.upsertTransaction(booking(1, 300))
        val today = DateUtils.currentDateKey()
        val expected = AccountBalanceCalculations.computeAccountBalances(repo.getAccountsOnce(), repo.getAllTransactionsOnce(), today)
            .sumOf { it.balanceCents }
        deleteAndUndo(account(1), 2, "Konto „Alt“ gelöscht · 1 Buchungen → „Neu“") {
            val target = account(2)
            assertEquals(expected, target.balanceAnchorCents)
            assertEquals(today, target.balanceAnchorDateKey)
            assertEquals(BalanceAnchorSource.MANUAL, target.balanceAnchorSource)
            assertEquals(0L, target.initialBalanceCents)
        }
    }

    @Test
    fun `an account without bookings is deleted and its Fixposten fall back to the default account`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        repo.upsertAccount(AccountEntity(id = 2, name = "Leer", initialBalanceCents = 700))
        val fixed = repo.upsertFixedItem(FixedItemEntity(title = "Abo", amountCents = 1, accountId = 2))
        deleteAndUndo(account(2), null, "Konto „Leer“ gelöscht") {
            assertEquals(listOf(1L), repo.getAccountsOnce().map { it.id })
            assertNull(repo.getFixedItemsOnce().single { it.id == fixed }.accountId)
            assertEquals(0L, account(1).initialBalanceCents)
        }
        deleteAndUndo(account(2), 1, "Konto „Leer“ gelöscht") {
            assertEquals(700L, account(1).initialBalanceCents)
            assertEquals(1L, repo.getFixedItemsOnce().single { it.id == fixed }.accountId)
        }
    }

    @Test
    fun `Trade Republic and live capture settings follow the bookings to the target account`() = withVm {
        repo.upsertAccount(AccountEntity(id = 1, name = "Giro"))
        repo.upsertAccount(AccountEntity(id = 2, name = "TR"))
        repo.upsertAccount(AccountEntity(id = 3, name = "Ref"))
        val prefs = vm.preferences

        // Trade Republic account deleted: TR moves to the target; the reference would then equal it and is cleared
        prefs.setTradeRepublicAccountId(2)
        prefs.setTradeRepublicReferenceAccountId(2)
        prefs.setLiveCaptureBankAccounts(mapOf("tr" to 2L, "dkb" to 1L))
        deleteAndUndo(account(2), 1, "Konto „TR“ gelöscht") {
            val s = prefs.getSettingsOnce()
            assertEquals(1L, s.tradeRepublicAccountId)
            assertNull(s.tradeRepublicReferenceAccountId)
            assertEquals(mapOf("tr" to 1L, "dkb" to 1L), s.liveCaptureBankAccounts)
        }

        // Reference account deleted while Trade Republic is another account: the reference moves to the target
        prefs.setTradeRepublicAccountId(2)
        prefs.setTradeRepublicReferenceAccountId(3)
        deleteAndUndo(account(3), 1, "Konto „Ref“ gelöscht") {
            val s = prefs.getSettingsOnce()
            assertEquals(2L, s.tradeRepublicAccountId)
            assertEquals(1L, s.tradeRepublicReferenceAccountId)
        }

        // Reference deleted into the Trade Republic account itself: cleared
        deleteAndUndo(account(3), 2, "Konto „Ref“ gelöscht") {
            assertNull(prefs.getSettingsOnce().tradeRepublicReferenceAccountId)
        }

        // Without target: settings pointing to the account are cleared, banks booking there stop
        prefs.setLiveCaptureBankAccounts(mapOf("tr" to 2L, "dkb" to 1L))
        deleteAndUndo(account(2), null, "Konto „TR“ gelöscht") {
            val s = prefs.getSettingsOnce()
            assertNull(s.tradeRepublicAccountId)
            assertEquals(mapOf("dkb" to 1L), s.liveCaptureBankAccounts)
        }
    }
}
