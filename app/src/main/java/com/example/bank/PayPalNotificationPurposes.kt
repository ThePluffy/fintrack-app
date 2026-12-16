package com.example.bank

import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.repository.FinanceRepository
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

/**
 * A push notification of the PayPal app, kept as received. The wording is PayPal's and changes without notice, so it
 * is read again at every matching: a better [PayPalNotificationParser] also helps notifications already stored.
 */
data class PayPalNotification(
    val identity: String,
    val title: String,
    val text: String,
    val subText: String,
    val postTimeMillis: Long,
    /** The booking this notification belongs to, null until the bank connection or a CSV file delivered it. */
    val transactionId: Long? = null,
    /** The purpose was added to that booking once; if the user removes it there, it stays removed. */
    val isPurposeWritten: Boolean = false
)

object PayPalNotificationParser {

    /** @param isIncoming null when the wording doesn't tell the direction. */
    data class Parsed(val amountCents: Long, val isIncoming: Boolean?, val dateKey: Int, val purpose: String, val nameText: String)

    private const val MAX_PURPOSE_LENGTH = 140

    /** Requests, failed payments and security messages are no payment. */
    private val ignoredRegex = Regex(
        """(?i)\bfordert\b|angefordert|anforderung|money request|payment request|\brequest(?:s|ed)\b|abgelehnt|fehlgeschlagen|""" +
            """nicht erfolgreich|konnte nicht|declined|failed|sicherheitscode|bestätigungscode|einmalcode|security code|""" +
            """verification code|\bcode\s*:?\s*\d{4,}|\beinloggen\b|\blogin\b|anmeldung"""
    )

    /** "Max hat deine 5 € erhalten": the other person received the money. */
    private val receivedByOtherRegex = Regex("""(?i)\bhat\s+(?:deine|ihre|die)\b.*\b(?:erhalten|angenommen)\b""")
    private val incomingRegex = Regex(
        """(?i)\b(?:hat|haben)\s+(?:dir|ihnen)\b|erhalten|empfangen|eingegangen|gutgeschrieben|erstattet|erstattung|""" +
            """\breceived\b|\b(?:sent|paid)\s+you\b|\brefund"""
    )
    private val outgoingRegex = Regex(
        """(?i)gezahlt|bezahlt|gesendet|geschickt|überwiesen|abgebucht|zahlung an\b|\byou(?:'ve)?\s+(?:paid|sent)\b|payment to\b"""
    )

    private val labelledRegex = Regex("""(?i)\b(?:mitteilung|nachricht|notiz|verwendungszweck|betreff|note|message)\s*:\s*(\S.*)""")
    private val quotedRegex = Regex("""[„“”"«»]\s*([^„“”"«»\n]+?)\s*[“”"«»]""")
    private val forRegex = Regex(
        """(?i)(?:€|\bEUR\b).*?\s(?:für|for)\s+(.+?)(?:\s+(?:gesendet|geschickt|gezahlt|bezahlt|erhalten|überwiesen))?[.!]?\s*$"""
    )

    /** "für …" that says nothing about the payment itself. */
    private val genericForRegex = Regex(
        """(?i)^(?:(?:deine[nr]?|ihre[nr]?|your)\s+)?(?:einkauf|bestellung|zahlung|waren und dienstleistungen|freunde und familie|""" +
            """purchase|order|payment|goods and services|friends and family)\b.*"""
    )
    private val boilerplateRegex = Regex(
        """(?i)paypal|guthaben|\btipp\w*|\böffne\w*|\bdetails\b|\bapp\b|\btap\b|\bview\b|\bbalance\b|transaktion|""" +
            """\bkonto\b|verfügbar|available|\b(?:das|dein|ihr|your|the)\s+(?:geld|money)\b|\banzeigen\b|\bansehen\b|\bansicht\b"""
    )
    private val sentenceEndRegex = Regex("""(?<=[.!?])\s+""")
    private val quoteChars = charArrayOf('„', '“', '”', '"', '«', '»')

    /** Null for everything that names no euro amount or is no payment (requests, codes, declined payments). */
    fun parse(notification: PayPalNotification): Parsed? {
        val title = clean(notification.title)
        val text = clean(notification.text)
        val subText = clean(notification.subText)
        val full = listOf(title, text, subText).filter { it.isNotEmpty() }.joinToString("\n")
        // The note is free text of a person: it must be out of the way before amount and wording are read
        val purpose = purposeCandidates(title, text)
            .map { it to tidy(it) }
            .firstOrNull { (raw, tidied) -> tidied.isNotEmpty() && amountOf(full.replaceLast(raw)) != null }
        val rest = if (purpose == null) full else full.replaceLast(purpose.first)
        if (ignoredRegex.containsMatchIn(rest)) return null
        val amount = amountOf(rest) ?: return null
        val calendar = Calendar.getInstance(DateUtils.berlinTimeZone, Locale.GERMANY).apply { timeInMillis = notification.postTimeMillis }
        return Parsed(
            amountCents = amount,
            isIncoming = when {
                receivedByOtherRegex.containsMatchIn(rest) -> false
                incomingRegex.containsMatchIn(rest) -> true
                outgoingRegex.containsMatchIn(rest) -> false
                else -> null
            },
            dateKey = DateUtils.makeDateKey(
                DateUtils.formatYearMonthKey(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1),
                calendar.get(Calendar.DAY_OF_MONTH)
            ),
            purpose = purpose?.second.orEmpty(),
            nameText = rest
        )
    }

    /** Where the note can be, most reliable first: "Nachricht: …", in quotes, "für …", a sentence of its own. */
    private fun purposeCandidates(title: String, text: String): Sequence<String> = sequence {
        val lines = text.split('\n')
        lines.forEach { line -> labelledRegex.find(line)?.let { yield(it.groupValues[1]) } }
        (lines + title).forEach { line -> quotedRegex.find(line)?.let { yield(it.groupValues[1]) } }
        (lines + title).flatMap { it.split(sentenceEndRegex) }.forEach { sentence ->
            forRegex.find(sentence)?.groupValues?.get(1)
                ?.takeIf { !genericForRegex.matches(it) && !boilerplateRegex.containsMatchIn(it) }
                ?.let { yield(it) }
        }
        // What follows the sentence with the amount and isn't one of PayPal's own phrases
        val sentences = lines.flatMap { it.split(sentenceEndRegex) }
        val amountIndex = sentences.indexOfFirst { amountOf(it) != null }
        if (amountIndex >= 0 || amountOf(title) != null) {
            sentences.drop(amountIndex + 1)
                .firstOrNull { it.isNotBlank() && !boilerplateRegex.containsMatchIn(it) && amountOf(it) == null }
                ?.let { yield(it) }
        }
    }

    private fun amountOf(text: String): Long? =
        BankNotificationParser.euroAmountRegex.find(text)?.value
            ?.let { CurrencyUtils.parseEuroInputToCents(it.replace('−', '-').replace("-", "").replace("+", "")) }
            ?.let { abs(it) }
            ?.takeIf { it > 0L }

    /** PayPal writes non-breaking spaces into amounts; line breaks stay, they separate the note. */
    private fun clean(text: String): String =
        text.replace(' ', ' ').replace(' ', ' ').lines()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

    /** An emoji alone is a valid note, punctuation alone is not. */
    private fun tidy(purpose: String): String =
        // " · " separates the parts of a booking's purpose
        purpose.trim().trim(*quoteChars).replace(" · ", " ").trim()
            .take(MAX_PURPOSE_LENGTH).trim()
            .takeIf { p -> p.any { it.isLetterOrDigit() || it.isSurrogate() || Character.getType(it) == Character.OTHER_SYMBOL.toInt() } }
            .orEmpty()

    private fun String.replaceLast(part: String): String {
        val index = lastIndexOf(part)
        return if (index < 0) this else replaceRange(index, index + part.length, " ")
    }
}

/**
 * Adds the note of a PayPal payment ("Pizza") to its booking. The bank connection delivers PayPal bookings with nothing
 * but the name, only the push notification of the PayPal app carries the note. Notifications never create a booking:
 * the payment comes with the PayPal account itself and often again as a debit of the bank.
 */
class PayPalNotificationPurposes(
    private val repository: FinanceRepository,
    private val preferences: UserPreferencesRepository
) {

    /** Keeps a notification of the PayPal app if it tells about a payment, then completes the bookings already there. */
    suspend fun receive(notification: PayPalNotification): Int {
        if (PayPalNotificationParser.parse(notification) == null) return 0
        lock.withLock {
            val stored = decode(preferences.getPayPalNotifications())
            // The same notification posted again (also when the service reconnects) keeps its booking
            val previous = stored.firstOrNull { it.identity == notification.identity }
            val updated = previous?.copy(title = notification.title, text = notification.text, subText = notification.subText)
                ?: notification
            val oldest = maxOf(notification.postTimeMillis, stored.maxOfOrNull { it.postTimeMillis } ?: 0L) - MAX_AGE_MILLIS
            val kept = (stored.filter { it.identity != notification.identity } + updated)
                .filter { it.postTimeMillis >= oldest }
                .sortedBy { it.postTimeMillis }
                .takeLast(MAX_STORED)
            preferences.setPayPalNotifications(encode(kept))
        }
        return apply()
    }

    /** Looks for the bookings of stored notifications, called after every import. Returns how many got a purpose. */
    suspend fun apply(): Int = lock.withLock {
        val settings = preferences.getSettingsOnce()
        if (!settings.liveCaptureEnabled) return@withLock 0
        val accountId = settings.liveCaptureBankAccounts[LiveCaptureBanks.PAYPAL_ID] ?: return@withLock 0
        val stored = decode(preferences.getPayPalNotifications())
        if (stored.isEmpty()) return@withLock 0
        var written = 0
        val result = repository.atomically {
            val bookings = repository.getAllTransactionsOnce().filter { it.accountId == accountId && !it.isAutoGeneratedFixed }
            val matched = match(stored, bookings)
            val byId = bookings.associateBy { it.id }
            matched.map { notification ->
                val booking = notification.transactionId?.let { byId[it] }
                val purpose = PayPalNotificationParser.parse(notification)?.purpose.orEmpty()
                if (booking == null || notification.isPurposeWritten || purpose.isEmpty()) return@map notification
                if (!containsWords("${booking.merchantName} ${booking.rawPurpose}", purpose)) {
                    repository.upsertTransaction(
                        booking.copy(rawPurpose = listOf(booking.rawPurpose.trim(), purpose).filter { it.isNotEmpty() }.joinToString(" · "))
                    )
                    written++
                }
                notification.copy(isPurposeWritten = true)
            }
        }
        if (result != stored) preferences.setPayPalNotifications(encode(result))
        written
    }

    companion object {
        private val lock = Mutex()
        private const val MAX_STORED = 100
        private const val MAX_AGE_MILLIS = 60L * 24 * 60 * 60 * 1000

        /** A booking stored before the push can't be the payment the push tells about. */
        private const val CLOCK_TOLERANCE_MILLIS = 5L * 60 * 1000

        /** Days from the push to the booking date; one day back for a booking date in another time zone. */
        private val BOOKING_DAYS = -1..3

        private val tokenRegex = Regex("""[\p{L}\p{N}]{3,}""")
        private val nameStopWords = setOf(
            "gmbh", "und", "the", "paypal", "eur", "hat", "dir", "ihnen", "für", "von", "com", "www", "zahlung", "buchung", "ohne", "händler"
        )

        /**
         * Gives every notification without a booking the one with the same amount, direction and name. Notifications
         * without a note take their booking too, so that a second equal payment doesn't get the wrong note.
         */
        internal fun match(notifications: List<PayPalNotification>, bookings: List<TransactionEntity>): List<PayPalNotification> {
            val ids = bookings.mapTo(HashSet()) { it.id }
            // A deleted booking (undone import) frees its notification for the next import
            val current = notifications.map {
                if (it.transactionId != null && it.transactionId !in ids) it.copy(transactionId = null, isPurposeWritten = false) else it
            }
            val taken = current.mapNotNullTo(HashSet()) { it.transactionId }
            return current.sortedBy { it.postTimeMillis }.map { notification ->
                if (notification.transactionId != null) return@map notification
                val parsed = PayPalNotificationParser.parse(notification) ?: return@map notification
                val notificationNames = tokens(parsed.nameText)
                val booking = bookings
                    .filter { tx ->
                        tx.id !in taken &&
                            tx.amountCents == parsed.amountCents &&
                            (parsed.isIncoming == null || parsed.isIncoming == isIncoming(tx)) &&
                            DateUtils.daysBetweenDateKeys(parsed.dateKey, tx.dateKey) in BOOKING_DAYS &&
                            tx.createdAt >= notification.postTimeMillis - CLOCK_TOLERANCE_MILLIS
                    }
                    .map { tx -> tx to tokens("${tx.merchantName} ${tx.rawPurpose.substringBefore(" · ")}").count { it in notificationNames } }
                    // Without a common name it could be any payment of that amount: no purpose is better than a wrong one
                    .filter { it.second > 0 }
                    .minWithOrNull(
                        compareByDescending<Pair<TransactionEntity, Int>> { it.second }
                            .thenBy { it.first.isHidden }
                            .thenBy { abs(DateUtils.daysBetweenDateKeys(parsed.dateKey, it.first.dateKey)) }
                            .thenBy { it.first.id }
                    )
                    ?.first ?: return@map notification
                taken.add(booking.id)
                notification.copy(transactionId = booking.id)
            }
        }

        /** Whole words only: "Eis" is not part of "Beispiel". */
        private fun containsWords(text: String, words: String): Boolean =
            Regex("""(?<![\p{L}\p{N}])${Regex.escape(words)}(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE).containsMatchIn(text)

        private fun tokens(text: String): Set<String> =
            tokenRegex.findAll(text.lowercase(Locale.GERMANY)).map { it.value }.filterTo(HashSet()) { it !in nameStopWords }

        private fun isIncoming(tx: TransactionEntity): Boolean = when (tx.type) {
            TransactionType.EXPENSE -> false
            TransactionType.TRANSFER -> tx.transferAccountId == null
            else -> true
        }

        internal fun encode(notifications: List<PayPalNotification>): String = JSONArray().apply {
            notifications.forEach { n ->
                put(
                    JSONObject()
                        .put("key", n.identity).put("title", n.title).put("text", n.text).put("sub", n.subText)
                        .put("time", n.postTimeMillis).put("tx", n.transactionId ?: 0L).put("written", n.isPurposeWritten)
                )
            }
        }.toString()

        internal fun decode(raw: String): List<PayPalNotification> = runCatching {
            val array = JSONArray(raw.ifBlank { "[]" })
            (0 until array.length()).map { array.getJSONObject(it) }.map { o ->
                PayPalNotification(
                    identity = o.getString("key"),
                    title = o.optString("title"),
                    text = o.optString("text"),
                    subText = o.optString("sub"),
                    postTimeMillis = o.getLong("time"),
                    transactionId = o.optLong("tx").takeIf { it > 0L },
                    isPurposeWritten = o.optBoolean("written")
                )
            }
        }.getOrDefault(emptyList())
    }
}
