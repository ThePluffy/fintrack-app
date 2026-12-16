package com.example

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.bank.BankNotificationParser
import com.example.bank.LiveCaptureBanks
import com.example.bank.PayPalNotification
import com.example.bank.PayPalNotificationParser
import com.example.bank.PayPalNotificationPurposes
import com.example.bank.TradeRepublicNotificationService
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

/** PayPal's push notifications add the purpose to PayPal bookings and never create a booking. All names are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PayPalNotificationPurposesTest {

    private fun millis(day: Int, hour: Int = 12, minute: Int = 0): Long =
        Calendar.getInstance(TimeZone.getTimeZone("Europe/Berlin")).apply {
            clear()
            set(2026, Calendar.DECEMBER, day, hour, minute, 0)
        }.timeInMillis

    private fun push(title: String, text: String, day: Int = 10, hour: Int = 12) =
        PayPalNotification("$title|$text|$day|$hour", title, text, "", millis(day, hour))

    private fun booking(
        name: String,
        cents: Long,
        type: String = TransactionType.INCOME,
        day: Int = 10,
        accountId: Long = 3L,
        id: Long = 0L,
        importedAt: Long = millis(20)
    ) = TransactionEntity(
        id = id, merchantName = name, rawPurpose = name, amountCents = cents, type = type, yearMonth = "2026-12",
        dayOfMonth = day, dateKey = 20261200 + day, accountId = accountId, externalHash = "hash-$name-$cents-$day-$id", createdAt = importedAt
    )

    @Test
    fun `note is found in the usual places`() {
        fun purpose(title: String, text: String) = PayPalNotificationParser.parse(push(title, text))?.purpose

        assertEquals("Pizza", purpose("Geld erhalten", "Max Muster hat dir 10,00 € EUR gesendet: „Pizza“"))
        assertEquals("Pizza & Bier", purpose("Max Muster hat dir 10,00 € gesendet", "\"Pizza & Bier\""))
        assertEquals("Kino am Freitag", purpose("PayPal", "Max Muster hat Ihnen 10,00 € EUR gesendet.\nMitteilung: Kino am Freitag"))
        assertEquals("Konzertkarten", purpose("PayPal", "Du hast 45,00 € an Max Muster für Konzertkarten gesendet."))
        assertEquals("Danke dir!", purpose("Max Muster hat dir 10,00 € gesendet", "Danke dir!"))
        assertEquals("🍕", purpose("PayPal", "Max Muster hat dir 10,00 € gesendet\n🍕"))
        assertEquals("Lunch", purpose("You've got money", "Max Muster sent you €10.00 EUR. Note: Lunch"))
        assertEquals("Rest von 20 €", purpose("PayPal", "Max Muster hat dir 10,00 € gesendet: „Rest von 20 €“"))
    }

    @Test
    fun `paypal phrases are no note`() {
        fun purpose(title: String, text: String) = PayPalNotificationParser.parse(push(title, text))?.purpose

        assertEquals("", purpose("Geld erhalten", "Max Muster hat dir 10,00 € gesendet. Tippe hier, um die Details anzusehen."))
        assertEquals("", purpose("PayPal", "Du hast 22,08 € EUR an Musterladen GmbH gezahlt."))
        assertEquals("", purpose("PayPal", "Du hast 22,08 € an Musterladen für deinen Einkauf gezahlt."))
        assertEquals("", purpose("PayPal", "Max Muster hat dir 10,00 € gesendet. Das Geld ist jetzt in deinem PayPal-Guthaben."))
    }

    @Test
    fun `direction amount and things that are no payment`() {
        val incoming = PayPalNotificationParser.parse(push("PayPal", "Max Muster hat dir 1.234,56 € gesendet"))!!
        assertEquals(123_456L, incoming.amountCents)
        assertEquals(true, incoming.isIncoming)
        assertEquals(20261210, incoming.dateKey)
        assertEquals(false, PayPalNotificationParser.parse(push("PayPal", "Du hast 5,00 € an Max Muster gesendet"))!!.isIncoming)
        assertEquals(false, PayPalNotificationParser.parse(push("PayPal", "Max Muster hat deine 5,00 € erhalten"))!!.isIncoming)

        assertNull(PayPalNotificationParser.parse(push("PayPal", "Max Muster fordert 5,00 € von dir an: „Pizza“")))
        assertNull(PayPalNotificationParser.parse(push("PayPal", "Deine Zahlung über 5,00 € wurde abgelehnt")))
        assertNull(PayPalNotificationParser.parse(push("PayPal", "123456 ist dein Sicherheitscode")))
        assertNull(PayPalNotificationParser.parse(push("PayPal", "Neu: Jetzt in deiner App bezahlen")))
        // The words of the note itself don't decide
        assertEquals("Anmeldung Sportkurs", PayPalNotificationParser.parse(push("PayPal", "Max Muster hat dir 5,00 € gesendet: „Anmeldung Sportkurs“"))!!.purpose)
    }

    @Test
    fun `a booking needs the same amount direction name and time`() {
        val note = push("PayPal", "Max Muster hat dir 10,00 € gesendet: „Pizza“")
        fun matches(tx: TransactionEntity) = PayPalNotificationPurposes.match(listOf(note), listOf(tx)).single().transactionId == 7L

        assertTrue(matches(booking("Max Muster", 1_000, id = 7)))
        assertTrue("booked the day after", matches(booking("Max Muster", 1_000, id = 7, day = 11)))
        assertFalse("other person", matches(booking("Erika Beispiel", 1_000, id = 7)))
        assertFalse("other amount", matches(booking("Max Muster", 1_001, id = 7)))
        assertFalse("other direction", matches(booking("Max Muster", 1_000, TransactionType.EXPENSE, id = 7)))
        assertFalse("too late", matches(booking("Max Muster", 1_000, id = 7, day = 15)))
        assertFalse("known before the payment", matches(booking("Max Muster", 1_000, id = 7, importedAt = millis(10, hour = 9))))
    }

    @Test
    fun `equal payments of one person get their own notes`() {
        val notes = listOf(
            push("PayPal", "Max Muster hat dir 3,00 € gesendet", day = 10, hour = 9),
            push("PayPal", "Max Muster hat dir 3,00 € gesendet: „Kaffee“", day = 10, hour = 15),
            push("PayPal", "Max Muster hat dir 3,00 € gesendet: „Kuchen“", day = 11)
        )
        val bookings = listOf(
            booking("Max Muster", 300, id = 1, day = 10),
            booking("Max Muster", 300, id = 2, day = 10),
            booking("Max Muster", 300, id = 3, day = 11)
        )
        assertEquals(listOf(1L, 2L, 3L), PayPalNotificationPurposes.match(notes, bookings).map { it.transactionId })
    }

    @Test
    fun `stored notifications survive encoding and broken data`() {
        val list = listOf(push("Titel", "Zeile 1\n„Zitat“ 🍕").copy(transactionId = 5L, isPurposeWritten = true), push("a", "b"))
        assertEquals(list, PayPalNotificationPurposes.decode(PayPalNotificationPurposes.encode(list)))
        assertEquals(emptyList<PayPalNotification>(), PayPalNotificationPurposes.decode("{kaputt"))
        assertEquals(emptyList<PayPalNotification>(), PayPalNotificationPurposes.decode(""))
    }

    @Test
    fun `paypal is listed but stays a merchant name for the other banks`() {
        val paypal = LiveCaptureBanks.forPackage("com.paypal.android.p2pmobile")
        assertEquals(LiveCaptureBanks.PAYPAL_ID, paypal?.id)
        assertTrue(paypal!!.purposeOnly)
        val card = BankNotificationParser.parse(title = "PayPal", text = "Du hast 14,50 € bezahlt", bankName = "N26", detectOwnTransfers = false)
        assertEquals("PayPal", card?.merchantName)
    }

    @Test
    fun `push books nothing and completes the booking in either order`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        val preferences = UserPreferencesRepository(context)
        try {
            val repo = FinanceRepository(db.dao(), db)
            val purposes = PayPalNotificationPurposes(repo, preferences)
            val account = repo.upsertAccount(AccountEntity(name = "PayPal"))
            suspend fun post(text: String, id: String, hour: Int = 12) = TradeRepublicNotificationService.processIncomingNotification(
                context = null,
                repository = repo,
                preferences = preferences,
                bank = LiveCaptureBanks.byId(LiveCaptureBanks.PAYPAL_ID)!!,
                title = "PayPal",
                text = text,
                postTimeMillis = millis(10, hour),
                notificationIdentity = id
            )
            suspend fun purposeOf(id: Long) = repo.getAllTransactionsOnce().first { it.id == id }.rawPurpose

            preferences.setLiveCaptureEnabled(true)
            preferences.setLiveCaptureBankAccount(LiveCaptureBanks.PAYPAL_ID, null)
            post("Max Muster hat dir 10,00 € gesendet: „Pizza“", "off")
            assertEquals("not switched on: nothing is kept", "", preferences.getPayPalNotifications())

            // Push first, the bank connection delivers the booking later
            preferences.setLiveCaptureBankAccount(LiveCaptureBanks.PAYPAL_ID, account)
            assertEquals(0, post("Max Muster hat dir 10,00 € gesendet: „Pizza“", "n1"))
            assertTrue("a push is no booking", repo.getAllTransactionsOnce().isEmpty())
            val first = repo.upsertTransaction(booking("Max Muster", 1_000, accountId = account))
            assertEquals(1, purposes.apply())
            assertEquals("Max Muster · Pizza", purposeOf(first))
            assertEquals("only once", 0, purposes.apply())

            // The same notification posted again changes nothing, and a purpose the user removed stays removed
            repo.upsertTransaction(repo.getAllTransactionsOnce().first { it.id == first }.copy(rawPurpose = "Max Muster"))
            post("Max Muster hat dir 10,00 € gesendet: „Pizza“", "n1")
            assertEquals("Max Muster", purposeOf(first))

            // Booking first, push a little later
            val second = repo.upsertTransaction(
                booking("Erika Beispiel", 500, TransactionType.EXPENSE, accountId = account, importedAt = millis(10, 15))
            )
            post("Du hast 5,00 € an Erika Beispiel gesendet: „Eis“", "n2", hour = 15)
            assertEquals("Erika Beispiel · Eis", purposeOf(second))
            assertEquals(2, repo.getAllTransactionsOnce().size)

            // An undone and repeated import gets the purpose again
            repo.deleteTransactionById(second)
            val again = repo.upsertTransaction(booking("Erika Beispiel", 500, TransactionType.EXPENSE, accountId = account))
            assertEquals(1, purposes.apply())
            assertEquals("Erika Beispiel · Eis", purposeOf(again))

            // Switching PayPal off deletes the stored texts
            preferences.setLiveCaptureBankAccount(LiveCaptureBanks.PAYPAL_ID, null)
            assertEquals("", preferences.getPayPalNotifications())
        } finally {
            db.close()
        }
    }
}
