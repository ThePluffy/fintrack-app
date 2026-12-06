package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.FinanceAiService
import com.example.bank.TradeRepublicNotificationParser
import com.example.bank.TradeRepublicNotificationParser.EventKind
import com.example.bank.TradeRepublicNotificationService
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CategoryEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.CsvBankImporter
import com.example.domain.DateUtils
import com.example.domain.FinanceCalculator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TradeRepublicNotificationTest {

    private fun epochMillisFor(year: Int, month: Int, day: Int, hour: Int = 12): Long {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        cal.set(year, month - 1, day, hour, 15, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    @Test
    fun `parser extracts german and english payments refunds transfers interest and dividends`() {
        val ts = epochMillisFor(2026, 11, 20)

        assertTrue(TradeRepublicNotificationParser.isTradeRepublicPackage("de.traderepublic.app"))
        assertFalse(TradeRepublicNotificationParser.isTradeRepublicPackage("com.whatsapp"))

        val cardDe = TradeRepublicNotificationParser.parse(
            title = "REWE SAGT DANKE",
            text = "Du hast 14,50 € bezahlt",
            postTimeMillis = ts
        )
        assertNotNull(cardDe)
        assertEquals(1_450L, cardDe!!.amountCents)
        assertTrue(cardDe.signedCents < 0L)
        assertEquals(EventKind.CARD_EXPENSE, cardDe.kind)

        val cardEn = TradeRepublicNotificationParser.parse(
            title = "Card payment",
            text = "You paid €24.99 at Netflix",
            postTimeMillis = ts
        )
        assertNotNull(cardEn)
        assertEquals(2_499L, cardEn!!.amountCents)
        assertTrue(cardEn.signedCents < 0L)
        assertTrue(cardEn.merchantName.contains("Netflix", ignoreCase = true))

        val refund = TradeRepublicNotificationParser.parse(
            title = "Rückerstattung",
            text = "Rückerstattung von 19,90 € von Amazon erhalten",
            postTimeMillis = ts
        )
        assertNotNull(refund)
        assertEquals(1_990L, refund!!.amountCents)
        assertEquals(EventKind.REFUND, refund.kind)

        val interest = TradeRepublicNotificationParser.parse(
            title = "Zinsen erhalten",
            text = "Du hast 12,34 € Zinsen erhalten",
            postTimeMillis = ts
        )
        assertNotNull(interest)
        assertEquals(1_234L, interest!!.amountCents)
        assertEquals(EventKind.INTEREST, interest.kind)

        val dividend = TradeRepublicNotificationParser.parse(
            title = "Dividende",
            text = "Du hast eine Dividende von 8,20 € von Apple erhalten",
            postTimeMillis = ts
        )
        assertNotNull(dividend)
        assertEquals(820L, dividend!!.amountCents)
        assertEquals(EventKind.DIVIDEND, dividend.kind)
    }

    @Test
    fun `parser strictly ignores investments savings plans saveback codes and declined cards`() {
        val ts = epochMillisFor(2026, 11, 20)
        val ignoredSamples = listOf(
            "Sparplan ausgeführt" to "Dein Sparplan über 100,00 € in Core MSCI World wurde ausgeführt.",
            "Kauforder ausgeführt" to "Du hast für 250,00 € NVIDIA gekauft.",
            "Saveback" to "Du hast 15,00 € Saveback erhalten.",
            "Round up" to "0,50 € Round-up investiert.",
            "Sicherheitscode" to "Dein Bestätigungscode für 49,00 € lautet 482910.",
            "Zahlung abgelehnt" to "Deine Kartenzahlung über 19,99 € bei Rewe wurde abgelehnt.",
            "Preisalarm" to "Bitcoin hat 90.000,00 € erreicht."
        )
        for ((title, body) in ignoredSamples) {
            val parsed = TradeRepublicNotificationParser.parse(
                title = title,
                text = body,
                postTimeMillis = ts
            )
            assertNull("Should ignore '$title - $body'", parsed)
        }
    }

    @Test
    fun `own account top-up books immediately as transfer and reconciles duplicate-free with later giro import`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val preferences = UserPreferencesRepository(context)
        try {
            val repo = FinanceRepository(db.dao())
            val committer = ImportCommitter(repo)
            val cobaId = repo.upsertAccount(
                AccountEntity(name = "Commerzbank", accountType = AccountType.CHECKING, initialBalanceCents = 100_000L)
            )
            val trId = repo.upsertAccount(
                AccountEntity(name = "Trade Republic", accountType = AccountType.CHECKING, initialBalanceCents = 20_000L)
            )
            preferences.setTradeRepublicLiveSyncEnabled(true)
            preferences.setTradeRepublicAccountId(trId)
            preferences.setTradeRepublicReferenceAccountId(cobaId)

            val ts = epochMillisFor(2026, 11, 18)
            val importedCount = TradeRepublicNotificationService.processIncomingNotification(
                context = context,
                repository = repo,
                preferences = preferences,
                aiService = FinanceAiService { "" },
                title = "Einzahlung eingegangen",
                text = "Deine Einzahlung von 500,00 € ist eingegangen",
                postTimeMillis = ts
            )
            assertTrue(importedCount > 0)

            val afterLiveTxs = repo.getAllTransactionsOnce()
            val accounts = repo.getAccountsOnce()
            val balancesAfterLive = FinanceCalculator.computeAccountBalances(
                accounts = accounts,
                transactions = afterLiveTxs,
                todayKey = 20261125
            ).associate { it.account.id to it.balanceCents }

            // Commerzbank dropped by 500 €, Trade Republic rose by 500 €, and monthly income stayed 0 €!
            assertEquals(50_000L, balancesAfterLive[cobaId])
            assertEquals(70_000L, balancesAfterLive[trId])
            assertEquals(0L, FinanceCalculator.computeMonthlyIncomeCents("2026-11", emptyList(), afterLiveTxs))

            // 2 days later, Commerzbank CSV/PSD2 imports the real -500 € outgoing transfer to Trade Republic
            repo.upsertTransaction(
                TransactionEntity(
                    merchantName = "Trade Republic",
                    rawPurpose = "Überweisung an Trade Republic eigenes Konto",
                    amountCents = 50_000L,
                    type = TransactionType.EXPENSE,
                    yearMonth = "2026-11",
                    dayOfMonth = 20,
                    dateKey = 20261120,
                    accountId = cobaId,
                    externalHash = "coba_real_out_500"
                )
            )
            committer.markCertainTransfers()

            val reconciledTxs = repo.getAllTransactionsOnce().filter { !it.isHidden }
            val balancesAfterReconcile = FinanceCalculator.computeAccountBalances(
                accounts = accounts,
                transactions = reconciledTxs,
                todayKey = 20261125
            ).associate { it.account.id to it.balanceCents }

            // Balances remain exact (no double -500 € deduction!)
            assertEquals(50_000L, balancesAfterReconcile[cobaId])
            assertEquals(70_000L, balancesAfterReconcile[trId])
            assertEquals(1, reconciledTxs.count { it.type == TransactionType.TRANSFER && !it.isTransferCounterpart })
            assertEquals(1, reconciledTxs.count { it.isTransferCounterpart })
        } finally {
            db.close()
        }
    }

    @Test
    fun `later trade republic csv import recognizes live notification within 4 days settlement window as duplicate`() {
        val trAccount = AccountEntity(id = 2L, name = "Trade Republic", accountType = AccountType.CHECKING)
        val foodCat = CategoryEntity(id = 10L, name = "Lebensmittel", isIncome = false)

        // Live notification arrived Friday 20.11.2026
        val liveTx = TransactionEntity(
            id = 1L,
            merchantName = "REWE",
            rawPurpose = "REWE SAGT DANKE · Du hast 14,50 € bezahlt",
            amountCents = 1_450L,
            type = TransactionType.EXPENSE,
            yearMonth = "2026-11",
            dayOfMonth = 20,
            dateKey = DateUtils.makeDateKey("2026-11", 20),
            accountId = trAccount.id,
            categoryId = foodCat.id,
            externalHash = "tr_notif_2_20261120_EXPENSE_1450_rewe"
        )

        // Official Trade Republic CSV settles on Tuesday 24.11.2026 (+4 days later)
        val trCsv = """
            Datum;Typ;Beschreibung;Betrag
            2026-11-24;Kartenzahlung;Kartenzahlung REWE Markt GmbH;-14,50
            2026-11-24;Kartenzahlung;Kartenzahlung DM Drogerie;-8,95
        """.trimIndent()

        val parseResult = CsvBankImporter.parseCsv(
            csvContent = trCsv,
            targetAccount = trAccount,
            allAccounts = listOf(trAccount),
            categories = listOf(foodCat),
            rules = emptyList(),
            existingHashes = setOf(liveTx.externalHash!!),
            existingTransactions = listOf(liveTx)
        )

        assertEquals(2, parseResult.items.size)
        val reweItem = parseResult.items.first { it.amountCents == 1_450L }
        val dmItem = parseResult.items.first { it.amountCents == 895L }
        assertTrue("REWE settled +4 days after live notification must be flagged as duplicate", reweItem.isDuplicate)
        assertFalse("Unrelated DM booking must remain selected for import", dmItem.isDuplicate)
    }
}
