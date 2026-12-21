package com.example.bank

import android.net.Uri
import com.example.data.model.TransactionEntity
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.AccountBalanceCalculations
import com.example.domain.CsvParseResult
import com.example.domain.DateUtils
import com.example.system.AppErrorLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

enum class SyncTrigger { MANUAL, APP_OPENED, BACKGROUND }

/** First bookings of an account, shown to the user before anything is stored. */
class FirstImport(
    val identificationHash: String,
    val result: CsvParseResult,
    val startDateKey: Int,
    val fetchedAtMillis: Long,
    val seen: Map<String, Int>,
    val notice: String
)

class SyncSummary(
    val importedCount: Int = 0,
    val months: Set<String> = emptySet(),
    val undoSteps: List<ImportCommitter.UndoStep> = emptyList(),
    val errors: List<String> = emptyList(),
    val attemptedAccounts: Int = 0
)

class BankSyncManager(
    private val repository: FinanceRepository,
    private val committer: ImportCommitter,
    private val store: BankStore,
    private val clientFactory: (BankState) -> EnableBankingClient = ::defaultClient,
    private val psuHeaders: (required: List<String>) -> Map<String, String> = { emptyMap() },
    private val now: () -> Long = System::currentTimeMillis
) {
    private fun client(): EnableBankingClient = clientFactory(store.load())

    // --- Setup ---

    /** Checks the access data with the API and stores them. Returns a hint if something is still missing. */
    fun configure(applicationId: String, pem: String, redirectUrl: String): String? {
        val id = applicationId.trim()
        require(Regex("[0-9a-fA-F-]{36}").matches(id)) {
            "Die Application ID hat nicht das richtige Format (36 Zeichen mit Bindestrichen)."
        }
        require(EnableBankingKey.parse(pem) != null) {
            "Das ist keine passende Schlüsseldatei. Wähle die .pem-Datei, die Enable Banking beim Registrieren heruntergeladen hat."
        }
        val candidate = BankState(applicationId = id, privateKeyPem = pem)
        val application = clientFactory(candidate).application()
        val old = store.load()
        if (old.applicationId == id) {
            store.update { it.copy(privateKeyPem = pem) }
        } else {
            // Sessions belong to the application that created them
            store.replace(candidate)
        }
        return when {
            redirectUrl !in application.redirectUrls ->
                "Gespeichert, aber im Control Panel fehlt die Redirect-URL $redirectUrl"
            !application.active ->
                "Gespeichert, aber die Anwendung ist noch nicht aktiv. Verknüpfe im Control Panel deine Konten („Activate by linking accounts“)."
            else -> null
        }
    }

    fun availableBanks(): List<BankInfo> {
        val client = client()
        // PayPal is listed once for Europe, under Luxembourg
        val paypal = runCatching { client.banks("LU") }.getOrDefault(emptyList())
            .filter { it.name.contains("paypal", ignoreCase = true) }
        return (client.banks("DE") + paypal).distinctBy { it.name to it.country }.sortedBy { it.name.lowercase() }
    }

    fun startAuthorization(bank: BankInfo, redirectUrl: String): String {
        val state = UUID.randomUUID().toString()
        val maxSeconds = bank.maxConsentSeconds.takeIf { it > 0 }?.coerceAtMost(MAX_CONSENT_SECONDS) ?: DEFAULT_CONSENT_SECONDS
        // One minute less: the limit is checked against the server's clock
        val validUntil = now() + (maxSeconds - 60) * 1000
        val url = client().startAuthorization(bank, redirectUrl, state, validUntil)
        store.update { it.copy(pending = PendingAuthorization(state, bank, validUntil)) }
        return url
    }

    /** Handles the address the bank sends the user back to. Returns the connection or null if it doesn't belong to us. */
    fun finishAuthorization(callbackUrl: String, redirectUrl: String): BankConnection? {
        if (!isCallback(callbackUrl, redirectUrl)) return null
        val uri = Uri.parse(callbackUrl.trim())
        val pending = store.load().pending ?: return null
        val state = uri.getQueryParameter("state").orEmpty()
        if (!MessageDigest.isEqual(state.toByteArray(), pending.state.toByteArray())) return null

        val error = uri.getQueryParameter("error").orEmpty()
        val code = uri.getQueryParameter("code").orEmpty()
        if (error.isNotBlank() || code.isBlank()) {
            store.update { it.copy(pending = null) }
            throw EnableBankingException(0, error, "Die Freigabe bei ${pending.bank.name} wurde abgebrochen oder abgelehnt.")
        }
        val session = client().createSession(code)
        if (session.accounts.isEmpty()) {
            store.update { it.copy(pending = null) }
            throw EnableBankingException(
                0, "NO_ACCOUNTS_ADDED",
                "${pending.bank.name} hat kein Konto freigegeben. Verknüpfe genau dieses Konto zuerst im Control Panel von Enable Banking."
            )
        }
        var connection: BankConnection? = null
        store.update { current ->
            val known = current.connections.flatMap { it.accounts }.associateBy { it.identificationHash }
            val accounts = session.accounts.map { api ->
                // Renewal: new ids, but the account keeps its settings
                known[api.identificationHash]?.copy(uid = api.uid, label = api.label, currency = api.currency)
                    ?: LinkedAccount(api.uid, api.identificationHash, api.label, api.currency)
            }
            val created = BankConnection(
                bankName = pending.bank.name,
                country = pending.bank.country,
                sessionId = session.sessionId,
                validUntilMillis = pending.validUntilMillis,
                requiredPsuHeaders = pending.bank.requiredPsuHeaders,
                maxConsentSeconds = pending.bank.maxConsentSeconds,
                accounts = accounts
            )
            connection = created
            val renewed = accounts.map { it.identificationHash }.toSet()
            val others = current.connections
                .map { c -> c.copy(accounts = c.accounts.filterNot { it.identificationHash in renewed }) }
                .filter { it.accounts.isNotEmpty() }
            current.copy(connections = others + created, pending = null)
        }
        return connection
    }

    fun assignAccount(identificationHash: String, localAccountId: Long?) {
        store.updateAccount(identificationHash) { acc ->
            if (acc.localAccountId == localAccountId) acc
            else acc.copy(
                localAccountId = localAccountId,
                firstImportDone = false, startDateKey = 0, lastSuccessMillis = 0L, seen = emptyMap()
            )
        }
    }

    fun disconnect(sessionId: String) {
        runCatching { client().deleteSession(sessionId) } // the consent may be gone already
        store.update { state -> state.copy(connections = state.connections.filterNot { it.sessionId == sessionId }) }
    }

    /** Bookings were replaced or deleted as a whole: the next import is checked by the user again. */
    fun onAllDataReplaced(keepAssignments: Boolean) {
        if (store.load().connections.isEmpty()) return
        store.update { state ->
            state.copy(connections = state.connections.map { c ->
                c.copy(accounts = c.accounts.map {
                    it.copy(
                        localAccountId = it.localAccountId.takeIf { keepAssignments },
                        firstImportDone = false, startDateKey = 0, lastSuccessMillis = 0L, seen = emptyMap()
                    )
                })
            })
        }
    }

    /** Updates linked PSD2 bank accounts when a local account is deleted (remapping to target account or unlinking). */
    fun onLocalAccountDeleted(deletedAccountId: Long, replacementAccountId: Long?): BankState? {
        val current = store.load()
        val hasMatch = current.connections.any { c -> c.accounts.any { it.localAccountId == deletedAccountId } }
        if (!hasMatch) return null
        store.update { state ->
            state.copy(connections = state.connections.map { c ->
                c.copy(accounts = c.accounts.map { acc ->
                    if (acc.localAccountId != deletedAccountId) {
                        acc
                    } else if (replacementAccountId != null) {
                        acc.copy(localAccountId = replacementAccountId)
                    } else {
                        acc.copy(
                            localAccountId = null,
                            firstImportDone = false,
                            startDateKey = 0,
                            lastSuccessMillis = 0L,
                            seen = emptyMap()
                        )
                    }
                })
            })
        }
        return current
    }

    fun restoreStateSnapshot(snapshot: BankState) {
        store.replace(snapshot)
    }

    /** Runs [block] while no sync or first import (also from the background job) can run. */
    suspend fun <T> exclusive(block: suspend () -> T): T = syncLock.withLock { block() }

    // --- Import ---

    private class Fetched(
        val parsed: BankTransactionParser.Parsed,
        val keyed: List<BankTransactionParser.KeyedTransaction>,
        val startDateKey: Int,
        val notice: String
    )

    private suspend fun fetch(connection: BankConnection, account: LinkedAccount, headers: Map<String, String>): Fetched? {
        val allAccounts = repository.getAccountsOnce()
        val localAccount = allAccounts.firstOrNull { it.id == account.localAccountId } ?: return null
        val existing = repository.getAllTransactionsOnce()
        val today = DateUtils.currentDateKey()
        val earliestAvailable = minusDays(today, HISTORY_DAYS)
        val start = account.startDateKey.takeIf { it > 0 } ?: firstStartDate(existing, localAccount.id, today)
        val from = if (account.lastSuccessMillis > 0L) maxOf(start, minusDays(dateKeyOf(account.lastSuccessMillis), OVERLAP_DAYS)) else start

        var notice = ""
        var requestedFrom = from
        val (all, unreadable) = try {
            request(account.uid, requestedFrom, headers)
        } catch (e: EnableBankingException) {
            if (e.errorCode != "WRONG_TRANSACTIONS_PERIOD" || from >= earliestAvailable) throw e
            requestedFrom = earliestAvailable
            notice = "${connection.bankName} liefert nur Buchungen ab ${DateUtils.formatDateGerman(earliestAvailable)}. Ältere bitte per CSV importieren."
            request(account.uid, requestedFrom, headers)
        }
        if (unreadable > 0) {
            // Skipped instead of blocking the whole account; no booking content goes into the log
            AppErrorLogger.logError("Bankverbindung (${connection.bankName})", "$unreadable Buchung(en) nicht lesbar und übersprungen")
            notice = listOf(notice, "$unreadable Buchung(en) konnten nicht gelesen werden und wurden übersprungen.")
                .filter { it.isNotBlank() }.joinToString(" ")
        }
        val keyed = BankTransactionParser.withKeys(all).filter { it.dateKey >= requestedFrom }
        val foreign = keyed.count { it.tx.currency.isNotBlank() && it.tx.currency != "EUR" }
        if (foreign > 0) {
            notice = listOf(notice, "$foreign Buchung(en) in fremder Währung übersprungen.").filter { it.isNotBlank() }.joinToString(" ")
        }
        val usable = keyed
            .filter { it.tx.signedCents != 0L && (it.tx.currency.isBlank() || it.tx.currency == "EUR") }
            // Known bookings first: they claim their stored counterpart before a new, similar one can be taken for it
            .sortedBy { it.key !in account.seen }
        if (connection.bankName.contains("paypal", ignoreCase = true)) {
            // Top-ups and payouts arrive without any text: keep their type label to check the transfer detection later
            usable.filter { it.key !in account.seen && it.tx.counterparty.isBlank() && it.tx.purpose.isBlank() }.forEach {
                AppErrorLogger.logError(
                    "PayPal-Sync (Hinweis)",
                    "Buchung ohne Text, Typ „${it.tx.typeLabel.ifBlank { "leer" }}“"
                )
            }
        }
        val parsed = if (usable.isEmpty()) {
            BankTransactionParser.Parsed(
                CsvParseResult(com.example.domain.BankCsvFormat.GENERIC, emptyList(), 0, 0),
                emptyMap()
            )
        } else {
            BankTransactionParser.parse(
                transactions = usable,
                bankName = connection.bankName,
                account = localAccount,
                categories = repository.getCategoriesOnce(),
                rules = repository.getMerchantRulesOnce(),
                existingTransactions = existing,
                existingHashes = repository.getAllExternalHashes(),
                fixedItems = repository.getFixedItemsOnce(),
                allAccounts = allAccounts
            )
        }
        return Fetched(parsed, usable, if (account.startDateKey > 0) start else requestedFrom, notice)
    }

    /** Some banks reject the user headers; without them the request only counts towards their daily limit. */
    private fun request(uid: String, fromDateKey: Int, headers: Map<String, String>): Pair<List<ApiTransaction>, Int> {
        var unreadable = 0
        val items = try {
            client().bookedTransactions(uid, isoDate(fromDateKey), headers) { unreadable++ }
        } catch (e: EnableBankingException) {
            if (!e.isPsuHeaderProblem || headers.isEmpty()) throw e
            unreadable = 0
            client().bookedTransactions(uid, isoDate(fromDateKey), emptyMap()) { unreadable++ }
        }
        return items to unreadable
    }

    /** Fetches the first bookings of an account. They are only stored after [confirmFirstImport]. */
    suspend fun prepareFirstImport(identificationHash: String): FirstImport = syncLock.withLock {
        val (connection, account) = find(identificationHash)
            ?: throw IllegalStateException("Dieses Konto ist nicht mehr verbunden.")
        val fetched = guarded(connection) { fetch(connection, account, psuHeaders(connection.requiredPsuHeaders)) }
            ?: throw IllegalStateException("Ordne das Konto zuerst einem Konto der App zu.")
        FirstImport(
            identificationHash = identificationHash,
            result = fetched.parsed.result,
            startDateKey = fetched.startDateKey,
            fetchedAtMillis = now(),
            seen = fetched.keyed.associate { it.key to it.dateKey },
            notice = fetched.notice
        )
    }

    fun confirmFirstImport(import: FirstImport) {
        store.updateAccount(import.identificationHash) {
            it.copy(
                firstImportDone = true,
                startDateKey = import.startDateKey,
                lastSuccessMillis = import.fetchedAtMillis,
                seen = import.seen
            )
        }
    }

    /** Books everything new of all accounts whose first import was confirmed. */
    suspend fun sync(trigger: SyncTrigger): SyncSummary = syncLock.withLock {
        var imported = 0
        var attempted = 0
        val months = mutableSetOf<String>()
        val undoSteps = mutableListOf<ImportCommitter.UndoStep>()
        val errors = mutableListOf<String>()

        for (connection in store.load().connections) {
            val accounts = connection.accounts.filter { it.firstImportDone && it.localAccountId != null }
            if (accounts.isEmpty()) continue
            if (connection.isExpired(now())) {
                errors.add("Die Freigabe für ${connection.bankName} ist abgelaufen. Bitte in den Einstellungen erneuern.")
                continue
            }
            val headers = if (trigger == SyncTrigger.BACKGROUND) emptyMap() else psuHeaders(connection.requiredPsuHeaders)
            if (!isDue(connection, trigger, online = headers.isNotEmpty())) continue
            store.updateConnection(connection.sessionId) { it.copy(lastAttemptMillis = now()) }

            for (account in accounts) {
                attempted++
                try {
                    val fetched = guarded(connection) { fetch(connection, account, headers) } ?: continue
                    val items = fetched.parsed.result.items.filter {
                        it.isDuplicate || fetched.parsed.keysByItemId[it.id] !in account.seen
                    }
                    if (items.any { !it.isDuplicate || it.upgradesLiveTxId != null }) {
                        val result = committer.commit(items, rememberCategoriesAsRules = false)
                        if (result.importedCount > 0) {
                            imported += result.importedCount
                            items.filterNot { it.isDuplicate }.mapTo(months) { it.yearMonth }
                            undoSteps.add(ImportCommitter.UndoStep("${connection.bankName}: ${result.label}", result.revert))
                        }
                    }
                    // Only while the user is present: in the background the bank allows four requests a day,
                    // and they are needed for the bookings.
                    if (headers.isNotEmpty() || trigger == SyncTrigger.MANUAL) refreshBalance(account, headers)
                    val from = fetched.keyed.minOfOrNull { it.dateKey } ?: 0
                    store.updateAccount(account.identificationHash) { current ->
                        current.copy(
                            lastSuccessMillis = now(),
                            seen = current.seen.filterValues { it >= from || it >= minusDays(DateUtils.currentDateKey(), OVERLAP_DAYS + 3) } +
                                fetched.keyed.associate { it.key to it.dateKey }
                        )
                    }
                    store.updateConnection(connection.sessionId) { it.copy(lastError = fetched.notice) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val message = germanMessage(e, connection.bankName)
                    errors.add(message)
                    if ((e as? EnableBankingException)?.let { it.isConsentGone || it.isRateLimit } == true) break
                }
            }
        }
        SyncSummary(imported, months, undoSteps, errors, attempted)
    }

    /**
     * Reads the booked balance of [account] and makes it the real balance of its app account: bookings stored
     * so far are part of it, later ones are added. A failure here never fails the sync of the bookings.
     */
    private suspend fun refreshBalance(account: LinkedAccount, headers: Map<String, String>) {
        val localId = account.localAccountId ?: return
        val balance = try {
            try {
                client().bookedBalance(account.uid, headers)
            } catch (e: EnableBankingException) {
                if (!e.isPsuHeaderProblem || headers.isEmpty()) throw e
                client().bookedBalance(account.uid, emptyMap())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppErrorLogger.logError("Kontostand (Bankverbindung)", germanMessage(e))
            return
        } ?: run {
            AppErrorLogger.logError("Kontostand (Bankverbindung)", "Die Bank meldet keinen Kontostand")
            return
        }
        if (balance.type !in EnableBankingClient.BOOKED_BALANCE_TYPES) {
            // e.g. PayPal: only an available balance – fine without credit line, but worth knowing when checking
            AppErrorLogger.logError("Kontostand (Bankverbindung, Hinweis)", "Kein gebuchter Saldo, verwendet: ${balance.type.ifBlank { "ohne Typ" }}")
        }
        if (balance.currency.isNotBlank() && account.currency.isNotBlank() && !balance.currency.equals(account.currency, ignoreCase = true)) return
        val fetchedAt = now()
        // The amount is the balance right now; banks send an outdated reference date with it (Commerzbank: start of month)
        val dateKey = dateKeyOf(fetchedAt)
        store.updateAccount(account.identificationHash) {
            it.copy(balanceCents = balance.signedCents, balanceDateKey = dateKey, balanceFetchedMillis = fetchedAt)
        }
        adoptBalance(repository, localId, balance.signedCents, dateKey, fetchedAt, com.example.data.model.BalanceAnchorSource.BANK_SYNC)
    }

    private fun isDue(connection: BankConnection, trigger: SyncTrigger, online: Boolean): Boolean {
        if (!online && now() < connection.blockedUntilMillis) return false
        val sinceLast = now() - connection.lastAttemptMillis
        return when (trigger) {
            SyncTrigger.MANUAL -> true
            SyncTrigger.APP_OPENED -> sinceLast >= if (online) ONLINE_GAP_MILLIS else BACKGROUND_GAP_MILLIS
            SyncTrigger.BACKGROUND -> sinceLast >= BACKGROUND_GAP_MILLIS
        } || sinceLast < 0L
    }

    /** Remembers why a request failed, so that the user sees it and the bank isn't asked over and over again. */
    private suspend fun <T> guarded(connection: BankConnection, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        val api = e as? EnableBankingException
        store.updateConnection(connection.sessionId) {
            it.copy(
                needsRenewal = it.needsRenewal || api?.isConsentGone == true,
                blockedUntilMillis = if (api?.isRateLimit == true) now() + BACKGROUND_GAP_MILLIS else it.blockedUntilMillis,
                lastError = germanMessage(e, connection.bankName)
            )
        }
        if (api != null) {
            AppErrorLogger.logError("Bankverbindung (${connection.bankName})", "${api.errorCode} ${api.message}".trim(), details = "HTTP ${api.httpStatus}")
        }
        throw e
    }

    private fun find(identificationHash: String): Pair<BankConnection, LinkedAccount>? =
        store.load().connections.firstNotNullOfOrNull { c ->
            c.accounts.firstOrNull { it.identificationHash == identificationHash }?.let { c to it }
        }

    companion object {
        private val syncLock = Mutex()
        private const val HISTORY_DAYS = 89
        private const val OVERLAP_DAYS = 7
        private const val DAY_SECONDS = 24L * 60 * 60
        private const val MAX_CONSENT_SECONDS = 180 * DAY_SECONDS
        private const val DEFAULT_CONSENT_SECONDS = 90 * DAY_SECONDS
        private const val ONLINE_GAP_MILLIS = 15L * 60 * 1000

        /** Banks allow four requests a day while the user isn't present. */
        const val BACKGROUND_GAP_MILLIS = 6L * 60 * 60 * 1000

        fun defaultClient(state: BankState): EnableBankingClient = EnableBankingClient(
            applicationId = state.applicationId,
            privateKey = EnableBankingKey.parse(state.privateKeyPem)
                ?: throw IllegalStateException("Enable Banking ist noch nicht eingerichtet.")
        )

        /** Makes [cents] the real balance of the app account [accountId] (see AccountBalanceCalculations.countsAfterAnchor). */
        suspend fun adoptBalance(
            repository: FinanceRepository,
            accountId: Long,
            cents: Long,
            dateKey: Int,
            takenAtMillis: Long,
            source: String
        ) {
            val accounts = repository.getAccountsOnce()
            val account = accounts.firstOrNull { it.id == accountId } ?: return
            val updated = account.copy(
                balanceAnchorCents = cents,
                balanceAnchorDateKey = dateKey,
                balanceAnchorMillis = takenAtMillis,
                balanceAnchorSource = source
            )
            val openFundingCents =
                AccountBalanceCalculations.openFundingAtNewBalance(updated, accounts, repository.getAllTransactionsOnce())
            repository.upsertAccount(updated.copy(openFundingCents = openFundingCents))
        }

        fun isCallback(url: String, redirectUrl: String): Boolean = url.trim().startsWith("$redirectUrl?")

        /** The day of the latest CSV import is fetched again: the export may have been made in the middle of the day. */
        internal fun firstStartDate(existing: List<TransactionEntity>, accountId: Long, today: Int): Int =
            existing
                .filter { it.accountId == accountId && !it.isAutoGeneratedFixed && !it.externalHash.isNullOrBlank() && it.dateKey <= today }
                .maxOfOrNull { it.dateKey }
                ?.let { maxOf(it, minusDays(today, HISTORY_DAYS)) }
                ?: minusDays(today, HISTORY_DAYS)

        internal fun minusDays(dateKey: Int, days: Int): Int {
            val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            calendar.clear()
            calendar.set(dateKey / 10000, dateKey / 100 % 100 - 1, dateKey % 100)
            calendar.add(Calendar.DAY_OF_MONTH, -days)
            return keyOf(calendar)
        }

        private fun dateKeyOf(millis: Long): Int =
            keyOf(Calendar.getInstance(TimeZone.getTimeZone("Europe/Berlin")).apply { timeInMillis = millis })

        private fun keyOf(c: Calendar): Int =
            c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH)

        private fun isoDate(dateKey: Int): String =
            "%04d-%02d-%02d".format(java.util.Locale.US, dateKey / 10000, dateKey / 100 % 100, dateKey % 100)

        fun germanMessage(e: Throwable, bankName: String = "Enable Banking"): String = when {
            e is EnableBankingException && e.isConsentGone -> "Die Freigabe für $bankName ist abgelaufen. Bitte in den Einstellungen erneuern."
            e is EnableBankingException && e.isRateLimit -> "$bankName erlaubt heute keine weiteren Abrufe ohne dich, nächster Versuch in 6 Stunden."
            e is EnableBankingException && e.errorCode == "REDIRECT_URI_NOT_ALLOWED" -> "Die Redirect-URL fehlt im Control Panel von Enable Banking."
            e is EnableBankingException && e.httpStatus == 0 -> e.message.orEmpty()
            e is EnableBankingException && (e.httpStatus == 401 || e.httpStatus == 403) ->
                "Enable Banking lehnt den Zugang ab (${e.errorCode.ifBlank { e.httpStatus.toString() }}). Prüfe Application ID, Schlüsseldatei und ob die Anwendung aktiv ist."
            e is EnableBankingException -> "$bankName: ${e.message} (${e.errorCode.ifBlank { e.httpStatus.toString() }})"
            e is java.io.IOException -> "Keine Verbindung zu Enable Banking."
            else -> e.message ?: "Unbekannter Fehler"
        }
    }
}
