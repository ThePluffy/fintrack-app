package com.example.bank

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.example.system.AppErrorLogger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class LinkedAccount(
    val uid: String,
    val identificationHash: String,
    val label: String,
    val currency: String,
    /** Account of the app the bookings go to, null = not used. */
    val localAccountId: Long? = null,
    /** The first import is checked by the user, everything after that is booked automatically. */
    val firstImportDone: Boolean = false,
    /** Bookings before this date (yyyyMMdd) are never fetched: they were imported by CSV. */
    val startDateKey: Int = 0,
    val lastSuccessMillis: Long = 0L,
    /** key -> date of everything already offered. Bookings the user deselected or deleted must not come back. */
    val seen: Map<String, Int> = emptyMap(),
    /** Last booked balance the bank reported, null = none yet. */
    val balanceCents: Long? = null,
    /** Day (yyyyMMdd) that balance refers to. */
    val balanceDateKey: Int = 0,
    /** When the balance was fetched: bookings stored before are part of it. */
    val balanceFetchedMillis: Long = 0L
)

data class BankConnection(
    val bankName: String,
    val country: String,
    val sessionId: String,
    val validUntilMillis: Long,
    val requiredPsuHeaders: List<String>,
    val maxConsentSeconds: Long,
    val accounts: List<LinkedAccount>,
    val needsRenewal: Boolean = false,
    val lastAttemptMillis: Long = 0L,
    /** No requests before this time (the bank's daily limit was reached). */
    val blockedUntilMillis: Long = 0L,
    val lastError: String = ""
) {
    val bank: BankInfo get() = BankInfo(bankName, country, maxConsentSeconds, requiredPsuHeaders)

    fun isExpired(now: Long): Boolean = needsRenewal || validUntilMillis <= now
}

data class PendingAuthorization(val state: String, val bank: BankInfo, val validUntilMillis: Long)

data class BankState(
    val applicationId: String = "",
    val privateKeyPem: String = "",
    val connections: List<BankConnection> = emptyList(),
    val pending: PendingAuthorization? = null
) {
    val isConfigured: Boolean get() = applicationId.isNotBlank() && privateKeyPem.isNotBlank()

    /** Never expose the key, e.g. in logs. */
    override fun toString(): String = "BankState(configured=$isConfigured, connections=${connections.size})"
}

interface SecretBox {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(encrypted: ByteArray): ByteArray
}

/** AES key inside the Android Keystore: it can't be read out, not even with access to the app's files. */
class AndroidKeystoreBox(private val alias: String) : SecretBox {
    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (keyStore.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build()
            )
            generateKey()
        }
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(encrypted: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, encrypted, 0, IV_LENGTH))
        return cipher.doFinal(encrypted, IV_LENGTH, encrypted.size - IV_LENGTH)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12

        /** Keystore aliases of the app: the Gemini key and the Enable Banking access data. */
        val APP_ALIASES = listOf("gemini_api_key", "enable_banking_store")

        /** Deletes the Keystore keys of the app ("App komplett zurücksetzen"); a new one is made on next use. */
        fun deleteAppKeys() {
            runCatching {
                val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                APP_ALIASES.forEach { alias -> if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias) }
            }
        }
    }
}

/** Keystore key of the Enable Banking access data. */
object KeystoreSecretBox : SecretBox by AndroidKeystoreBox("enable_banking_store")

/** Encrypted file with the access data. It is in no backup (neither Google nor JSON export). */
class BankStore(private val file: File, private val box: SecretBox = KeystoreSecretBox) {

    constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "bank_connections.bin"))

    fun load(): BankState = synchronized(lock) {
        try {
            read()
        } catch (e: Exception) {
            AppErrorLogger.logError("Bankverbindung", "Gespeicherte Bankverbindung ist nicht lesbar, bitte neu einrichten.", e)
            BankState()
        }
    }

    private val tmpFile: File get() = File(file.parentFile, "${file.name}.new")
    private val bakFile: File get() = File(file.parentFile, "${file.name}.bak")

    private fun read(): BankState {
        if (!file.exists() && bakFile.exists()) {
            bakFile.renameTo(file)
        }
        return if (!file.exists()) {
            BankState()
        } else {
            fromJson(JSONObject(box.decrypt(file.readBytes()).toString(Charsets.UTF_8)))
        }
    }

    /** Throws instead of overwriting access data that can't be read at the moment. */
    fun update(change: (BankState) -> BankState): BankState = synchronized(lock) { write(change(read())) }

    fun replace(state: BankState): BankState = synchronized(lock) { write(state) }

    fun clear() = synchronized(lock) {
        file.delete()
        tmpFile.delete()
        bakFile.delete()
    }

    private fun write(updated: BankState): BankState {
        val bytes = box.encrypt(toJson(updated).toString().toByteArray(Charsets.UTF_8))
        file.parentFile?.mkdirs()
        try {
            FileOutputStream(tmpFile).use { out ->
                out.write(bytes)
                runCatching { out.fd.sync() }
            }
            if (!tmpFile.renameTo(file)) {
                // Windows JVM renameTo fails when destination exists; perform safe backup-swap-delete
                bakFile.delete()
                if (file.exists() && !file.renameTo(bakFile)) {
                    throw IOException("Konnte bestehende Bank-Datei nicht sichern.")
                }
                if (!tmpFile.renameTo(file)) {
                    bakFile.renameTo(file)
                    throw IOException("Konnte aktualisierte Bank-Datei nicht schreiben.")
                }
                bakFile.delete()
            }
        } catch (e: Exception) {
            tmpFile.delete()
            throw e
        }
        return updated
    }

    fun updateAccount(identificationHash: String, change: (LinkedAccount) -> LinkedAccount): BankState = update { state ->
        state.copy(connections = state.connections.map { c ->
            c.copy(accounts = c.accounts.map { if (it.identificationHash == identificationHash) change(it) else it })
        })
    }

    fun updateConnection(sessionId: String, change: (BankConnection) -> BankConnection): BankState = update { state ->
        state.copy(connections = state.connections.map { if (it.sessionId == sessionId) change(it) else it })
    }

    private fun bankJson(bank: BankInfo) = JSONObject()
        .put("name", bank.name).put("country", bank.country).put("max", bank.maxConsentSeconds)
        .put("psu", JSONArray(bank.requiredPsuHeaders))

    private fun bankFrom(json: JSONObject) =
        BankInfo(json.text("name"), json.text("country"), json.optLong("max"), json.optJSONArray("psu").strings())

    private fun toJson(state: BankState) = JSONObject()
        .put("app", state.applicationId)
        .put("key", state.privateKeyPem)
        .put("connections", JSONArray(state.connections.map { c ->
            JSONObject()
                .put("bank", bankJson(c.bank))
                .put("session", c.sessionId)
                .put("until", c.validUntilMillis)
                .put("renew", c.needsRenewal)
                .put("attempt", c.lastAttemptMillis)
                .put("blocked", c.blockedUntilMillis)
                .put("error", c.lastError)
                .put("accounts", JSONArray(c.accounts.map { a ->
                    JSONObject()
                        .put("uid", a.uid).put("hash", a.identificationHash).put("label", a.label).put("currency", a.currency)
                        .put("local", a.localAccountId ?: JSONObject.NULL)
                        .put("first", a.firstImportDone).put("start", a.startDateKey).put("success", a.lastSuccessMillis)
                        .put("seen", JSONObject(a.seen))
                        .put("balance", a.balanceCents ?: JSONObject.NULL)
                        .put("balanceDate", a.balanceDateKey)
                        .put("balanceAt", a.balanceFetchedMillis)
                }))
        }))
        .put("pending", state.pending?.let {
            JSONObject().put("state", it.state).put("bank", bankJson(it.bank)).put("until", it.validUntilMillis)
        } ?: JSONObject.NULL)

    private fun fromJson(json: JSONObject) = BankState(
        applicationId = json.text("app"),
        privateKeyPem = json.text("key"),
        connections = json.optJSONArray("connections").objects().map { c ->
            val bank = bankFrom(c.getJSONObject("bank"))
            BankConnection(
                bankName = bank.name,
                country = bank.country,
                sessionId = c.text("session"),
                validUntilMillis = c.optLong("until"),
                requiredPsuHeaders = bank.requiredPsuHeaders,
                maxConsentSeconds = bank.maxConsentSeconds,
                needsRenewal = c.optBoolean("renew"),
                lastAttemptMillis = c.optLong("attempt"),
                blockedUntilMillis = c.optLong("blocked"),
                lastError = c.text("error"),
                accounts = c.optJSONArray("accounts").objects().map { a ->
                    val seen = a.optJSONObject("seen") ?: JSONObject()
                    LinkedAccount(
                        uid = a.text("uid"),
                        identificationHash = a.text("hash"),
                        label = a.text("label"),
                        currency = a.text("currency"),
                        localAccountId = if (a.isNull("local")) null else a.optLong("local"),
                        firstImportDone = a.optBoolean("first"),
                        startDateKey = a.optInt("start"),
                        lastSuccessMillis = a.optLong("success"),
                        seen = seen.keys().asSequence().associateWith { seen.optInt(it) },
                        balanceCents = if (!a.has("balance") || a.isNull("balance")) null else a.optLong("balance"),
                        balanceDateKey = a.optInt("balanceDate"),
                        balanceFetchedMillis = a.optLong("balanceAt")
                    )
                }
            )
        },
        pending = json.optJSONObject("pending")?.let {
            PendingAuthorization(it.text("state"), bankFrom(it.getJSONObject("bank")), it.optLong("until"))
        }
    )

    private companion object {
        val lock = Any()
    }
}
