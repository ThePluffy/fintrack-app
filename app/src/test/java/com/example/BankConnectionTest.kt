package com.example

import android.content.Context
import android.util.Base64
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.bank.ApiTransaction
import com.example.bank.BankConnection
import com.example.bank.BankInfo
import com.example.bank.BankState
import com.example.bank.BankStore
import com.example.bank.BankSyncManager
import com.example.bank.BankTransactionParser
import com.example.bank.EnableBankingClient
import com.example.bank.EnableBankingException
import com.example.bank.EnableBankingKey
import com.example.bank.HttpResult
import com.example.bank.LinkedAccount
import com.example.bank.PsuHeaders
import com.example.bank.SecretBox
import com.example.bank.SyncTrigger
import com.example.data.db.AppDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.CsvBankImporter
import com.example.domain.DateUtils
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BankConnectionTest {

    private class XorBox : SecretBox {
        override fun encrypt(plain: ByteArray) = plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
        override fun decrypt(encrypted: ByteArray) = encrypt(encrypted)
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String?)

    private val redirect = "https://example.web.app/bank"
    private val keys: KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val pem = "-----BEGIN PRIVATE KEY-----\n" +
        Base64.encodeToString(keys.private.encoded, Base64.DEFAULT) + "-----END PRIVATE KEY-----\n"
    private val bank = BankInfo("Commerzbank", "DE", 180L * 86400, emptyList())

    private lateinit var db: AppDatabase
    private lateinit var repository: FinanceRepository
    private lateinit var store: BankStore
    private lateinit var file: File
    private var accountId = 0L
    private var clock = System.currentTimeMillis()
    private val requests = mutableListOf<Request>()
    private var respond: (Request) -> HttpResult = { HttpResult(404, "") }
    private var psu: Map<String, String> = emptyMap()

    @Before
    fun setUp() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repository = FinanceRepository(db.dao())
        repository.initializeDefaults()
        accountId = repository.upsertAccount(AccountEntity(name = "Commerzbank Test"))
        file = File.createTempFile("bank", ".bin").also { it.delete() }
        store = BankStore(file, XorBox())
    }

    @After
    fun tearDown() {
        db.close()
        file.delete()
    }

    private fun client() = EnableBankingClient(
        applicationId = "app-id",
        privateKey = keys.private,
        transport = { method, url, headers, body ->
            val request = Request(method, url.removePrefix(EnableBankingClient.BASE_URL), headers, body)
            requests.add(request)
            respond(request)
        },
        now = { clock }
    )

    private fun manager() = BankSyncManager(
        repository, ImportCommitter(repository), store, clientFactory = { client() }, psuHeaders = { psu }, now = { clock }
    )

    private fun today(minus: Int = 0): String =
        BankSyncManager.minusDays(DateUtils.currentDateKey(), minus).toString().let { "${it.take(4)}-${it.substring(4, 6)}-${it.drop(6)}" }

    private fun tx(
        ref: String?,
        amount: String,
        date: String = today(),
        party: String = "REWE Markt GmbH",
        text: String = "Einkauf",
        status: String = "BOOK",
        indicator: String = "DBIT",
        currency: String = "EUR"
    ) = JSONObject()
        .put("entry_reference", ref ?: JSONObject.NULL)
        .put("transaction_amount", JSONObject().put("currency", currency).put("amount", amount))
        .put(if (indicator == "DBIT") "creditor" else "debtor", JSONObject().put("name", party))
        .put("credit_debit_indicator", indicator)
        .put("status", status)
        .put("booking_date", date)
        .put("remittance_information", JSONArray(listOf(text)))

    private fun page(vararg txs: JSONObject, next: String? = null) = HttpResult(
        200, JSONObject().put("transactions", JSONArray(txs.toList())).put("continuation_key", next ?: JSONObject.NULL).toString()
    )

    private fun linked(done: Boolean = true, start: Int = 20200101) = store.replace(
        BankState(
            applicationId = "app-id", privateKeyPem = pem,
            connections = listOf(
                BankConnection(
                    bankName = "Commerzbank", country = "DE", sessionId = "s1", validUntilMillis = clock + 86_400_000L * 30,
                    requiredPsuHeaders = emptyList(), maxConsentSeconds = bank.maxConsentSeconds,
                    accounts = listOf(
                        LinkedAccount("uid1", "hash1", "Giro ·1234", "EUR", accountId, firstImportDone = done, startDateKey = if (done) start else 0)
                    )
                )
            )
        )
    )

    private fun stored() = runBlocking { repository.getAllTransactionsOnce().filter { it.accountId == accountId } }

    // --- API client ---

    @Test
    fun jwtIsSignedAsDocumented() {
        val (header, payload, signature) = client().createJwt().split(".")
        fun decode(part: String) = Base64.decode(part, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val head = JSONObject(String(decode(header)))
        assertEquals("RS256", head.getString("alg"))
        assertEquals("app-id", head.getString("kid"))
        val body = JSONObject(String(decode(payload)))
        assertEquals("enablebanking.com", body.getString("iss"))
        assertEquals("api.enablebanking.com", body.getString("aud"))
        assertTrue(body.getLong("exp") - body.getLong("iat") in 1..86400)
        val valid = Signature.getInstance("SHA256withRSA").run {
            initVerify(keys.public)
            update("$header.$payload".toByteArray())
            verify(decode(signature))
        }
        assertTrue(valid)
    }

    @Test
    fun pemKeyIsReadAndOtherFilesAreRejected() {
        assertNotNull(EnableBankingKey.parse(pem))
        assertNotNull(EnableBankingKey.parse(pem.replace("\n", "\r\n")))
        assertNull(EnableBankingKey.parse("kein Schlüssel"))
        assertNull(EnableBankingKey.parse("-----BEGIN PRIVATE KEY-----\nabc\n-----END PRIVATE KEY-----"))
    }

    @Test
    fun allPagesAreReadEvenEmptyOnesAndPendingBookingsAreSkipped() {
        respond = { r ->
            when {
                "continuation_key=k1" in r.path -> page(next = "k2")
                "continuation_key=k2" in r.path -> page(tx("b", "2.00"), tx("p", "9.00", status = "PDNG"))
                else -> page(tx("a", "1.00"), next = "k1")
            }
        }
        val result = client().bookedTransactions("uid1", "2026-01-01", emptyMap())
        assertEquals(listOf("a", "b"), result.map { it.entryReference })
        assertEquals(listOf(-100L, -200L), result.map { it.signedCents })
        assertTrue(requests.all { "date_from=2026-01-01" in it.path })
    }

    @Test
    fun endlessPagingIsAnErrorInsteadOfAPartialList() {
        respond = { page(tx("a", "1.00"), next = "same") }
        try {
            client().bookedTransactions("uid1", "2026-01-01", emptyMap())
            fail()
        } catch (_: EnableBankingException) {
        }
    }

    @Test
    fun signAndCentsAreExact() {
        respond = {
            page(
                tx("a", "1234.56", indicator = "CRDT"), tx("b", "-0.1", indicator = "DBIT"),
                tx("c", "19.99"), tx("d", "5", indicator = "CRDT")
            )
        }
        assertEquals(listOf(123456L, -10L, -1999L, 500L), client().bookedTransactions("u", "2026-01-01", emptyMap()).map { it.signedCents })
    }

    // --- Storage ---

    @Test
    fun accessDataSurvivesRoundtripAndIsNotStoredInPlainText() {
        linked()
        store.updateAccount("hash1") { it.copy(seen = mapOf("ref;\"1" to 20260101)) }
        val loaded = store.load()
        assertEquals(pem, loaded.privateKeyPem)
        assertEquals(mapOf("ref;\"1" to 20260101), loaded.connections.single().accounts.single().seen)
        assertEquals(accountId, loaded.connections.single().accounts.single().localAccountId)
        assertFalse(file.readText(Charsets.ISO_8859_1).contains("PRIVATE KEY"))
        assertFalse(loaded.toString().contains("PRIVATE"))
    }

    @Test
    fun unreadableAccessDataAreNotOverwritten() {
        linked()
        val before = file.readBytes()
        val broken = BankStore(file, object : SecretBox {
            override fun encrypt(plain: ByteArray) = plain
            override fun decrypt(encrypted: ByteArray): ByteArray = throw IllegalStateException("keystore busy")
        })
        assertFalse(broken.load().isConfigured)
        assertTrue(runCatching { broken.update { it.copy(applicationId = "x") } }.isFailure)
        assertTrue(before.contentEquals(file.readBytes()))
    }

    // --- Consent ---

    private fun authorize(manager: BankSyncManager): String {
        val url = manager.startAuthorization(bank, redirect)
        assertEquals("https://bank.example/login", url)
        return JSONObject(requests.last { it.path == "/auth" }.body!!).getString("state")
    }

    private val authResponses: (Request) -> HttpResult = { r ->
        when (r.path) {
            "/auth" -> HttpResult(200, """{"url":"https://bank.example/login"}""")
            "/sessions" -> HttpResult(
                200,
                """{"session_id":"s2","accounts":[{"uid":"uid2","identification_hash":"hash1","account_id":{"iban":"DE00123456789"},"name":"Giro","currency":"EUR"}]}"""
            )
            else -> HttpResult(404, "")
        }
    }

    @Test
    fun foreignOrRepeatedCallbacksAreIgnored() {
        store.replace(BankState("app-id", pem))
        respond = authResponses
        val manager = manager()
        val state = authorize(manager)
        assertNull(manager.finishAuthorization("$redirect?code=c&state=wrong", redirect))
        assertNull(manager.finishAuthorization("https://evil.example/bank?code=c&state=$state", redirect))
        assertNull(manager.finishAuthorization("$redirect.evil.example/?code=c&state=$state", redirect))
        assertTrue(requests.none { it.path == "/sessions" })
        val connection = manager.finishAuthorization(" $redirect?state=$state&code=c\n", redirect)!!
        assertEquals("Giro ·6789", connection.accounts.single().label)
        assertNull(manager.finishAuthorization("$redirect?code=c&state=$state", redirect))
    }

    @Test
    fun consentIsLimitedToWhatTheBankAllows() {
        store.replace(BankState("app-id", pem))
        respond = authResponses
        manager().startAuthorization(bank.copy(maxConsentSeconds = 90L * 86400), redirect)
        assertTrue(store.load().pending!!.validUntilMillis < clock + 90L * 86_400_000)
        val body = JSONObject(requests.last().body!!)
        assertTrue(body.getJSONObject("access").getString("valid_until").endsWith("+00:00"))
        assertEquals("personal", body.getString("psu_type"))
    }

    @Test
    fun renewalKeepsTheAccountSettings() {
        linked()
        store.updateAccount("hash1") { it.copy(seen = mapOf("a" to 20260101)) }
        respond = authResponses
        val manager = manager()
        val state = authorize(manager)
        manager.finishAuthorization("$redirect?code=c&state=$state", redirect)
        val connection = store.load().connections.single()
        assertEquals("s2", connection.sessionId)
        val account = connection.accounts.single()
        assertEquals("uid2", account.uid)
        assertEquals(accountId, account.localAccountId)
        assertTrue(account.firstImportDone)
        assertEquals(mapOf("a" to 20260101), account.seen)
    }

    @Test
    fun emptyAccountListExplainsTheMissingLink() {
        store.replace(BankState("app-id", pem))
        respond = { r -> if (r.path == "/sessions") HttpResult(200, """{"session_id":"s","accounts":[]}""") else authResponses(r) }
        val manager = manager()
        val state = authorize(manager)
        val error = runCatching { manager.finishAuthorization("$redirect?code=c&state=$state", redirect) }.exceptionOrNull()
        assertTrue(BankSyncManager.germanMessage(error!!).contains("Control Panel"))
        assertTrue(store.load().connections.isEmpty())
    }

    // --- Import ---

    @Test
    fun newBookingsAreStoredOnceWithReadableName() = runBlocking {
        linked()
        respond = { page(tx("r1", "12.34"), tx("r2", "1500.00", party = "Arbeitgeber AG", text = "Gehalt", indicator = "CRDT")) }
        assertEquals(2, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertEquals(0, manager().sync(SyncTrigger.MANUAL).importedCount)
        val bookings = stored()
        assertEquals(2, bookings.size)
        val rewe = bookings.single { it.amountCents == 1234L }
        assertEquals(TransactionType.EXPENSE, rewe.type)
        assertTrue(rewe.merchantName, rewe.merchantName.contains("REWE", ignoreCase = true))
        assertNotNull(rewe.categoryId)
        assertEquals(TransactionType.INCOME, bookings.single { it.amountCents == 150000L }.type)
    }

    @Test
    fun deletedBookingDoesNotComeBack() = runBlocking {
        linked()
        respond = { page(tx("r1", "12.34")) }
        manager().sync(SyncTrigger.MANUAL)
        repository.deleteTransaction(stored().single())
        assertEquals(0, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertTrue(stored().isEmpty())
    }

    @Test
    fun secondIdenticalPurchaseOfTheDayIsNotLost() = runBlocking {
        linked()
        respond = { page(tx("r1", "2.80", party = "Bäckerei Müller")) }
        manager().sync(SyncTrigger.MANUAL)
        respond = { page(tx("r2", "2.80", party = "Bäckerei Müller"), tx("r1", "2.80", party = "Bäckerei Müller")) }
        assertEquals(1, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertEquals(2, stored().size)
        assertEquals(0, manager().sync(SyncTrigger.MANUAL).importedCount)
    }

    @Test
    fun bookingsWithoutReferenceAreCountedCorrectly() = runBlocking {
        linked()
        respond = { page(tx(null, "2.80"), tx(null, "2.80")) }
        assertEquals(2, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertEquals(0, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertEquals(2, stored().size)
    }

    @Test
    fun bookingImportedByCsvBeforeIsRecognised() = runBlocking {
        val account = repository.getAccountsOnce().first { it.id == accountId }
        val (y, m, d) = today().split("-")
        val csv = "Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag;Währung\n" +
            "$d.$m.$y;$d.$m.$y;Lastschrift;\"REWE Markt GmbH Einkauf End-to-End-Ref.: 123\";-12,34;EUR\n"
        val parsed = CsvBankImporter.parseCsv(csv, account, listOf(account), repository.getCategoriesOnce(), emptyList(), emptyList(), emptySet())
        assertEquals(1, ImportCommitter(repository).commit(parsed.items, false).importedCount)

        linked(done = false)
        respond = { page(tx("r1", "12.34"), tx("r2", "5.00", party = "Netflix")) }
        val first = manager().prepareFirstImport("hash1")
        assertEquals(listOf(true, false), first.result.items.map { it.isDuplicate })
        // The fetch starts on the day of the last CSV booking, not earlier
        assertTrue(requests.last().path.contains("date_from=${today()}"))
    }

    @Test
    fun firstImportStoresNothingAndDeselectedBookingsStayAway() = runBlocking {
        linked(done = false)
        respond = { page(tx("r1", "12.34"), tx("r2", "5.00", party = "Netflix")) }
        assertEquals(0, manager().sync(SyncTrigger.BACKGROUND).importedCount)
        assertTrue(requests.isEmpty())

        val first = manager().prepareFirstImport("hash1")
        assertTrue(stored().isEmpty())
        val items = first.result.items.map { it.copy(isSelectedForImport = it.amountCents == 1234L) }
        assertEquals(1, ImportCommitter(repository).commit(items, false).importedCount)
        manager().confirmFirstImport(first)
        assertEquals(0, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertEquals(listOf(1234L), stored().map { it.amountCents })
    }

    @Test
    fun manualRoundedEntryIsReplacedInsteadOfDoubled() = runBlocking {
        linked()
        val ym = today().take(7)
        val day = today().takeLast(2).toInt()
        repository.upsertTransaction(
            TransactionEntity(
                merchantName = "REWE", amountCents = 1200, yearMonth = ym, dayOfMonth = day,
                dateKey = DateUtils.makeDateKey(ym, day), accountId = accountId
            )
        )
        respond = { page(tx("r1", "12.34")) }
        manager().sync(SyncTrigger.MANUAL)
        assertEquals(listOf(1234L), stored().map { it.amountCents })
    }

    @Test
    fun foreignCurrencyIsSkippedAndReported() = runBlocking {
        linked()
        respond = { page(tx("r1", "12.34", currency = "USD")) }
        assertEquals(0, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertTrue(store.load().connections.single().lastError.contains("fremder Währung"))
    }

    @Test
    fun unreadableBookingIsSkippedAndTheRestImported() = runBlocking {
        linked()
        val broken = JSONObject().put("entry_reference", "x").put("status", "BOOK").put("booking_date", today())
        respond = { page(tx("r1", "12.34"), broken, tx("r2", "12,50", party = "Bäckerei Korn")) }
        assertEquals(2, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertEquals(setOf(-1234L, -1250L), stored().map { it.amountCents.let { c -> if (c > 0) -c else c } }.toSet())
        assertTrue(store.load().connections.single().lastError.contains("nicht gelesen"))
    }

    // --- Limits ---

    @Test
    fun backgroundSyncKeepsTheDailyLimit() = runBlocking {
        linked()
        respond = { page() }
        fun bookingRequests() = requests.filter { "/transactions" in it.path }
        fun balanceRequests() = requests.filter { it.path.endsWith("/balances") }
        manager().sync(SyncTrigger.BACKGROUND)
        clock += 60 * 60 * 1000
        manager().sync(SyncTrigger.BACKGROUND)
        manager().sync(SyncTrigger.APP_OPENED)
        assertEquals(1, bookingRequests().size)
        assertTrue("the balance is only asked for while the user is present", balanceRequests().isEmpty())
        psu = mapOf("Psu-User-Agent" to "x")
        manager().sync(SyncTrigger.APP_OPENED)
        assertEquals(2, bookingRequests().size)
        assertEquals(1, balanceRequests().size)
        assertTrue("Psu-User-Agent" in bookingRequests().last().headers)
        clock += 6L * 60 * 60 * 1000
        manager().sync(SyncTrigger.BACKGROUND)
        assertEquals(3, bookingRequests().size)
        assertEquals(1, balanceRequests().size)
        assertFalse("Psu-User-Agent" in bookingRequests().last().headers)
    }

    @Test
    fun bookedBalanceBecomesTheRealBalanceAndLaterBookingsAreAdded() = runBlocking {
        linked()
        psu = mapOf("Psu-User-Agent" to "x")
        // Bookings are stored with the real time, the balance is read after them
        clock = System.currentTimeMillis() + 60_000L
        respond = { request ->
            if (request.path.endsWith("/balances")) {
                HttpResult(200, """{"balances":[
                    {"balance_type":"ITAV","balance_amount":{"currency":"EUR","amount":"999.00"},"reference_date":"${today()}"},
                    {"balance_type":"CLBD","balance_amount":{"currency":"EUR","amount":"-12.34"},"reference_date":"${today()}"}
                ]}""")
            } else {
                page(tx("r1", "-5.00"))
            }
        }
        manager().sync(SyncTrigger.MANUAL)
        val account = repository.getAccountsOnce().single { it.id == accountId }
        assertEquals(-1_234L, account.balanceAnchorCents)
        assertEquals(com.example.data.model.BalanceAnchorSource.BANK_SYNC, account.balanceAnchorSource)
        assertEquals(-1_234L, store.load().connections.single().accounts.single().balanceCents)
        // The fetched booking is part of the bank's balance and is not added again
        val balance = com.example.domain.AccountBalanceCalculations.computeAccountBalances(
            repository.getAccountsOnce(), repository.getAllTransactionsOnce(), today().replace("-", "").toInt()
        ).single { it.account.id == accountId }
        assertEquals(-1_234L, balance.balanceCents)

        // A booking stored after the balance was read is added on top
        repository.upsertTransaction(
            TransactionEntity(
                merchantName = "Bäcker", amountCents = 300, yearMonth = today().take(7), dayOfMonth = today().takeLast(2).toInt(),
                dateKey = today().replace("-", "").toInt(), accountId = accountId, createdAt = clock + 1_000L
            )
        )
        val later = com.example.domain.AccountBalanceCalculations.computeAccountBalances(
            repository.getAccountsOnce(), repository.getAllTransactionsOnce(), today().replace("-", "").toInt()
        ).single { it.account.id == accountId }
        assertEquals(-1_534L, later.balanceCents)
    }

    @Test
    fun rateLimitPausesRequestsWithoutUser() = runBlocking {
        linked()
        respond = { HttpResult(429, """{"error":"ASPSP_RATE_LIMIT_EXCEEDED","message":"limit"}""") }
        assertEquals(1, manager().sync(SyncTrigger.MANUAL).errors.size)
        manager().sync(SyncTrigger.MANUAL)
        assertEquals(1, requests.size)
        psu = mapOf("Psu-User-Agent" to "x")
        manager().sync(SyncTrigger.MANUAL)
        assertEquals(2, requests.size)
    }

    @Test
    fun expiredConsentIsMarkedAndNotRequestedAgain() = runBlocking {
        linked()
        respond = { HttpResult(401, """{"error":"EXPIRED_SESSION","message":"expired"}""") }
        assertTrue(manager().sync(SyncTrigger.MANUAL).errors.single().contains("abgelaufen"))
        assertTrue(store.load().connections.single().needsRenewal)
        manager().sync(SyncTrigger.MANUAL)
        assertEquals(1, requests.size)
    }

    @Test
    fun failedSyncKeepsThePositionSoNothingIsSkipped() = runBlocking {
        linked()
        respond = { HttpResult(500, """{"error":"ASPSP_ERROR","message":"down"}""") }
        manager().sync(SyncTrigger.MANUAL)
        assertEquals(0L, store.load().connections.single().accounts.single().lastSuccessMillis)
        respond = { page(tx("r1", "12.34", date = today(5))) }
        assertEquals(1, manager().sync(SyncTrigger.MANUAL).importedCount)
        assertEquals("", store.load().connections.single().lastError)
    }

    @Test
    fun rejectedUserHeadersFallBackToAPlainRequest() = runBlocking {
        linked()
        psu = mapOf("Psu-User-Agent" to "x")
        respond = { r ->
            if ("Psu-User-Agent" in r.headers) HttpResult(422, """{"error":"PSU_HEADER_INVALID","message":"x"}""") else page(tx("r1", "1.00"))
        }
        assertEquals(1, manager().sync(SyncTrigger.MANUAL).importedCount)
    }

    @Test
    fun userHeadersAreCompleteOrAbsent() {
        val available = mapOf("Psu-User-Agent" to "ua", "Psu-Accept" to "a")
        assertTrue(PsuHeaders.select(listOf("psu-ip-address"), available).isEmpty())
        assertEquals(setOf("Psu-User-Agent"), PsuHeaders.select(emptyList(), available).keys)
        assertEquals(
            setOf("Psu-Ip-Address", "Psu-User-Agent"),
            PsuHeaders.select(listOf("PSU-IP-Address"), available + ("Psu-Ip-Address" to "2001:db8::1")).keys
        )
    }

    @Test
    fun deletingAllBookingsLeadsToACheckedImportAgain() = runBlocking {
        linked()
        manager().onAllDataReplaced(keepAssignments = true)
        val account = store.load().connections.single().accounts.single()
        assertFalse(account.firstImportDone)
        assertEquals(accountId, account.localAccountId)
        manager().onAllDataReplaced(keepAssignments = false)
        assertNull(store.load().connections.single().accounts.single().localAccountId)
    }

    @Test
    fun payPalReferenceMatchesTheTransactionCodeOfTheCsvExport() = runBlocking {
        val paypal = AccountEntity(id = 77, name = "PayPal")
        val (y, m, d) = today().split("-")
        val csv = "\"Datum\",\"Name\",\"Typ\",\"Status\",\"Währung\",\"Brutto\",\"Transaktionscode\"\n" +
            "\"$d.$m.$y\",\"Spotify AB\",\"Zahlung\",\"Abgeschlossen\",\"EUR\",\"-10,99\",\"8AB12345CD678901E\"\n"
        val imported = CsvBankImporter.parseCsv(csv, paypal, listOf(paypal), emptyList(), emptyList(), emptyList(), emptySet()).items.single()
        val api = ApiTransaction("8AB12345CD678901E", today(), -1099, "EUR", "Spotify", "", "")
        val parsed = BankTransactionParser.parse(
            BankTransactionParser.withKeys(listOf(api)), "PayPal", paypal, emptyList(), emptyList(), emptyList(),
            setOf(imported.externalHash), emptyList()
        )
        assertTrue(parsed.result.items.single().isDuplicate)
    }

    @Test
    fun specialCharactersInTextsDoNotBreakRows() {
        val account = AccountEntity(id = 1, name = "Giro")
        val txs = listOf(
            ApiTransaction("a", today(), -100, "EUR", "Müller; \"Söhne\" & Co", "Zeile 1\nZeile 2; x", "Karte"),
            ApiTransaction("b", today(), 250, "EUR", "", "", "")
        )
        val keyed = BankTransactionParser.withKeys(txs)
        val parsed = BankTransactionParser.parse(keyed, "Commerzbank", account, emptyList(), emptyList(), emptyList(), emptySet(), emptyList())
        assertEquals(listOf(100L, 250L), parsed.result.items.map { it.amountCents })
        assertEquals(listOf("a", "b"), parsed.result.items.map { parsed.keysByItemId[it.id] })
        assertNotEquals("", parsed.result.items.first().merchantName)
    }
}
