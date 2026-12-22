package com.example.data.prefs

import android.content.Context
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.bank.AndroidKeystoreBox
import com.example.bank.LiveCaptureBanks
import com.example.bank.SecretBox
import com.example.system.AppErrorLogger
import com.example.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "finanzkompass_prefs")

data class UserSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val budgetAlertsEnabled: Boolean = true,
    val budgetAlertThresholdPercent: Int = 85,
    /** Monthly AI tariff check in the background. Off by default: it sends contracts and the life profile to Google. */
    val tariffCheckEnabled: Boolean = false,
    val contractDeadlineAlertsEnabled: Boolean = true,
    val contractDeadlineLeadDays: Int = 14,
    val financialMonthStartDay: Int = 1,
    val appLockEnabled: Boolean = false,
    val hideWidgetAmountsWhenLocked: Boolean = true,
    val savingsGoalsEnabled: Boolean = true,
    val lastInsuranceCheckMillis: Long = 0L,
    val geminiApiKey: String = "",
    /** Main switch for all AI features (Gemini). Off: the AI buttons are hidden and nothing is sent to Google. */
    val aiFeaturesEnabled: Boolean = true,
    /** AI lookups may use Google Search (category lookup, automatic merchant lookup). */
    val aiWebSearchEnabled: Boolean = true,
    /**
     * Unknown merchants are looked up by the AI (with Google Search) on its own: after a CSV import, the first bank
     * import and for live bookings. Off by default: each lookup sends the merchant name and purpose to Google.
     */
    val autoMerchantLookupEnabled: Boolean = false,
    /** Live capture of bank push notifications (all banks; the key predates the multi-bank support). */
    val liveCaptureEnabled: Boolean = false,
    val tradeRepublicAccountId: Long? = null,
    val tradeRepublicReferenceAccountId: Long? = null,
    /** Target account per bank id of [com.example.bank.LiveCaptureBanks], except Trade Republic (see above). */
    val liveCaptureBankAccounts: Map<String, Long> = emptyMap(),
    val liveCaptureLastSyncMillis: Long = 0L,
    val liveCaptureImportedCount: Int = 0,
    /** Name of the sort mode of the Buchungen tab – kept across app restarts, unlike its filters. */
    val transactionSortMode: String = "DATE_DESC",
    /** Buchungen tab hides bookings marked "Jahresbudget" (annual budget / annual income) – kept across app restarts. */
    val hideAnnualTransactions: Boolean = false,
    /** The first-start setup wizard was finished or skipped (set silently for installs that already have data). */
    val onboardingDone: Boolean = false,
    /** Pairs of bookings the user confirmed as two real ones ("Beide behalten"), see CsvDuplicateDetection.DuplicatePair.key. */
    val keptDuplicatePairs: Set<String> = emptySet()
)

class UserPreferencesRepository(
    private val context: Context,
    private val secretBox: SecretBox = GeminiKeyBox
) {

    /** Last decrypted key, so that every settings update doesn't run the Keystore again. */
    @Volatile
    private var decryptedKeyCache: Pair<String, String>? = null

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val BUDGET_ALERTS_ENABLED = booleanPreferencesKey("budget_alerts_enabled")
        val BUDGET_ALERT_THRESHOLD = intPreferencesKey("budget_alert_threshold")
        val TARIFF_CHECK_ENABLED = booleanPreferencesKey("tariff_check_enabled")
        val CONTRACT_DEADLINE_ALERTS_ENABLED = booleanPreferencesKey("contract_deadline_alerts_enabled")
        val CONTRACT_DEADLINE_LEAD_DAYS = intPreferencesKey("contract_deadline_lead_days")
        val FINANCIAL_MONTH_START_DAY = intPreferencesKey("financial_month_start_day")
        val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")
        val HIDE_WIDGET_AMOUNTS_WHEN_LOCKED = booleanPreferencesKey("hide_widget_amounts_when_locked")
        val SAVINGS_GOALS_ENABLED = booleanPreferencesKey("savings_goals_enabled")
        val LAST_INSURANCE_CHECK_MILLIS = longPreferencesKey("last_insurance_check_millis")
        /** Plain key of older versions; only read for the migration to [GEMINI_API_KEY_ENCRYPTED]. */
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val GEMINI_API_KEY_ENCRYPTED = stringPreferencesKey("gemini_api_key_encrypted")
        val AUTO_MERCHANT_LOOKUP_ENABLED = booleanPreferencesKey("auto_merchant_lookup_enabled")
        val AI_FEATURES_ENABLED = booleanPreferencesKey("ai_features_enabled")
        val AI_WEB_SEARCH_ENABLED = booleanPreferencesKey("ai_web_search_enabled")
        val MERCHANT_NAMES_VERSION = intPreferencesKey("merchant_names_version")
        val LIVE_CAPTURE_REPAIR_VERSION = intPreferencesKey("live_capture_repair_version")
        val DEFAULT_CASH_ACCOUNT_CHECKED = booleanPreferencesKey("default_cash_account_checked")
        val NOTIFIED_BUDGET_ALERTS = stringSetPreferencesKey("notified_budget_alerts")
        val NOTIFIED_CONTRACT_DEADLINES = stringSetPreferencesKey("notified_contract_deadlines")
        val TR_LIVE_SYNC_ENABLED = booleanPreferencesKey("tr_live_sync_enabled")
        val TR_ACCOUNT_ID = longPreferencesKey("tr_account_id")
        val TR_REFERENCE_ACCOUNT_ID = longPreferencesKey("tr_reference_account_id")
        val TR_LAST_SYNC_MILLIS = longPreferencesKey("tr_last_sync_millis")
        val TR_IMPORTED_COUNT = intPreferencesKey("tr_imported_count")
        val TR_RECENT_NOTIFICATION_KEYS = stringPreferencesKey("tr_recent_notification_keys")
        val LIVE_CAPTURE_BANK_ACCOUNTS = stringPreferencesKey("live_capture_bank_accounts")
        val PAYPAL_NOTIFICATIONS = stringPreferencesKey("paypal_notifications")
        val TX_SORT_MODE = stringPreferencesKey("tx_sort_mode")
        val TX_HIDE_ANNUAL = booleanPreferencesKey("tx_hide_annual")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val KEPT_DUPLICATE_PAIRS = stringSetPreferencesKey("kept_duplicate_pairs")
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { prefs ->
        val themeStr = prefs[Keys.THEME_MODE] ?: ThemeMode.SYSTEM.name
        val theme = runCatching { ThemeMode.valueOf(themeStr) }.getOrDefault(ThemeMode.SYSTEM)
        UserSettings(
            themeMode = theme,
            budgetAlertsEnabled = prefs[Keys.BUDGET_ALERTS_ENABLED] ?: true,
            budgetAlertThresholdPercent = (prefs[Keys.BUDGET_ALERT_THRESHOLD] ?: 85).coerceIn(50, 100),
            tariffCheckEnabled = prefs[Keys.TARIFF_CHECK_ENABLED] ?: false,
            contractDeadlineAlertsEnabled = prefs[Keys.CONTRACT_DEADLINE_ALERTS_ENABLED] ?: true,
            contractDeadlineLeadDays = (prefs[Keys.CONTRACT_DEADLINE_LEAD_DAYS] ?: 14).coerceIn(3, 60),
            financialMonthStartDay = (prefs[Keys.FINANCIAL_MONTH_START_DAY] ?: 1).coerceIn(1, 28),
            appLockEnabled = prefs[Keys.APP_LOCK_ENABLED] ?: false,
            hideWidgetAmountsWhenLocked = prefs[Keys.HIDE_WIDGET_AMOUNTS_WHEN_LOCKED] ?: true,
            savingsGoalsEnabled = prefs[Keys.SAVINGS_GOALS_ENABLED] ?: true,
            lastInsuranceCheckMillis = prefs[Keys.LAST_INSURANCE_CHECK_MILLIS] ?: 0L,
            geminiApiKey = readGeminiApiKey(prefs),
            aiFeaturesEnabled = prefs[Keys.AI_FEATURES_ENABLED] ?: true,
            aiWebSearchEnabled = prefs[Keys.AI_WEB_SEARCH_ENABLED] ?: true,
            autoMerchantLookupEnabled = prefs[Keys.AUTO_MERCHANT_LOOKUP_ENABLED] ?: false,
            liveCaptureEnabled = prefs[Keys.TR_LIVE_SYNC_ENABLED] ?: false,
            tradeRepublicAccountId = prefs[Keys.TR_ACCOUNT_ID]?.takeIf { it > 0L },
            tradeRepublicReferenceAccountId = prefs[Keys.TR_REFERENCE_ACCOUNT_ID]?.takeIf { it > 0L },
            liveCaptureBankAccounts = decodeBankAccounts(prefs[Keys.LIVE_CAPTURE_BANK_ACCOUNTS]),
            liveCaptureLastSyncMillis = prefs[Keys.TR_LAST_SYNC_MILLIS] ?: 0L,
            liveCaptureImportedCount = (prefs[Keys.TR_IMPORTED_COUNT] ?: 0).coerceAtLeast(0),
            transactionSortMode = prefs[Keys.TX_SORT_MODE] ?: "DATE_DESC",
            hideAnnualTransactions = prefs[Keys.TX_HIDE_ANNUAL] ?: false,
            onboardingDone = prefs[Keys.ONBOARDING_DONE] ?: false,
            keptDuplicatePairs = prefs[Keys.KEPT_DUPLICATE_PAIRS].orEmpty()
        )
    }

    suspend fun getSettingsOnce(): UserSettings = settingsFlow.first()

    suspend fun setThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setTransactionSortMode(modeName: String) {
        context.dataStore.edit { it[Keys.TX_SORT_MODE] = modeName }
    }

    suspend fun setHideAnnualTransactions(hide: Boolean) {
        context.dataStore.edit { it[Keys.TX_HIDE_ANNUAL] = hide }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.dataStore.edit { it[Keys.ONBOARDING_DONE] = done }
    }

    suspend fun setBudgetAlertsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.BUDGET_ALERTS_ENABLED] = enabled }
    }

    suspend fun setBudgetAlertThreshold(percent: Int) {
        context.dataStore.edit { it[Keys.BUDGET_ALERT_THRESHOLD] = percent.coerceIn(50, 100) }
    }

    suspend fun addKeptDuplicatePairs(keys: Collection<String>) {
        if (keys.isEmpty()) return
        context.dataStore.edit { it[Keys.KEPT_DUPLICATE_PAIRS] = it[Keys.KEPT_DUPLICATE_PAIRS].orEmpty() + keys }
    }

    suspend fun removeKeptDuplicatePairs(keys: Collection<String>) {
        context.dataStore.edit { it[Keys.KEPT_DUPLICATE_PAIRS] = it[Keys.KEPT_DUPLICATE_PAIRS].orEmpty() - keys.toSet() }
    }

    suspend fun setAiFeaturesEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AI_FEATURES_ENABLED] = enabled }
    }

    suspend fun setAiWebSearchEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AI_WEB_SEARCH_ENABLED] = enabled }
    }

    /** Answers of the setup wizard's AI step, stored in one go. */
    suspend fun setAiChoices(aiEnabled: Boolean, webSearchEnabled: Boolean, tariffCheckEnabled: Boolean) {
        context.dataStore.edit {
            it[Keys.AI_FEATURES_ENABLED] = aiEnabled
            it[Keys.AI_WEB_SEARCH_ENABLED] = aiEnabled && webSearchEnabled
            it[Keys.AUTO_MERCHANT_LOOKUP_ENABLED] = aiEnabled && webSearchEnabled
            it[Keys.TARIFF_CHECK_ENABLED] = aiEnabled && tariffCheckEnabled
        }
    }

    suspend fun setTariffCheckEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TARIFF_CHECK_ENABLED] = enabled }
    }

    suspend fun setContractDeadlineAlertsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.CONTRACT_DEADLINE_ALERTS_ENABLED] = enabled }
    }

    suspend fun setContractDeadlineLeadDays(days: Int) {
        context.dataStore.edit { it[Keys.CONTRACT_DEADLINE_LEAD_DAYS] = days.coerceIn(3, 60) }
    }

    suspend fun setFinancialMonthStartDay(day: Int) {
        context.dataStore.edit { it[Keys.FINANCIAL_MONTH_START_DAY] = day.coerceIn(1, 28) }
    }

    suspend fun setAppLockEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.APP_LOCK_ENABLED] = enabled }
    }

    suspend fun setHideWidgetAmountsWhenLocked(hide: Boolean) {
        context.dataStore.edit { it[Keys.HIDE_WIDGET_AMOUNTS_WHEN_LOCKED] = hide }
    }

    suspend fun setSavingsGoalsEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.SAVINGS_GOALS_ENABLED] = enabled }
    }

    suspend fun setLastInsuranceCheckMillis(millis: Long) {
        context.dataStore.edit { it[Keys.LAST_INSURANCE_CHECK_MILLIS] = millis }
    }

    /** Stores the key encrypted with the Android Keystore; throws if the Keystore can't encrypt. */
    suspend fun setGeminiApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        val encrypted = if (cleaned.isEmpty()) null else encryptSecret(secretBox, cleaned)
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.GEMINI_API_KEY)
            if (encrypted == null) {
                prefs.remove(Keys.GEMINI_API_KEY_ENCRYPTED)
            } else {
                prefs[Keys.GEMINI_API_KEY_ENCRYPTED] = encrypted
            }
        }
    }

    /**
     * Run once at app start: encrypts a plain key stored by an older version (until that works, the plain key keeps
     * being used) and removes an encrypted key this device can't read – e.g. after a device-to-device transfer the
     * Keystore key stays on the old phone, so the key has to be entered again.
     */
    suspend fun prepareGeminiApiKey() {
        val prefs = context.dataStore.data.first()
        val encrypted = prefs[Keys.GEMINI_API_KEY_ENCRYPTED]
        val plain = prefs[Keys.GEMINI_API_KEY]?.trim()
        try {
            if (plain != null) {
                // Only older versions write the plain key, so next to an encrypted one (after a downgrade and a new
                // upgrade) it is the newer value. Encrypting it replaces the old key and removes the plain copy.
                setGeminiApiKey(plain)
            } else if (encrypted != null) {
                runCatching { decryptSecret(secretBox, encrypted) }.onFailure { e ->
                    context.dataStore.edit { it.remove(Keys.GEMINI_API_KEY_ENCRYPTED) }
                    AppErrorLogger.logError(
                        "Einstellungen",
                        "Gespeicherter Gemini API Key ist auf diesem Gerät nicht lesbar und wurde entfernt, bitte neu eingeben.",
                        e
                    )
                }
            }
        } catch (e: Exception) {
            AppErrorLogger.logError("Einstellungen", "Gemini API Key konnte nicht verschlüsselt werden.", e)
        }
    }

    /** Test hook: stores [apiKey] in plain text the way versions before the encryption did. */
    internal suspend fun putLegacyPlainKeyForTest(apiKey: String) {
        context.dataStore.edit { it[Keys.GEMINI_API_KEY] = apiKey }
    }

    /** Test hook: the plain key of older versions, if one is still stored. */
    internal suspend fun legacyPlainKeyForTest(): String? = context.dataStore.data.first()[Keys.GEMINI_API_KEY]

    private fun readGeminiApiKey(prefs: Preferences): String {
        val encrypted = prefs[Keys.GEMINI_API_KEY_ENCRYPTED]
            ?: return prefs[Keys.GEMINI_API_KEY].orEmpty().trim()
        decryptedKeyCache?.let { (cachedEncrypted, plain) -> if (cachedEncrypted == encrypted) return plain }
        // Unreadable (see prepareGeminiApiKey): counts as "no key" instead of breaking the settings
        val plain = runCatching { decryptSecret(secretBox, encrypted) }.getOrDefault("")
        decryptedKeyCache = encrypted to plain
        return plain
    }

    suspend fun setAutoMerchantLookupEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.AUTO_MERCHANT_LOOKUP_ENABLED] = enabled }
    }

    /** Removes every setting including the Gemini API Key, as after a fresh install. */
    suspend fun clearAll() {
        context.dataStore.edit { it.clear() }
        decryptedKeyCache = null
    }

    suspend fun setLiveCaptureEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.TR_LIVE_SYNC_ENABLED] = enabled }
    }

    /** Books live captures of the bank [bankId] onto [accountId]; null switches that bank off. */
    suspend fun setLiveCaptureBankAccount(bankId: String, accountId: Long?) {
        context.dataStore.edit { prefs ->
            val current = decodeBankAccounts(prefs[Keys.LIVE_CAPTURE_BANK_ACCOUNTS])
            val updated = if (accountId == null || accountId <= 0L) current - bankId else current + (bankId to accountId)
            prefs[Keys.LIVE_CAPTURE_BANK_ACCOUNTS] = encodeBankAccounts(updated)
            // Switched off: the texts kept for later bookings aren't needed any more
            if (LiveCaptureBanks.PAYPAL_ID !in updated) prefs.remove(Keys.PAYPAL_NOTIFICATIONS)
        }
    }

    /** Recent payment notifications of the PayPal app, see [com.example.bank.PayPalNotificationPurposes]. */
    suspend fun getPayPalNotifications(): String = context.dataStore.data.first()[Keys.PAYPAL_NOTIFICATIONS].orEmpty()

    suspend fun setPayPalNotifications(encoded: String) {
        context.dataStore.edit { it[Keys.PAYPAL_NOTIFICATIONS] = encoded }
    }

    suspend fun setLiveCaptureBankAccounts(accounts: Map<String, Long>) {
        context.dataStore.edit { it[Keys.LIVE_CAPTURE_BANK_ACCOUNTS] = encodeBankAccounts(accounts) }
    }

    suspend fun setTradeRepublicAccountId(accountId: Long?) {
        context.dataStore.edit { prefs ->
            if (accountId == null || accountId <= 0L) {
                prefs.remove(Keys.TR_ACCOUNT_ID)
            } else {
                prefs[Keys.TR_ACCOUNT_ID] = accountId
            }
        }
    }

    suspend fun setTradeRepublicReferenceAccountId(accountId: Long?) {
        context.dataStore.edit { prefs ->
            if (accountId == null || accountId <= 0L) {
                prefs.remove(Keys.TR_REFERENCE_ACCOUNT_ID)
            } else {
                prefs[Keys.TR_REFERENCE_ACCOUNT_ID] = accountId
            }
        }
    }

    suspend fun recordLiveCaptureImport(addedCount: Int, timestampMillis: Long = System.currentTimeMillis()) {
        if (addedCount <= 0) return
        context.dataStore.edit { prefs ->
            val prev = prefs[Keys.TR_IMPORTED_COUNT] ?: 0
            prefs[Keys.TR_IMPORTED_COUNT] = prev + addedCount
            prefs[Keys.TR_LAST_SYNC_MILLIS] = timestampMillis
        }
    }

    /** Whether the notification was handled already: Android posts updates and groups of the same one again. */
    suspend fun isLiveCaptureNotificationHandled(key: String): Boolean =
        key in handledNotificationKeys(context.dataStore.data.first())

    /** Remembers a handled notification in a bounded FIFO ring buffer (max 150 entries). */
    suspend fun markLiveCaptureNotificationHandled(key: String) {
        context.dataStore.edit { prefs ->
            val handled = handledNotificationKeys(prefs)
            if (key !in handled) prefs[Keys.TR_RECENT_NOTIFICATION_KEYS] = (handled + key).takeLast(150).joinToString("\n")
        }
    }

    private fun handledNotificationKeys(prefs: Preferences): List<String> =
        prefs[Keys.TR_RECENT_NOTIFICATION_KEYS].orEmpty().split('\n').filter { it.isNotBlank() }

    /** Version of the merchant recognition that was already applied to the stored bookings. */
    suspend fun getLiveCaptureRepairVersion(): Int = context.dataStore.data.first()[Keys.LIVE_CAPTURE_REPAIR_VERSION] ?: 0

    suspend fun setLiveCaptureRepairVersion(version: Int) {
        context.dataStore.edit { it[Keys.LIVE_CAPTURE_REPAIR_VERSION] = version }
    }

    /** The one-time check for the default cash account has run: from then on a deleted one stays deleted. */
    suspend fun isDefaultCashAccountChecked(): Boolean =
        context.dataStore.data.first()[Keys.DEFAULT_CASH_ACCOUNT_CHECKED] ?: false

    suspend fun setDefaultCashAccountChecked() {
        context.dataStore.edit { it[Keys.DEFAULT_CASH_ACCOUNT_CHECKED] = true }
    }

    suspend fun getMerchantNamesVersion(): Int = context.dataStore.data.first()[Keys.MERCHANT_NAMES_VERSION] ?: 0

    suspend fun setMerchantNamesVersion(version: Int) {
        context.dataStore.edit { it[Keys.MERCHANT_NAMES_VERSION] = version }
    }

    suspend fun hasNotifiedBudgetKey(key: String): Boolean =
        key in context.dataStore.data.first()[Keys.NOTIFIED_BUDGET_ALERTS].orEmpty()

    /** Marks [key] in one step and returns whether it was new, so that parallel checks can't both notify. */
    suspend fun claimBudgetKey(key: String): Boolean {
        var isNew = false
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.NOTIFIED_BUDGET_ALERTS].orEmpty()
            isNew = key !in current
            if (isNew) prefs[Keys.NOTIFIED_BUDGET_ALERTS] = current + key
        }
        return isNew
    }

    suspend fun clearNotifiedBudgetKeys() {
        context.dataStore.edit { it.remove(Keys.NOTIFIED_BUDGET_ALERTS) }
    }

    suspend fun getNotifiedBudgetKeys(): Set<String> =
        context.dataStore.data.first()[Keys.NOTIFIED_BUDGET_ALERTS].orEmpty()

    /** All settings as stored, for [revertChange]. */
    suspend fun snapshot(): Preferences = context.dataStore.data.first()

    /**
     * Puts the settings that differ between [before] and [after] back to [before]; all others stay as they are now.
     * In sets (e.g. warnings already sent) entries added meanwhile stay.
     */
    suspend fun revertChange(before: Preferences, after: Preferences) {
        val old = before.asMap()
        val new = after.asMap()
        val changedKeys = (old.keys + new.keys).filter { old[it] != new[it] }
        if (changedKeys.isEmpty()) return
        context.dataStore.edit { prefs ->
            changedKeys.forEach { changedKey ->
                @Suppress("UNCHECKED_CAST")
                val key = changedKey as Preferences.Key<Any>
                val oldValue = old[key]
                val newValue = new[key]
                val value = if (oldValue is Set<*> || newValue is Set<*>) {
                    val oldSet = (oldValue as? Set<*>).orEmpty()
                    val newSet = (newValue as? Set<*>).orEmpty()
                    ((prefs[key] as? Set<*>).orEmpty() - (newSet - oldSet) + (oldSet - newSet)).ifEmpty { null }
                } else {
                    oldValue
                }
                if (value == null) prefs.remove(key) else prefs[key] = value
            }
        }
    }

    /** Adds [keys] back (undo of a delete); keys claimed meanwhile stay. */
    suspend fun restoreNotifiedBudgetKeys(keys: Set<String>) {
        if (keys.isEmpty()) return
        context.dataStore.edit { prefs ->
            prefs[Keys.NOTIFIED_BUDGET_ALERTS] = prefs[Keys.NOTIFIED_BUDGET_ALERTS].orEmpty() + keys
        }
    }

    suspend fun claimContractDeadlineKey(key: String): Boolean {
        var isNew = false
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.NOTIFIED_CONTRACT_DEADLINES].orEmpty()
            isNew = key !in current
            if (isNew) prefs[Keys.NOTIFIED_CONTRACT_DEADLINES] = current + key
        }
        return isNew
    }

    suspend fun clearContractDeadlineKeysFor(fixedItemId: Long) {
        val prefix = "${fixedItemId}_"
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.NOTIFIED_CONTRACT_DEADLINES].orEmpty()
            prefs[Keys.NOTIFIED_CONTRACT_DEADLINES] = current.filterNot { it.startsWith(prefix) }.toSet()
        }
    }

    companion object {
        private val GeminiKeyBox: SecretBox by lazy { AndroidKeystoreBox("gemini_api_key") }

        internal fun encryptSecret(box: SecretBox, plain: String): String =
            Base64.encodeToString(box.encrypt(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)

        internal fun decryptSecret(box: SecretBox, encrypted: String): String =
            box.decrypt(Base64.decode(encrypted, Base64.NO_WRAP)).toString(Charsets.UTF_8)

        /** "n26=5;revolut=7" ↔ map; bank ids never contain '=' or ';'. */
        internal fun decodeBankAccounts(raw: String?): Map<String, Long> =
            raw.orEmpty().split(';').mapNotNull { entry ->
                val id = entry.substringBefore('=', "").trim()
                val accountId = entry.substringAfter('=', "").trim().toLongOrNull()
                if (id.isEmpty() || accountId == null || accountId <= 0L) null else id to accountId
            }.toMap()

        internal fun encodeBankAccounts(accounts: Map<String, Long>): String =
            accounts.entries.filter { it.value > 0L }.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }
    }
}
