package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.ai.FinanceAiService
import com.example.bank.BankNotificationParser
import com.example.bank.BankNotificationParser.EventKind
import com.example.bank.LiveCaptureBanks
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
import com.example.domain.AccountBalanceCalculations
import com.example.domain.CsvBankImporter
import com.example.domain.CsvLiveCaptureMatching
import com.example.domain.DateUtils
import com.example.domain.MonthlyTotalCalculations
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
class BankNotificationTest {

    private fun epochMillisFor(year: Int, month: Int, day: Int, hour: Int = 12): Long {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        cal.set(year, month - 1, day, hour, 15, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    @Test
    fun `parser extracts german and english payments refunds transfers interest and dividends`() {
        val ts = epochMillisFor(2026, 11, 20)

        assertEquals(LiveCaptureBanks.TRADE_REPUBLIC, LiveCaptureBanks.forPackage("de.traderepublic.app"))
        assertNull(LiveCaptureBanks.forPackage("com.whatsapp"))

        val cardDe = BankNotificationParser.parse(
            title = "REWE SAGT DANKE",
            text = "Du hast 14,50 € bezahlt",
            postTimeMillis = ts
        )
        assertNotNull(cardDe)
        assertEquals(1_450L, cardDe!!.amountCents)
        assertTrue(cardDe.signedCents < 0L)
        assertEquals(EventKind.CARD_EXPENSE, cardDe.kind)

        val cardEn = BankNotificationParser.parse(
            title = "Card payment",
            text = "You paid €24.99 at Netflix",
            postTimeMillis = ts
        )
        assertNotNull(cardEn)
        assertEquals(2_499L, cardEn!!.amountCents)
        assertTrue(cardEn.signedCents < 0L)
        assertTrue(cardEn.merchantName.contains("Netflix", ignoreCase = true))

        val refund = BankNotificationParser.parse(
            title = "Rückerstattung",
            text = "Rückerstattung von 19,90 € von Amazon erhalten",
            postTimeMillis = ts
        )
        assertNotNull(refund)
        assertEquals(1_990L, refund!!.amountCents)
        assertEquals(EventKind.REFUND, refund.kind)

        val interest = BankNotificationParser.parse(
            title = "Zinsen erhalten",
            text = "Du hast 12,34 € Zinsen erhalten",
            postTimeMillis = ts
        )
        assertNotNull(interest)
        assertEquals(1_234L, interest!!.amountCents)
        assertEquals(EventKind.INTEREST, interest.kind)

        val dividend = BankNotificationParser.parse(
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
            val parsed = BankNotificationParser.parse(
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
            preferences.setLiveCaptureEnabled(true)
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
            val balancesAfterLive = AccountBalanceCalculations.computeAccountBalances(
                accounts = accounts,
                transactions = afterLiveTxs,
                todayKey = 20261125
            ).associate { it.account.id to it.balanceCents }

            // Commerzbank dropped by 500 €, Trade Republic rose by 500 €, and monthly income stayed 0 €!
            assertEquals(50_000L, balancesAfterLive[cobaId])
            assertEquals(70_000L, balancesAfterLive[trId])
            assertEquals(0L, MonthlyTotalCalculations.computeMonthlyIncomeCents("2026-11", emptyList(), afterLiveTxs))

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
            val balancesAfterReconcile = AccountBalanceCalculations.computeAccountBalances(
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

    @Test
    fun `bank apps are routed by package and tan apps are never read`() {
        assertEquals("n26", LiveCaptureBanks.forPackage("de.number26.android")?.id)
        assertEquals("sparkasse", LiveCaptureBanks.forPackage("com.starfinanz.smob.android.sfinanzstatus")?.id)
        assertEquals("vr", LiveCaptureBanks.forPackage("de.fiduciagad.banking.vr")?.id)
        // pushTAN / SecureGo only post approval requests
        assertNull(LiveCaptureBanks.forPackage("com.starfinanz.mobile.android.pushtan"))
        assertNull(LiveCaptureBanks.forPackage("de.fiduciagad.securego.vr"))
        assertEquals(LiveCaptureBanks.ALL.size, LiveCaptureBanks.ALL.map { it.id }.toSet().size)
        assertEquals(
            LiveCaptureBanks.ALL.sumOf { it.packageNames.size },
            LiveCaptureBanks.ALL.flatMap { it.packageNames }.toSet().size
        )
    }

    @Test
    fun `parser reads typical wording of other banks`() {
        val ts = epochMillisFor(2026, 11, 20)
        fun parse(title: String, text: String, bank: String) = BankNotificationParser.parse(
            title = title, text = text, postTimeMillis = ts, bankName = bank, detectOwnTransfers = false
        )

        val sparkasse = parse("Sparkasse", "Umsatz auf Girokonto: -24,95 EUR REWE Markt", "Sparkasse")
        assertNotNull(sparkasse)
        assertEquals(-2_495L, sparkasse!!.signedCents)
        assertTrue(sparkasse.merchantName, sparkasse.merchantName.contains("REWE", ignoreCase = true))

        // Typographic minus and a balance in the same notification: the booking is the first amount, not the balance
        val withBalance = parse("Neuer Umsatz", "Neuer Umsatz −12,50 € bei Edeka · Kontostand 987,65 €", "DKB")
        assertNotNull(withBalance)
        assertEquals(-1_250L, withBalance!!.signedCents)
        assertTrue(withBalance.merchantName, withBalance.merchantName.contains("Edeka", ignoreCase = true))

        val currencyFirst = parse("Kartenzahlung", "Kartenzahlung EUR -8,40 Lidl", "ING")
        assertNotNull(currencyFirst)
        assertEquals(-840L, currencyFirst!!.signedCents)

        val salary = parse("N26", "Du hast 2.500,00 € von Arbeitgeber GmbH erhalten", "N26")
        assertNotNull(salary)
        assertEquals(250_000L, salary!!.signedCents)
        assertEquals(EventKind.INCOMING_TRANSFER, salary.kind)

        // At a normal bank "auf dein Konto" is not an own top-up from a reference account
        val incoming = parse("Geldeingang", "+500,00 € sind auf deinem Konto eingegangen", "N26")
        assertNotNull(incoming)
        assertEquals(50_000L, incoming!!.signedCents)
        assertTrue(incoming.kind != EventKind.OWN_TOPUP_TRANSFER)
        assertEquals("Geldeingang (N26)", incoming.merchantName)

        val revolut = parse("Lidl", "Paid €12.30 at Lidl", "Revolut")
        assertEquals(-1_230L, revolut?.signedCents)
    }

    @Test
    fun `balance alerts and tan approvals of other banks are ignored`() {
        val ts = epochMillisFor(2026, 11, 20)
        val ignored = listOf(
            "Kontostand" to "Dein Kontostand beträgt 1.234,56 €",
            "Kontowecker" to "Ihr Saldo: +2.034,10 EUR",
            "Auftrag freigeben" to "Bitte gib die Überweisung über 50,00 € an Max Muster frei",
            "Neues Gerät" to "Anmeldung auf neuem Gerät – Limit 1.000,00 €",
            "Zahlung abgelehnt" to "Kartenzahlung über 30,00 € bei Shell wurde abgelehnt"
        )
        for ((title, body) in ignored) {
            val parsed = BankNotificationParser.parse(
                title = title, text = body, postTimeMillis = ts, bankName = "Sparkasse", detectOwnTransfers = false
            )
            assertNull("Should ignore '$title - $body'", parsed)
        }
    }

    @Test
    fun `other banks book only onto the account chosen for them`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val preferences = UserPreferencesRepository(context)
        try {
            val repo = FinanceRepository(db.dao())
            val giroId = repo.upsertAccount(AccountEntity(name = "Girokonto", accountType = AccountType.CHECKING))
            val n26Id = repo.upsertAccount(AccountEntity(name = "N26", accountType = AccountType.CHECKING))
            preferences.setLiveCaptureEnabled(true)
            preferences.setLiveCaptureBankAccounts(emptyMap())
            val n26 = LiveCaptureBanks.byId("n26")!!
            val ts = epochMillisFor(2026, 11, 21)

            suspend fun post(text: String, minuteOffset: Int) = TradeRepublicNotificationService.processIncomingNotification(
                context = context,
                repository = repo,
                preferences = preferences,
                aiService = FinanceAiService { "" },
                bank = n26,
                title = "N26",
                text = text,
                postTimeMillis = ts + minuteOffset * 600_000L
            )

            // Not set up yet: nothing is booked, even though an account is called "N26"
            assertEquals(0, post("Du hast 9,90 € bei Netflix bezahlt", 0))
            assertTrue(repo.getAllTransactionsOnce().isEmpty())

            preferences.setLiveCaptureBankAccount("n26", n26Id)
            assertEquals(1, post("Du hast 9,90 € bei Netflix bezahlt", 1))
            val booked = repo.getAllTransactionsOnce().single()
            assertEquals(n26Id, booked.accountId)
            assertEquals(990L, booked.amountCents)
            assertEquals(TransactionType.EXPENSE, booked.type)
            assertTrue(booked.externalHash!!.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX))

            // The same notification re-posted by Android is not booked twice
            assertEquals(0, post("Du hast 9,90 € bei Netflix bezahlt", 1))

            // Switched off again: nothing more is booked
            preferences.setLiveCaptureBankAccount("n26", null)
            assertEquals(0, post("Du hast 4,50 € bei Bäckerei Schmidt bezahlt", 3))
            assertEquals(1, repo.getAllTransactionsOnce().size)
            assertEquals(0, repo.getAllTransactionsOnce().count { it.accountId == giroId })
        } finally {
            preferences.setLiveCaptureBankAccounts(emptyMap())
            db.close()
        }
    }

    @Test
    fun `bank account map survives encoding`() {
        val map = mapOf("n26" to 5L, "sparkasse" to 12L)
        assertEquals(map, UserPreferencesRepository.decodeBankAccounts(UserPreferencesRepository.encodeBankAccounts(map)))
        assertEquals(emptyMap<String, Long>(), UserPreferencesRepository.decodeBankAccounts("kaputt;=3;x=abc;y=-1"))
    }
}
