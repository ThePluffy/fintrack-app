package com.example.bank

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat
import com.example.ai.FinanceAiService
import com.example.ai.MERCHANT_LOOKUP_TIMEOUT_MS
import com.example.ai.configureAppCheck
import com.example.data.db.AppDatabase
import com.example.data.model.AccountType
import com.example.data.model.CategoryEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.AccountEntity
import com.example.data.prefs.UserPreferencesRepository
import com.example.data.prefs.UserSettings
import com.example.data.repository.FinanceRepository
import com.example.data.repository.ImportCommitter
import com.example.domain.DateUtils
import com.example.domain.OwnTransferMatcher
import com.example.system.AppErrorLogger
import com.example.system.BudgetAlerts
import com.example.system.FinanzKompassWidgetProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs

/**
 * Listens locally on the device for payment and yield notifications of the banking apps in [LiveCaptureBanks]
 * and books them in real time onto the local account chosen for that bank. Notifications of PayPal only add the
 * purpose to bookings ([PayPalNotificationPurposes]).
 *
 * The class keeps its historic name on purpose: Android ties the granted notification access to this component
 * name, so renaming it would silently revoke the access on every installed device.
 */
class TradeRepublicNotificationService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        active.forEach { sbn ->
            LiveCaptureBanks.forPackage(sbn.packageName)?.let { bank -> handleStatusBarNotification(sbn, bank) }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        // Notifications of every other app are dropped here, unread.
        val bank = LiveCaptureBanks.forPackage(sbn.packageName) ?: return
        handleStatusBarNotification(sbn, bank)
    }

    private fun handleStatusBarNotification(sbn: StatusBarNotification, bank: LiveCaptureBank) {
        val notif = sbn.notification ?: return
        val flags = notif.flags
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
        val postTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        // Same notification = same key and same "when": an update or re-post of it is no new booking
        val identity = "${sbn.key}|${notif.`when`}"

        val appCtx = applicationContext
        scope.launch {
            try {
                configureAppCheck(appCtx)
                AppErrorLogger.init(appCtx)
                val prefs = UserPreferencesRepository(appCtx)
                val database = AppDatabase.getInstance(appCtx)
                val repo = FinanceRepository(database.dao(), database)
                val ai = FinanceAiService.fromPreferences(prefs)
                val imported = processIncomingNotification(
                    context = appCtx,
                    repository = repo,
                    preferences = prefs,
                    aiService = ai,
                    bank = bank,
                    title = title,
                    text = text,
                    subText = subText,
                    postTimeMillis = postTime,
                    notificationIdentity = identity
                )
                if (imported > 0) {
                    FinanzKompassWidgetProvider.updateAllWidgets(appCtx)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppErrorLogger.logError("${bank.displayName} Live-Sync", "Benachrichtigung konnte nicht verarbeitet werden", e)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private val processLock = Mutex()

        fun isNotificationAccessGranted(context: Context): Boolean {
            return runCatching {
                NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            }.getOrDefault(false)
        }

        fun buildPermissionSettingsIntent(context: Context): Intent {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val detailIntent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                    putExtra(
                        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        ComponentName(context, TradeRepublicNotificationService::class.java).flattenToString()
                    )
                }
                if (detailIntent.resolveActivity(context.packageManager) != null) {
                    return detailIntent
                }
            }
            return Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }

        /**
         * The local account that live captures of [bank] are booked onto, or null when the bank is not set up.
         * Trade Republic keeps its original setting and also falls back to an account named "Trade Republic";
         * every other bank needs an account picked explicitly, so a new bank never starts booking by surprise.
         */
        fun resolveTargetAccount(
            bank: LiveCaptureBank,
            settings: UserSettings,
            accounts: List<AccountEntity>
        ): AccountEntity? = if (bank.id == LiveCaptureBanks.TRADE_REPUBLIC_ID) {
            settings.tradeRepublicAccountId?.let { id -> accounts.firstOrNull { it.id == id } }
                ?: accounts.firstOrNull { it.name.contains("trade republic", ignoreCase = true) }
        } else {
            settings.liveCaptureBankAccounts[bank.id]?.let { id -> accounts.firstOrNull { it.id == id } }
        }

        /**
         * Core testable pipeline processing a bank notification into Room, handling:
         * - FIFO deduplication of Android notification updates
         * - Trade Republic only: immediate `TRANSFER` booking for own-account top-ups & payouts (with reference Girokonto)
         * - Silent background AI categorization when Gemini API key is configured and merchant is unknown
         * - Transfer matching & budget alerts
         */
        suspend fun processIncomingNotification(
            context: Context?,
            repository: FinanceRepository,
            preferences: UserPreferencesRepository,
            aiService: FinanceAiService? = null,
            bank: LiveCaptureBank = LiveCaptureBanks.TRADE_REPUBLIC,
            title: String?,
            text: String?,
            subText: String? = null,
            postTimeMillis: Long = System.currentTimeMillis(),
            /**
             * Notification key + its "when". With it, a second notification with the same content (two coffees at
             * the same bakery) is booked and offered under "Mögliche doppelte Buchungen" instead of being dropped;
             * the same notification posted again is skipped silently. Null: content-based check only (older path).
             */
            notificationIdentity: String? = null
        ): Int = processLock.withLock {
            val settings = preferences.getSettingsOnce()
            if (!settings.liveCaptureEnabled) return@withLock 0

            val allAccounts = repository.getAccountsOnce()
            if (allAccounts.isEmpty()) return@withLock 0
            val targetAccount = resolveTargetAccount(bank, settings, allAccounts) ?: return@withLock 0

            if (bank.purposeOnly) {
                PayPalNotificationPurposes(repository, preferences).receive(
                    PayPalNotification(
                        identity = identityHash(notificationIdentity ?: "$title|$text|$postTimeMillis"),
                        title = title.orEmpty(),
                        text = text.orEmpty(),
                        subText = subText.orEmpty(),
                        postTimeMillis = postTimeMillis
                    )
                )
                return@withLock 0 // nothing booked
            }

            // Own top-ups/payouts against a reference Girokonto exist only for the broker-like Trade Republic account
            val isTradeRepublic = bank.id == LiveCaptureBanks.TRADE_REPUBLIC_ID
            val referenceAccount = if (!isTradeRepublic) null else settings.tradeRepublicReferenceAccountId
                ?.takeIf { it != targetAccount.id }
                ?.let { refId -> allAccounts.firstOrNull { it.id == refId } }
                ?: allAccounts.firstOrNull { it.id != targetAccount.id && it.accountType == AccountType.CHECKING }

            val parsedRaw = BankNotificationParser.parse(
                title = title,
                text = text,
                subText = subText,
                postTimeMillis = postTimeMillis,
                targetAccountId = targetAccount.id,
                referenceAccountName = referenceAccount?.name,
                bankName = bank.displayName,
                detectOwnTransfers = isTradeRepublic
            ) ?: return@withLock 0
            // With the notification's identity, it alone tells a re-post from a new purchase: two coffees bought
            // within two minutes are two notifications and two bookings (the user is asked about them afterwards).
            // Without it (older callers), a two-minute window of equal content stands in for it.
            val identityKey = notificationIdentity?.let { identityHash(it) }
            val parsed = if (identityKey == null) parsedRaw
            else parsedRaw.copy(externalHash = BankNotificationParser.HASH_PREFIX + identityKey)

            val existingHashes = repository.getAllExternalHashes()
            if (parsed.externalHash in existingHashes) return@withLock 0
            // Booked before notification identities existed (still in the shade after an app update)
            if (parsedRaw.externalHash in existingHashes) return@withLock 0
            // Marked as handled only once it is stored: Android may end the service at any time, and a payment marked
            // before that would be missing for good
            val handledKey = identityKey?.let { "nid|$it" } ?: parsed.dedupWindowKey
            if (preferences.isLiveCaptureNotificationHandled(handledKey)) return@withLock 0

            val existingTxs = repository.getAllTransactionsOnce()
            // A new notification is compared with bank rows only: an earlier live capture with the same content is
            // a separate notification, so a repeat purchase is kept and the user is asked instead
            val existingForDuplicateCheck = if (notificationIdentity == null) existingTxs
            else existingTxs.filterNot { it.externalHash?.startsWith(BankNotificationParser.HASH_PREFIX) == true }

            // Handle own-account top-ups & payouts immediately as TRANSFER when a reference account is available
            if (referenceAccount != null &&
                (parsed.kind == BankNotificationParser.EventKind.OWN_TOPUP_TRANSFER ||
                    parsed.kind == BankNotificationParser.EventKind.OWN_PAYOUT_TRANSFER)
            ) {
                val bookedTransfer = bookImmediateOwnTransfer(
                    parsed = parsed,
                    trAccount = targetAccount,
                    refAccount = referenceAccount,
                    existingTransactions = existingTxs,
                    repository = repository
                )
                if (bookedTransfer) {
                    preferences.markLiveCaptureNotificationHandled(handledKey)
                    preferences.recordLiveCaptureImport(1, postTimeMillis)
                    return@withLock 1
                }
            }

            val categories = repository.getCategoriesOnce()
            val rules = repository.getMerchantRulesOnce()
            val fixedItems = repository.getFixedItemsOnce()

            var previewItem = BankNotificationParser.toImportPreviewItem(
                parsed = parsed,
                targetAccount = targetAccount,
                allAccounts = allAccounts,
                categories = categories,
                rules = rules,
                existingTransactions = existingForDuplicateCheck,
                existingHashes = existingHashes,
                fixedItems = fixedItems
            )
            if (previewItem.isDuplicate) {
                preferences.markLiveCaptureNotificationHandled(handledKey)
                return@withLock 0
            }

            // Silent background AI categorization if merchant is unknown, the automatic merchant lookup is switched on
            // in the settings and Gemini API key is configured
            if (previewItem.categoryId == null &&
                previewItem.type != TransactionType.TRANSFER &&
                aiService != null &&
                settings.autoMerchantLookupEnabled &&
                aiService.isAiConfigured() &&
                aiService.isWebSearchAllowed()
            ) {
                val compatibleCats = categories.filter {
                    if (previewItem.type == TransactionType.INCOME) it.isIncome else !it.isIncome
                }.ifEmpty { categories }
                val aiCatId = runCatching {
                    aiService.categorizeMerchant(
                        merchantName = previewItem.merchantName,
                        rawPurpose = previewItem.rawPurpose,
                        availableCategories = compatibleCats.map { it.name },
                        allowGoogleSearch = true,
                        timeoutMs = MERCHANT_LOOKUP_TIMEOUT_MS
                    ).getOrNull()?.let { sug ->
                        matchCategoryByName(sug.suggestedCategoryName, compatibleCats)?.id
                    }
                }.getOrNull()
                if (aiCatId != null) {
                    previewItem = previewItem.copy(categoryId = aiCatId, needsCategoryReview = false)
                }
            }

            val committer = ImportCommitter(repository)
            val result = committer.commit(
                listOf(previewItem),
                rememberCategoriesAsRules = false,
                skipLiveContentDuplicates = identityKey != null
            )
            preferences.markLiveCaptureNotificationHandled(handledKey)
            if (result.importedCount > 0) {
                committer.markCertainTransfers()
                preferences.recordLiveCaptureImport(result.importedCount, postTimeMillis)
                if (context != null) {
                    BudgetAlerts.checkAndNotify(context, repository, preferences, parsed.yearMonth)
                }
            }
            result.importedCount
        }

        private fun identityHash(identity: String): String =
            java.security.MessageDigest.getInstance("SHA-256")
                .digest("tr_live_nid|$identity".toByteArray())
                .take(10)
                .joinToString("") { "%02x".format(it) }

        /** Both sides are stored together or not at all. */
        private suspend fun bookImmediateOwnTransfer(
            parsed: BankNotificationParser.ParsedNotification,
            trAccount: AccountEntity,
            refAccount: AccountEntity,
            existingTransactions: List<TransactionEntity>,
            repository: FinanceRepository
        ): Boolean = repository.atomically {
            if (parsed.kind == BankNotificationParser.EventKind.OWN_TOPUP_TRANSFER) {
                // The reference account may already have the outgoing side within ±4 days: as a transfer still
                // without receiving side (OwnTransferMatcher.findOneSidedTransfers) or as a plain expense
                val visible = existingTransactions.filter { !it.isHidden }
                val paired = OwnTransferMatcher.receivingRowsOf(visible)
                val hasOpenTransfer = visible.any { tx ->
                    tx.type == TransactionType.TRANSFER && tx.accountId == refAccount.id &&
                        tx.transferAccountId == trAccount.id && fitsNotification(tx, parsed) && !paired.containsKey(tx)
                }
                val existingOutgoing = if (hasOpenTransfer) null else OwnTransferMatcher.likelyOtherSide(
                    visible.filter { it.accountId == refAccount.id && it.type == TransactionType.EXPENSE && fitsNotification(it, parsed) },
                    trAccount
                )
                if (hasOpenTransfer) {
                    // Only the receiving side below is missing
                } else if (existingOutgoing != null) {
                    repository.upsertTransaction(
                        existingOutgoing.copy(
                            type = TransactionType.TRANSFER,
                            transferAccountId = trAccount.id,
                            categoryId = null,
                            isTransferReviewed = true
                        )
                    )
                } else {
                    // Pre-book unhashed outgoing side on reference account (reconciled automatically when Ref CSV/PSD2 imports)
                    repository.upsertTransaction(
                        TransactionEntity(
                            merchantName = trAccount.name,
                            rawPurpose = "Live-Umbuchung → ${trAccount.name} · ${parsed.rawPurpose}",
                            amountCents = parsed.amountCents,
                            type = TransactionType.TRANSFER,
                            yearMonth = parsed.yearMonth,
                            dayOfMonth = parsed.dayOfMonth,
                            dateKey = parsed.dateKey,
                            accountId = refAccount.id,
                            transferAccountId = trAccount.id,
                            externalHash = null,
                            isTransferReviewed = true
                        )
                    )
                }
                // Receiving counterpart row on Trade Republic (carries the tr_notif_ hash for TR CSV deduplication!)
                repository.upsertTransaction(
                    TransactionEntity(
                        merchantName = refAccount.name,
                        rawPurpose = "Live-Umbuchung von ${refAccount.name} · ${parsed.rawPurpose}",
                        amountCents = parsed.amountCents,
                        type = TransactionType.TRANSFER,
                        yearMonth = parsed.yearMonth,
                        dayOfMonth = parsed.dayOfMonth,
                        dateKey = parsed.dateKey,
                        accountId = trAccount.id,
                        transferAccountId = null,
                        externalHash = parsed.externalHash,
                        isTransferReviewed = true
                    )
                )
            } else {
                // Payout from Trade Republic -> Reference Girokonto
                // The arrival was imported first and its sending side added: this notification confirms that side
                val addedSide = existingTransactions.firstOrNull { tx ->
                    !tx.isHidden && OwnTransferMatcher.isAddedSide(tx) && tx.accountId == trAccount.id &&
                        tx.transferAccountId == refAccount.id && fitsNotification(tx, parsed)
                }
                val existingIncoming = if (addedSide != null) null else OwnTransferMatcher.likelyOtherSide(
                    existingTransactions.filter {
                        it.accountId == refAccount.id && it.type == TransactionType.INCOME && fitsNotification(it, parsed)
                    },
                    trAccount
                )
                repository.upsertTransaction(
                    TransactionEntity(
                        id = addedSide?.id ?: 0L,
                        createdAt = addedSide?.createdAt ?: System.currentTimeMillis(),
                        merchantName = refAccount.name,
                        rawPurpose = "Live-Umbuchung → ${refAccount.name} · ${parsed.rawPurpose}",
                        amountCents = parsed.amountCents,
                        type = TransactionType.TRANSFER,
                        yearMonth = parsed.yearMonth,
                        dayOfMonth = parsed.dayOfMonth,
                        dateKey = parsed.dateKey,
                        accountId = trAccount.id,
                        transferAccountId = refAccount.id,
                        externalHash = parsed.externalHash,
                        isTransferReviewed = true
                    )
                )
                if (existingIncoming != null) {
                    repository.upsertTransaction(
                        existingIncoming.copy(
                            type = TransactionType.TRANSFER,
                            transferAccountId = null,
                            categoryId = null,
                            isTransferReviewed = true
                        )
                    )
                }
            }
            true
        }

        /** Same amount within the days banks need for both sides of a transfer. */
        private fun fitsNotification(tx: TransactionEntity, parsed: BankNotificationParser.ParsedNotification): Boolean =
            tx.amountCents == parsed.amountCents && abs(DateUtils.daysBetweenDateKeys(tx.dateKey, parsed.dateKey)) <= 4

        private fun matchCategoryByName(rawName: String, categories: List<CategoryEntity>): CategoryEntity? {
            val needle = rawName.trim().lowercase()
            if (needle.isEmpty()) return null
            return categories.firstOrNull { it.name.trim().lowercase() == needle }
                ?: categories.firstOrNull {
                    val c = it.name.lowercase()
                    c.contains(needle) || needle.contains(c)
                }
        }
    }
}
