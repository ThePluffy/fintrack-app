package com.example.bank

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A bank that can be connected. Enable Banking identifies it by name and country. */
data class BankInfo(
    val name: String,
    val country: String,
    val maxConsentSeconds: Long,
    val requiredPsuHeaders: List<String>
)

data class ApiAccount(
    val uid: String,
    /** Stays the same when the consent is renewed, [uid] doesn't. */
    val identificationHash: String,
    val label: String,
    val currency: String
)

data class ApiSession(val sessionId: String, val accounts: List<ApiAccount>)

data class ApiTransaction(
    val entryReference: String,
    /** ISO date (yyyy-MM-dd). */
    val date: String,
    /** Negative = money left the account. */
    val signedCents: Long,
    val currency: String,
    val counterparty: String,
    val purpose: String,
    val typeLabel: String
)

/** Balance of an account as the bank reports it. */
data class ApiBalance(
    val signedCents: Long,
    val currency: String,
    /** CLBD, ITBD, XPCD, ITAV … */
    val type: String,
    /** ISO date (yyyy-MM-dd) the balance refers to, blank if the bank sends none. */
    val referenceDate: String
)

data class ApiApplication(val name: String, val active: Boolean, val redirectUrls: List<String>)

class EnableBankingException(
    val httpStatus: Int,
    /** Error code of the API, e.g. EXPIRED_SESSION – blank if the server sent none. */
    val errorCode: String,
    message: String
) : IOException(message) {
    val isConsentGone: Boolean
        get() = errorCode in setOf(
            "EXPIRED_SESSION", "REVOKED_SESSION", "CLOSED_SESSION", "SESSION_DOES_NOT_EXIST", "ACCOUNT_DOES_NOT_EXIST"
        )
    val isRateLimit: Boolean get() = errorCode == "ASPSP_RATE_LIMIT_EXCEEDED" || httpStatus == 429
    val isPsuHeaderProblem: Boolean get() = errorCode.startsWith("PSU_HEADER")
}

class HttpResult(val status: Int, val body: String)

fun interface HttpTransport {
    fun execute(method: String, url: String, headers: Map<String, String>, body: String?): HttpResult
}

object UrlConnectionTransport : HttpTransport {
    override fun execute(method: String, url: String, headers: Map<String, String>, body: String?): HttpResult {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000 // banks answer slowly
            connection.instanceFollowRedirects = false
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            return HttpResult(status, stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }
}

object EnableBankingKey {
    /** Reads the private key file (.pem) the Control Panel creates. Returns null if it isn't such a key. */
    fun parse(pem: String): PrivateKey? = runCatching {
        val begin = "-----BEGIN PRIVATE KEY-----"
        val end = "-----END PRIVATE KEY-----"
        require(pem.contains(begin) && pem.contains(end))
        val base64 = pem.substringAfter(begin).substringBefore(end).filterNot { it.isWhitespace() }
        KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(base64, Base64.DEFAULT)))
    }.getOrNull()
}

/** Minimal client for the account information API of Enable Banking (https://enablebanking.com/docs/api/reference/). */
class EnableBankingClient(
    private val applicationId: String,
    private val privateKey: PrivateKey,
    private val transport: HttpTransport = UrlConnectionTransport,
    private val now: () -> Long = System::currentTimeMillis
) {
    fun application(): ApiApplication {
        val json = JSONObject(call("GET", "/application"))
        return ApiApplication(
            name = json.optString("name"),
            active = json.optBoolean("active"),
            redirectUrls = json.optJSONArray("redirect_urls").strings()
        )
    }

    fun banks(country: String): List<BankInfo> =
        JSONObject(call("GET", "/aspsps?country=${enc(country)}&service=AIS")).optJSONArray("aspsps").objects()
            .filter { bank -> bank.optJSONArray("psu_types").strings().let { it.isEmpty() || "personal" in it } }
            .map {
                BankInfo(
                    name = it.getString("name"),
                    country = it.getString("country"),
                    maxConsentSeconds = it.optLong("maximum_consent_validity", 0L),
                    requiredPsuHeaders = it.optJSONArray("required_psu_headers").strings()
                )
            }

    /** Starts the consent. Returns the URL the user has to open in the browser. */
    fun startAuthorization(bank: BankInfo, redirectUrl: String, state: String, validUntilMillis: Long): String {
        val body = JSONObject()
            .put("access", JSONObject().put("valid_until", rfc3339(validUntilMillis)))
            .put("aspsp", JSONObject().put("name", bank.name).put("country", bank.country))
            .put("state", state)
            .put("redirect_url", redirectUrl)
            .put("psu_type", "personal")
            .put("language", "de")
        val url = JSONObject(call("POST", "/auth", body = body.toString())).getString("url")
        if (!url.startsWith("https://")) throw EnableBankingException(200, "", "Unerwartete Anmelde-Adresse")
        return url
    }

    fun createSession(code: String): ApiSession {
        val json = JSONObject(call("POST", "/sessions", body = JSONObject().put("code", code).toString()))
        val accounts = json.optJSONArray("accounts").objects().mapNotNull { acc ->
            val uid = acc.text("uid")
            if (uid.isBlank()) return@mapNotNull null
            val iban = acc.optJSONObject("account_id")?.text("iban").orEmpty()
            val name = listOf(acc.text("product"), acc.text("details"), acc.text("name")).firstOrNull { it.isNotBlank() } ?: "Konto"
            ApiAccount(
                uid = uid,
                identificationHash = acc.text("identification_hash").ifBlank { uid },
                // Only the last digits: enough to recognise the account
                label = if (iban.length >= 4) "$name ·${iban.takeLast(4)}" else name,
                currency = acc.text("currency")
            )
        }
        return ApiSession(json.getString("session_id"), accounts)
    }

    fun deleteSession(sessionId: String) {
        call("DELETE", "/sessions/${enc(sessionId)}")
    }

    /** All booked transactions since [dateFrom] (ISO date). Never returns a partial list: either complete or an exception. */
    fun bookedTransactions(
        accountUid: String,
        dateFrom: String,
        psuHeaders: Map<String, String>,
        /** Called for each booking that can't be read (e.g. without amount); it is skipped instead of failing all. */
        onUnreadable: () -> Unit = {}
    ): List<ApiTransaction> {
        val result = mutableListOf<ApiTransaction>()
        val usedKeys = mutableSetOf<String>()
        var continuationKey: String? = null
        do {
            val path = "/accounts/${enc(accountUid)}/transactions?date_from=${enc(dateFrom)}" +
                continuationKey?.let { "&continuation_key=${enc(it)}" }.orEmpty()
            val json = JSONObject(call("GET", path, headers = psuHeaders))
            json.optJSONArray("transactions").objects().mapNotNullTo(result) { tx ->
                runCatching { parseTransaction(tx) }.getOrElse { onUnreadable(); null }
            }
            continuationKey = json.text("continuation_key").takeIf { it.isNotBlank() }
            if (continuationKey != null && (!usedKeys.add(continuationKey) || usedKeys.size > MAX_PAGES)) {
                throw EnableBankingException(200, "", "Die Bank liefert die Buchungen unvollständig")
            }
        } while (continuationKey != null)
        return result
    }

    /**
     * The booked balance of an account, or null if the bank reports none. Booked balances fit the app best:
     * it imports booked transactions only, an "available" balance can include pending payments and a credit line.
     * Only if the bank reports no booked balance another one is taken (PayPal).
     */
    fun bookedBalance(accountUid: String, psuHeaders: Map<String, String>): ApiBalance? {
        val json = JSONObject(call("GET", "/accounts/${enc(accountUid)}/balances", headers = psuHeaders))
        val balances = json.optJSONArray("balances").objects().mapNotNull { b ->
            val amount = b.optJSONObject("balance_amount") ?: return@mapNotNull null
            val value = runCatching { BigDecimal(amount.getString("amount").trim()) }.getOrNull() ?: return@mapNotNull null
            val cents = value.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).toLong()
            ApiBalance(
                // Some banks send the amount unsigned plus an indicator, like for transactions
                signedCents = if (b.text("credit_debit_indicator") == "DBIT" && cents > 0) -cents else cents,
                currency = amount.optString("currency"),
                type = b.text("balance_type").uppercase(Locale.US),
                referenceDate = b.text("reference_date").take(10)
            )
        }
        return BOOKED_BALANCE_TYPES.firstNotNullOfOrNull { type -> balances.firstOrNull { it.type == type } }
            // Some providers (PayPal) only report other types; without a credit line the available balance is the balance
            ?: FALLBACK_BALANCE_TYPES.firstNotNullOfOrNull { type -> balances.firstOrNull { it.type == type } }
            ?: balances.firstOrNull()
    }

    private fun parseTransaction(json: JSONObject): ApiTransaction? {
        // Pending bookings change their reference (and sometimes the amount) – they'd be counted twice later
        if (json.text("status").let { it.isNotBlank() && it != "BOOK" }) return null
        val date = listOf("booking_date", "transaction_date", "value_date").map { json.text(it) }.firstOrNull { it.isNotBlank() }
            ?: return null
        val amount = json.getJSONObject("transaction_amount")
        // A decimal comma ("12,50") from some banks is read like a point
        val amountText = amount.getString("amount").trim().let { if (',' in it && '.' !in it) it.replace(',', '.') else it }
        val cents = BigDecimal(amountText).movePointRight(2).abs().setScale(0, java.math.RoundingMode.HALF_UP).toLong()
        val isDebit = when (json.text("credit_debit_indicator")) {
            "DBIT" -> true
            "CRDT" -> false
            else -> amount.getString("amount").trim().startsWith("-")
        }
        val party = json.optJSONObject(if (isDebit) "creditor" else "debtor")
        val code = json.optJSONObject("bank_transaction_code")
        return ApiTransaction(
            entryReference = json.text("entry_reference").trim(),
            date = date.take(10),
            signedCents = if (isDebit) -cents else cents,
            currency = amount.optString("currency"),
            counterparty = party?.text("name").orEmpty().trim(),
            purpose = json.optJSONArray("remittance_information").strings().joinToString(" ").trim().ifBlank { json.text("note").trim() },
            typeLabel = code?.text("description").orEmpty().trim()
        )
    }

    private fun call(method: String, path: String, headers: Map<String, String> = emptyMap(), body: String? = null): String {
        val result = transport.execute(
            method,
            BASE_URL + path,
            headers + mapOf(
                "Authorization" to "Bearer ${createJwt()}",
                "Accept" to "application/json",
                "User-Agent" to USER_AGENT
            ),
            body
        )
        if (result.status in 200..299) return result.body.ifBlank { "{}" }
        val json = runCatching { JSONObject(result.body) }.getOrNull()
        // "detail" is left out on purpose: it can contain account data and ends up in the error log
        throw EnableBankingException(
            httpStatus = result.status,
            errorCode = json?.text("error").orEmpty(),
            message = json?.text("message").orEmpty().ifBlank { "HTTP ${result.status}" }
        )
    }

    internal fun createJwt(): String {
        val iat = now() / 1000
        val header = JSONObject().put("typ", "JWT").put("alg", "RS256").put("kid", applicationId)
        val payload = JSONObject()
            .put("iss", "enablebanking.com")
            .put("aud", "api.enablebanking.com")
            .put("iat", iat)
            .put("exp", iat + 600)
        val unsigned = "${base64Url(header.toString().toByteArray())}.${base64Url(payload.toString().toByteArray())}"
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(unsigned.toByteArray())
            sign()
        }
        return "$unsigned.${base64Url(signature)}"
    }

    companion object {
        const val BASE_URL = "https://api.enablebanking.com"
        const val USER_AGENT = "FinTrack/1.0 (Android)"
        private const val MAX_PAGES = 200

        /** Booked balances in order of preference: closing booked, interim booked, expected. */
        val BOOKED_BALANCE_TYPES = listOf("CLBD", "ITBD", "XPCD")
        private val FALLBACK_BALANCE_TYPES = listOf("CLAV", "ITAV", "OPBD", "OTHR")

        private fun base64Url(bytes: ByteArray): String =
            Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        internal fun rfc3339(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date(millis)) + "+00:00"
    }
}

/** optString returns the text "null" for JSON null. */
internal fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

internal fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).filterNot { isNull(it) }.map { optString(it) }
