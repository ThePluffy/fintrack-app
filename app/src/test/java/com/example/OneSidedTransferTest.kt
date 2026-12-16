package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.CsvBankImporter
import com.example.domain.DateUtils
import com.example.domain.OwnTransferMatcher
import com.example.viewmodel.FinanzKompassViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Transfers between own accounts of which only one account has delivered its booking. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OneSidedTransferTest {

    private val bank = AccountEntity(id = 1, name = "Commerzbank", initialBalanceCents = 100_000)
    private val broker = AccountEntity(
        id = 2, name = "Trade Republic", accountType = AccountType.SAVINGS_DEPOT, initialBalanceCents = 500_000
    )
    private val accounts = listOf(bank, broker)

    private fun tx(
        id: Long, dateKey: Int, cents: Long, accountId: Long, type: String, name: String = "Erika Muster", purpose: String = ""
    ) = TransactionEntity(
        id = id, merchantName = name, rawPurpose = purpose, amountCents = cents, type = type,
        yearMonth = "%04d-%02d".format(dateKey / 10_000, dateKey / 100 % 100), dayOfMonth = dateKey % 100,
        dateKey = dateKey, accountId = accountId, categoryId = 1, externalHash = "h$id",
        createdAt = DateUtils.endOfDayMillis(dateKey) - 8 * 3_600_000L
    )

    /** An older transfer that shows whose name belongs to the user. */
    private val known = tx(
        1, 20261103, 60_000, 1, TransactionType.TRANSFER, purpose = "Erika Muster TRBKDEBB DE75100123450600000001 Sparbetrag"
    ).copy(transferAccountId = 2, categoryId = null)
    private val arrived = tx(10, 20261215, 30_000, 1, TransactionType.INCOME, purpose = "Erika Muster Kundenreferenz: TRBKDEBBXXX20261215abc")
    private val sent = tx(11, 20261215, 20_000, 1, TransactionType.EXPENSE, purpose = "Erika Muster TRBKDEBB DE75100123450600000001 Sparbetrag")

    private fun balances(txs: List<TransactionEntity>, accs: List<AccountEntity> = accounts) =
        AccountBalanceCalculations.computeAccountBalances(accs, txs, 20261231).associate { it.account.id to it.balanceCents }

    private fun withRepo(vararg txs: TransactionEntity, block: suspend (FinanceRepository) -> Unit) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repo = FinanceRepository(db.dao())
            accounts.forEach { repo.upsertAccount(it) }
            repo.insertTransactions(txs.toList())
            block(repo)
        } finally {
            db.close()
        }
    }

    @Test
    fun `money from the broker seen only by the bank also leaves the broker`() = withRepo(known, arrived) { repo ->
        val before = balances(listOf(known, arrived))
        val undo = ImportCommitter(repo).markCertainTransfers()
        val txs = repo.getAllTransactionsOnce()
        assertTrue(txs.single { it.id == 10L }.isTransferCounterpart)
        assertEquals(before[1L], balances(txs)[1L])
        assertEquals(before.getValue(2L) - 30_000L, balances(txs)[2L])

        assertTrue("nothing more to do", ImportCommitter(repo).markCertainTransfers().isEmpty())

        undo.single().revert()
        val reverted = repo.getAllTransactionsOnce()
        assertEquals(before, balances(reverted))
        assertEquals(2, reverted.size)
        assertEquals(arrived.copy(isTransferReviewed = true), reverted.single { it.id == 10L })
        assertTrue("the user's decision stays", ImportCommitter(repo).markCertainTransfers().isEmpty())
    }

    @Test
    fun `money sent to the broker arrives there and its statement adds no second booking`() = withRepo(known, sent) { repo ->
        ImportCommitter(repo).markCertainTransfers()
        val txs = repo.getAllTransactionsOnce()
        assertEquals(2L, txs.single { it.id == 11L }.transferAccountId)
        assertEquals(580_000L, balances(txs)[2L])

        repo.insertTransactions(
            listOf(tx(12, 20261215, 20_000, 2, TransactionType.INCOME, purpose = "Incoming transfer from Erika Muster (DE75330400010000000001)"))
        )
        ImportCommitter(repo).markCertainTransfers()
        val after = repo.getAllTransactionsOnce()
        assertTrue(after.single { it.id == 12L }.isTransferCounterpart)
        assertEquals(balances(txs), balances(after))
    }

    @Test
    fun `the broker's statement confirms the added side instead of booking it twice`() {
        for (day in listOf("2026-12-14", "2026-12-15", "2026-12-16")) withRepo(known, arrived) { repo ->
            ImportCommitter(repo).markCertainTransfers()
            val expected = balances(repo.getAllTransactionsOnce())
            val csv = "\"datetime\",\"date\",\"account_type\",\"category\",\"type\",\"asset_class\",\"name\",\"symbol\",\"shares\",\"price\",\"amount\",\"fee\",\"tax\",\"currency\",\"original_amount\",\"original_currency\",\"fx_rate\",\"description\",\"transaction_id\",\"counterparty_name\",\"counterparty_iban\",\"payment_reference\",\"mcc_code\"\n" +
                "\"${day}T09:00:00Z\",\"$day\",\"DEFAULT\",\"CASH\",\"TRANSFER_OUTBOUND\",\"\",\"\",\"\",\"\",\"\",\"-300.000000\",\"\",\"\",\"EUR\",\"\",\"\",\"\",\"Outgoing transfer for Erika Muster (DE75330400010000000001)\",\"t1\",\"Erika Muster\",\"DE75330400010000000001\",\"\",\"\"\n"
            repeat(2) {
                val preview = CsvBankImporter.parseCsv(
                    csv, broker, accounts, emptyList(), emptyList(), repo.getAllTransactionsOnce(), repo.getAllExternalHashes()
                )
                assertEquals(1, preview.items.size)
                assertEquals(30_000L, preview.items.single().amountCents)
                ImportCommitter(repo).commit(preview.items, rememberCategoriesAsRules = false)
                ImportCommitter(repo).markCertainTransfers()
                val txs = repo.getAllTransactionsOnce()
                assertEquals(day, 3, txs.size)
                assertEquals(day, expected, balances(txs))
            }
        }
    }

    @Test
    fun `a balance typed after the transfer already contains it`() {
        val added = OwnTransferMatcher.findOneSidedTransfers(accounts, listOf(known, arrived)).single()
        val txs = listOf(known, added.updated, added.addedSending!!.copy(id = 20))
        fun brokerWith(dateKey: Int, millis: Long) = balances(
            txs,
            listOf(
                bank,
                broker.copy(
                    balanceAnchorCents = 400_000, balanceAnchorDateKey = dateKey, balanceAnchorMillis = millis,
                    balanceAnchorSource = BalanceAnchorSource.MANUAL
                )
            )
        )[2L]
        assertEquals(370_000L, brokerWith(20261214, DateUtils.endOfDayMillis(20261214)))
        assertEquals(400_000L, brokerWith(20261216, DateUtils.endOfDayMillis(20261216)))

        // The bank delivered the arrival late, after the balance was typed on the following day
        val late = OwnTransferMatcher.findOneSidedTransfers(
            accounts, listOf(known, arrived.copy(createdAt = DateUtils.endOfDayMillis(20261218)))
        ).single().addedSending!!
        assertTrue(late.createdAt <= DateUtils.endOfDayMillis(20261215))
    }

    @Test
    fun `friends, hidden, decided and already matched bookings stay as they are`() {
        fun found(vararg txs: TransactionEntity) = OwnTransferMatcher.findOneSidedTransfers(accounts, txs.toList())
        assertEquals(1, found(known, arrived).size)
        assertTrue("other name", found(known, arrived.copy(merchantName = "Max Beispiel")).isEmpty())
        assertTrue("no known own name", found(arrived).isEmpty())
        assertTrue("no bank named", found(known, arrived.copy(rawPurpose = "Danke")).isEmpty())
        assertTrue(found(known, arrived.copy(isHidden = true)).isEmpty())
        assertTrue(found(known, arrived.copy(isTransferReviewed = true)).isEmpty())
        val otherSide = tx(12, 20261214, 30_000, 2, TransactionType.EXPENSE)
        assertTrue(found(known, arrived, otherSide.copy(isHidden = true, isTransferReviewed = true)).isEmpty())
        assertEquals("a purchase of the same amount is no other side", 1, found(known, arrived, otherSide.copy(merchantName = "Möbelhaus")).size)
    }

    @Test
    fun `two equal transfers within a few days both count`() = withRepo(known, arrived) { repo ->
        ImportCommitter(repo).markCertainTransfers()
        repo.insertTransactions(listOf(tx(13, 20261217, 30_000, 1, TransactionType.INCOME, purpose = arrived.rawPurpose)))
        ImportCommitter(repo).markCertainTransfers()
        assertEquals(500_000L, balances(repo.getAllTransactionsOnce())[2L])
    }

    @Test
    fun `an added side is told apart from a booking of the bank`() {
        val added = OwnTransferMatcher.findOneSidedTransfers(accounts, listOf(known, arrived)).single().addedSending!!
        assertTrue(OwnTransferMatcher.isAddedSide(added))
        assertFalse(OwnTransferMatcher.isAddedSide(added.copy(externalHash = "h")))
        assertFalse(OwnTransferMatcher.isAddedSide(known))
        assertNull(added.externalHash)
    }

    @Test
    fun `hiding or deleting the arrival takes the added side with it`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        for (hide in listOf(true, false)) {
            val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
            try {
                val repo = FinanceRepository(db.dao())
                accounts.forEach { repo.upsertAccount(it) }
                repo.insertTransactions(listOf(known, arrived))
                ImportCommitter(repo).markCertainTransfers()
                val vm = FinanzKompassViewModel(app, dbOverride = db, runStartupSync = false)
                val before = repo.getAllTransactionsOnce()
                val counterpart = before.single { it.id == 10L }
                if (hide) {
                    vm.hideTransaction(counterpart)
                    withTimeout(5_000) { while (repo.getAllTransactionsOnce().none { it.isHidden }) delay(20) }
                } else {
                    vm.deleteTransactionNow(counterpart)
                }
                val after = repo.getAllTransactionsOnce()
                assertTrue(after.none { OwnTransferMatcher.isAddedSide(it) || it.type == TransactionType.EXPENSE })
                assertEquals(560_000L, balances(after)[2L])
                if (hide) {
                    // Brought back, it is recognised again
                    val hidden = after.single { it.isHidden }
                    repo.upsertTransaction(hidden.copy(isHidden = false))
                    ImportCommitter(repo).markCertainTransfers()
                    assertEquals(530_000L, balances(repo.getAllTransactionsOnce())[2L])
                } else {
                    vm.undoLastActionNow()
                    assertEquals(before.toSet(), repo.getAllTransactionsOnce().toSet())
                }
            } finally {
                db.close()
            }
        }
    }
}
