package com.example.viewmodel

import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.BudgetPeriod
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.IncomeAllocationScope
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.repository.ImportCommitter
import com.example.data.model.isProratedFixedShare
import com.example.data.model.isTransferCounterpart
import com.example.domain.AccountBalanceCalculations
import com.example.domain.BookingImpactCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvFixedItemMatching
import com.example.domain.CsvMerchantRuleMatching
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.MerchantNameExtractor
import com.example.domain.PayPalTransferMatcher

/** Everything the booking dialog hands over when a booking is saved, see [FinanzKompassViewModel.saveTransaction]. */
data class TransactionSaveRequest(
    val existing: TransactionEntity?,
    val merchantInput: String,
    val rawPurpose: String,
    val amountCents: Long,
    val type: String,
    val yearMonth: String,
    val dayOfMonth: Int,
    val accountId: Long,
    val categoryId: Long?,
    val allocationMode: String,
    val spreadMonthsCount: Int,
    val incomeAllocationScope: String,
    val fixedItemId: Long?,
    val rememberMerchantRule: Boolean,
    /** If non-null, the linked Fixposten gets this amount. */
    val fixedItemAdjustmentCents: Long?,
    /** If non-null, a new annual Fixposten with this title is created and linked. */
    val createNewFixedItemTitle: String?,
    val linkedRefundTxId: Long?,
    val refundTargetYearMonth: String?,
    /** Link every booking of this merchant to the Fixposten (and learn a rule for it). */
    val applyFixedRuleToAll: Boolean,
    /** First month of a spread cost, null = month of the booking. */
    val spreadStartYearMonth: String?,
    val savingsGoalId: Long?,
    val transferAccountId: Long?,
    val isManualCashDeposit: Boolean,
    val splitSpec: TransactionSplitSpec?,
    /** Costs of an income ("Versand"); null keeps the current ones. */
    val linkedCostExpenseIds: List<Long>?,
    /** Lent money a refund pays back; null = none. Only read for refunds. */
    val repaidShareId: Long? = null
)

/**
 * Saving a booking from the booking dialog ([saveTransaction] / [saveTransactionNow]) with smart refund, merchant
 * rule, Fixposten, split and transfer handling. Part of [FinanzKompassViewModel].
 *
 * A save runs in two phases: [resolveBooking] decides what the booking looks like (and stores what it needs first:
 * a new cash account or Fixposten), then the booking is stored and the follow-up changes run one after the other.
 * Every change is recorded in a [SaveUndoLog], so one undo step reverts the whole save.
 */
class TransactionSaveActions(
    private val core: ViewModelCore,
    private val transactionHelpers: TransactionHelpers,
    private val transferActions: TransferActions,
    private val transactionActions: TransactionActions
) {

    private val repository = core.repository
    private val importCommitter = core.importCommitter
    private val lentMoneyRepayments = LentMoneyRepayments(repository)

    fun saveTransaction(request: TransactionSaveRequest) {
        core.launchIo {
            // The form may be older than the booking (a sync or the duplicate check changed it meanwhile): the edits
            // are applied to its current state, and a booking deleted meanwhile is not brought back
            val all = repository.getAllTransactionsOnce()
            val existing = request.existing
            val fresh = existing?.let { old -> all.firstOrNull { it.id == old.id } }
            if (existing != null && fresh == null) {
                core.emitMessage("Die Buchung wurde inzwischen gelöscht – nichts gespeichert.")
                return@launchIo
            }
            val linkHint = fresh?.let { old ->
                val changed = old.amountCents != request.amountCents || old.type != request.type || old.yearMonth != request.yearMonth
                if (changed) linkedBookingsHint(old, all) else null
            }
            saveTransactionNow(request.copy(existing = fresh))
            linkHint?.let { core.emitMessage(it) }
        }
    }

    /** "Hinweis: …" when refunds, split parts or IOU shares hang on [tx] and may no longer fit after a change. */
    suspend fun linkedBookingsHint(tx: TransactionEntity, all: List<TransactionEntity>): String? {
        val parts = buildList {
            all.count { it.linkedRefundTxId == tx.id && it.id != tx.id }.takeIf { it > 0 }?.let { add("$it Erstattung(en)") }
            all.count { it.splitParentTxId == tx.id }.takeIf { it > 0 }?.let { add("$it Teilbuchung(en)") }
            all.count { it.costOfIncomeTxId == tx.id }.takeIf { it > 0 }?.let { add("$it Kosten") }
            repository.getIouSharesForExpenseOnce(tx.id).size.takeIf { it > 0 }?.let { add("$it × verliehenes Geld") }
        }
        if (parts.isEmpty()) return null
        return "Hinweis: Mit dieser Buchung sind ${parts.joinToString(", ")} verknüpft – bitte prüfen, ob sie noch passen."
    }

    suspend fun saveTransactionNow(request: TransactionSaveRequest) {
        // The dialog refuses this already; without the check the transfer would silently be stored as an expense
        if (lacksSecondAccount(request)) {
            core.emitMessage("Umbuchung nicht gespeichert: Es gibt kein zweites Konto.")
            return
        }
        // An edit saved without any change writes nothing and announces nothing: the dialog just closes
        if (changesNothing(request)) return
        // All writes of one save (booking, split part, rule, fixed item, placeholders) land together or not at all.
        // Undo entries and budget warnings follow only once they have landed: a failing step rolls everything back.
        val outcome = repository.atomically {
            val undo = SaveUndoLog()
            val booking = resolveBooking(request, undo)
            val tx = booking.tx
            val savedId = repository.upsertTransaction(tx)
            val saved = tx.copy(id = savedId)

            undo.lentMoney = lentMoneyRepayments.update(saved, request.repaidShareId)
            booking.split?.let { saveSplitPart(request, booking, it, savedId, undo) }
            undo.costLinkChanges = relinkIncomeCosts(request, saved)
            undo.goalSnapshots = transactionHelpers.syncSavingsGoalsForChanges(listOf(request.existing to saved) + undo.costLinkChanges)
            undo.releasedPartner = updateTransferPartner(request.existing, tx)

            val affectedMonths = mutableSetOf(request.yearMonth)
            tx.refundTargetYearMonth?.let { affectedMonths.add(it) }
            val updatedDayOfMonth = linkToFixedItem(request, booking, savedId, undo, affectedMonths)
            learnMerchantRule(request, tx, savedId, undo, affectedMonths)
            moveLinkedRefunds(request.existing, tx, undo, affectedMonths)
            replaceBackPayPlaceholders(booking, undo, affectedMonths)
            resyncPreviousFixedItem(request.existing, tx.fixedItemId, undo)

            val undoSteps = mutableListOf(
                ImportCommitter.UndoStep(undoLabel(request.existing, tx.merchantName, booking.split, updatedDayOfMonth, undo)) {
                    undo.revert(request.existing, savedId)
                }
            )
            if ((tx.type == TransactionType.INCOME && tx.savingsGoalId == null) || booking.split?.splitType == TransactionType.INCOME) {
                importCommitter.offsetCashDeposits()?.let { undoSteps += it }
            }
            SaveOutcome(undoSteps, affectedMonths)
        }
        outcome.undoSteps.forEach { core.pushUndo(it.label, it.revert) }
        outcome.affectedMonths.forEach { ym -> core.checkAndNotifyBudgets(ym) }
    }

    /** True when [r] or its split part is a transfer although the only account is cash. */
    private suspend fun lacksSecondAccount(r: TransactionSaveRequest): Boolean {
        val accounts = repository.getAccountsOnce()
        val splitType = r.splitSpec?.takeIf { it.splitAmountCents in 1L until r.amountCents }?.splitType
        return CashDepositMatcher.isTransferWithoutSecondAccount(r.type, r.existing, r.accountId, r.transferAccountId, accounts) ||
            (splitType != null && CashDepositMatcher.isTransferWithoutSecondAccount(splitType, null, r.accountId, null, accounts))
    }

    /**
     * True when [r] edits a booking without changing it: the stored booking would stay the same and no follow-up
     * change is due (no split, no remembered merchant rule, no new or adjusted Fixposten, nothing to link "für alle
     * Buchungen", no auto-booking to replace, no planned day to move, no cost or lent-money link to change).
     * Only reads: [resolveBooking] writes nothing for an edit without a split, a new Fixposten, an adjusted
     * Fixposten amount or a cash account still to create.
     */
    private suspend fun changesNothing(r: TransactionSaveRequest): Boolean {
        val existing = r.existing ?: return false
        val autoCash = CashDepositMatcher.AUTO_CREATE_CASH_ACCOUNT_ID
        if (r.splitSpec?.takeIf { it.splitAmountCents in 1L until r.amountCents } != null) return false
        if (r.rememberMerchantRule || !r.createNewFixedItemTitle.isNullOrBlank() || r.fixedItemAdjustmentCents != null) return false
        if (r.accountId == autoCash || r.transferAccountId == autoCash) return false

        val booking = resolveBooking(r, SaveUndoLog())
        val tx = booking.tx
        // An empty first month of a spread means the booking month
        fun TransactionEntity.normalized() = copy(spreadStartYearMonth = spreadStartYearMonth.ifBlank { yearMonth })
        if (tx.normalized() != existing.normalized()) return false
        if (lentMoneyRepayments.wouldChange(tx, r.repaidShareId)) return false

        val all = repository.getAllTransactionsOnce()
        val costIds = all.filter { it.costOfIncomeTxId == tx.id }.map { it.id }.toSet()
        val keepsCosts = when {
            tx.type == TransactionType.INCOME && tx.fixedItemId == null -> r.linkedCostExpenseIds?.toSet()?.equals(costIds) ?: true
            existing.type == TransactionType.INCOME -> costIds.isEmpty()
            else -> true
        }
        if (!keepsCosts) return false

        val fixedId = tx.fixedItemId ?: return true
        if (tx.isAutoGeneratedFixed) return true
        val placeholderMonths = mutableSetOf(tx.yearMonth)
        if (booking.isIncomeBackPay) {
            BookingImpactCalculations.incomeSpread(tx)?.let { placeholderMonths += BookingImpactCalculations.spreadMonths(it) }
        }
        if (r.applyFixedRuleToAll && tx.merchantName.isNotBlank()) {
            val already = findRule(tx.merchantName) ?: return false
            if (fixedLinkRule(booking, fixedId, already).copy(createdAt = already.createdAt) != already) return false
            val others = merchantBookingsForFixed(booking, fixedId, tx.id, already, all)
            if (others.any { (other, categoryId) -> other.fixedItemId != fixedId || other.categoryId != categoryId }) return false
            others.forEach { (other, _) -> placeholderMonths += other.yearMonth }
        }
        val placeholderLeft = all.any {
            it.isAutoGeneratedFixed && it.fixedItemId == fixedId && it.type == tx.type && it.yearMonth in placeholderMonths
        }
        if (placeholderLeft) return false
        val plannedDay = repository.getFixedItemsOnce().firstOrNull { it.id == fixedId }?.dayOfMonth
        val latestDay = FixedItemCalculations.resolveLatestFixedDayOfMonth(fixedId, all)
        return latestDay == null || plannedDay == null || latestDay == plannedDay
    }

    /** What a committed save still has to announce: its undo steps (in order) and the months to check budgets for. */
    private class SaveOutcome(val undoSteps: List<ImportCommitter.UndoStep>, val affectedMonths: Set<String>)

    // --- Phase 1: what the booking looks like ---

    /** The booking to store and what the follow-up changes need to know about it. */
    private class ResolvedBooking(
        val tx: TransactionEntity,
        /** Fixposten the booking belongs to (null if none). */
        val linkedFixed: FixedItemEntity?,
        /** The valid part to split off, null if nothing is split. */
        val split: TransactionSplitSpec?,
        /** Back payment of an income for several months. */
        val isIncomeBackPay: Boolean
    )

    /** Type, category and refund link after the automatic recognition of a new income. */
    private data class Recognition(val type: String, val categoryId: Long?, val linkedRefundTxId: Long?)

    private suspend fun resolveBooking(r: TransactionSaveRequest, undo: SaveUndoLog): ResolvedBooking {
        val existing = r.existing
        val accountId = transactionHelpers.ensureAccountId(r.accountId, undo.createdAccounts)
        val trimmedMerchant = r.merchantInput.trim()
        val day = r.dayOfMonth.coerceIn(1, DateUtils.daysInMonth(r.yearMonth))
        val split = r.splitSpec?.takeIf { it.splitAmountCents in 1L until r.amountCents }
        val mainCents = if (split != null) r.amountCents - split.splitAmountCents else r.amountCents

        val chosenFixedId = createOrAdjustFixedItem(r, accountId, day, mainCents, undo)
        val preliminaryName = trimmedMerchant.ifBlank {
            MerchantNameExtractor.extractCleanName(rawText = r.rawPurpose, fallbackMerchant = r.merchantInput)
        }
        val recognized = recognizeNewIncome(r, accountId, preliminaryName, mainCents, chosenFixedId, undo)
        // Only expenses and incomes can belong to a Fixposten
        val fixedId = chosenFixedId.takeIf {
            recognized.type == TransactionType.EXPENSE || recognized.type == TransactionType.INCOME
        }
        val (type, transferAccountId) = resolveTransferTarget(r, recognized.type, accountId, undo)

        val accountsById = repository.getAccountsOnce().associateBy { it.id }
        val cleanName = when {
            trimmedMerchant.isNotBlank() -> trimmedMerchant
            type == TransactionType.TRANSFER -> defaultTransferTitle(accountsById[accountId], transferAccountId?.let { accountsById[it] })
            else -> preliminaryName
        }
        val linkedFixed = fixedId?.let { fid -> repository.getFixedItemsOnce().firstOrNull { it.id == fid } }
        // A transfer has no category; otherwise an empty category comes from the Fixposten
        val categoryId = if (type == TransactionType.TRANSFER) null else recognized.categoryId ?: linkedFixed?.categoryId

        // A monthly share stays a share when e.g. only its category changes; another amount is the real payment
        val isShare = existing != null && existing.isProratedFixedShare
        val keepsShare = isShare && mainCents == existing.amountCents && fixedId == existing.fixedItemId
        val (fixedAllocMode, fixedSpreadCount) = transactionHelpers.resolveAllocationForFixedItem(
            fixed = linkedFixed.takeIf { !keepsShare },
            requestedMode = r.allocationMode,
            requestedSpreadCount = r.spreadMonthsCount
        )
        val savingsGoalId = r.savingsGoalId.takeIf { type == TransactionType.INCOME && fixedId == null }
        // Back payment of an income for several months (savings-goal incomes stay in their month)
        val isIncomeBackPay = type == TransactionType.INCOME &&
            r.allocationMode == ExpenseAllocationMode.CUSTOM_RANGE &&
            savingsGoalId == null
        val isSpread = (type == TransactionType.EXPENSE && fixedAllocMode != ExpenseAllocationMode.SINGLE_MONTH) || isIncomeBackPay

        // A manual cash deposit is marked in the purpose of a typed income on a non-cash account
        val wasManualCashDepositBefore = existing?.let(CashDepositMatcher::hasManualCashDepositMarker) == true
        val canMarkCashDeposit = type == TransactionType.INCOME &&
            existing?.externalHash.isNullOrBlank() &&
            accountsById[accountId]?.let(CashDepositMatcher::isCashAccount) != true
        val newlyMarkedManualCashDeposit = canMarkCashDeposit && r.isManualCashDeposit && !wasManualCashDepositBefore

        val tx = TransactionEntity(
            id = existing?.id ?: 0L,
            merchantName = cleanName,
            rawPurpose = bookingPurpose(r, isShare && !keepsShare, canMarkCashDeposit, wasManualCashDepositBefore, split),
            amountCents = mainCents,
            type = type,
            yearMonth = r.yearMonth,
            dayOfMonth = day,
            dateKey = DateUtils.makeDateKey(r.yearMonth, day),
            accountId = accountId,
            categoryId = categoryId,
            fixedItemId = fixedId,
            allocationMode = when {
                type == TransactionType.EXPENSE -> fixedAllocMode
                isIncomeBackPay -> ExpenseAllocationMode.CUSTOM_RANGE
                else -> ExpenseAllocationMode.SINGLE_MONTH
            },
            spreadStartYearMonth = r.spreadStartYearMonth?.takeIf { isSpread } ?: r.yearMonth,
            spreadMonthsCount = when {
                type == TransactionType.EXPENSE -> fixedSpreadCount
                isIncomeBackPay -> r.spreadMonthsCount.coerceIn(1, 60)
                else -> 1
            },
            incomeAllocationScope = when {
                fixedId != null -> IncomeAllocationScope.MONTHLY
                savingsGoalId != null -> IncomeAllocationScope.SAVINGS_GOAL
                r.incomeAllocationScope == IncomeAllocationScope.SAVINGS_GOAL -> IncomeAllocationScope.MONTHLY
                else -> r.incomeAllocationScope
            },
            externalHash = existing?.externalHash?.takeUnless { isShare && !keepsShare && fixedId == existing.fixedItemId },
            linkedRefundTxId = recognized.linkedRefundTxId.takeIf { type == TransactionType.REFUND },
            refundTargetYearMonth = r.refundTargetYearMonth.takeIf {
                type == TransactionType.REFUND && !it.isNullOrBlank() && it != r.yearMonth
            },
            isAutoGeneratedFixed = existing?.isAutoGeneratedFixed == true && (keepsShare || !isShare),
            isHidden = existing?.isHidden ?: false,
            isCategoryManual = isCategoryManual(r, categoryId),
            transferAccountId = transferAccountId,
            isTransferReviewed = !newlyMarkedManualCashDeposit && (
                existing?.isTransferReviewed == true ||
                    existing?.type == TransactionType.TRANSFER ||
                    type == TransactionType.TRANSFER
                ),
            savingsGoalId = savingsGoalId,
            splitParentTxId = existing?.splitParentTxId,
            costOfIncomeTxId = existing?.costOfIncomeTxId?.takeIf { type == TransactionType.EXPENSE && fixedId == null },
            createdAt = existing?.createdAt ?: System.currentTimeMillis()
        )
        return ResolvedBooking(tx, linkedFixed, split, isIncomeBackPay)
    }

    /**
     * "Als neuen Fixposten anlegen" or "Fixposten-Betrag anpassen" of the dialog. Returns the Fixposten the booking is
     * linked to (the new one, or the one chosen in the dialog).
     */
    private suspend fun createOrAdjustFixedItem(
        r: TransactionSaveRequest,
        accountId: Long,
        day: Int,
        mainCents: Long,
        undo: SaveUndoLog
    ): Long? {
        if (!r.createNewFixedItemTitle.isNullOrBlank()) {
            val newFixed = FixedItemEntity(
                title = r.createNewFixedItemTitle.trim(),
                type = if (r.type == TransactionType.INCOME) FixedItemType.INCOME else FixedItemType.EXPENSE,
                amountCents = mainCents,
                interval = BillingInterval.ANNUAL,
                dayOfMonth = day,
                categoryId = r.categoryId,
                accountId = accountId,
                isContract = false,
                startYearMonth = minOf(r.yearMonth, DateUtils.currentYearMonth())
            )
            val id = repository.upsertFixedItem(newFixed)
            undo.createdFixed = newFixed.copy(id = id)
            return id
        }
        val fixedId = r.fixedItemId ?: return null
        val newAmount = r.fixedItemAdjustmentCents ?: return fixedId
        val target = repository.getFixedItemsOnce().firstOrNull { it.id == fixedId } ?: return fixedId
        undo.fixedSnapshots.putIfAbsent(target.id, target)
        val adjusted = target.copy(amountCents = newAmount)
        repository.upsertFixedItem(adjusted)
        // Otherwise e.g. the November auto-booking keeps the old amount after adjusting it via October
        undo.syncedPlaceholders = transactionHelpers.syncAutoPlaceholders(adjusted, exceptTxId = r.existing?.id)
        return fixedId
    }

    /**
     * A new income typed by hand may be recognised: Trade Republic interest gets "Zinsen", an Amazon / AliExpress
     * payment becomes a refund of the latest matching purchase, and money from the same PayPal sender a second time
     * goes to "Freizeit" (together with the earlier uncategorized ones).
     */
    private suspend fun recognizeNewIncome(
        r: TransactionSaveRequest,
        accountId: Long,
        merchantName: String,
        mainCents: Long,
        fixedId: Long?,
        undo: SaveUndoLog
    ): Recognition {
        val asTyped = Recognition(r.type, r.categoryId.takeUnless { r.type == TransactionType.TRANSFER }, r.linkedRefundTxId)
        if (r.existing != null || r.type != TransactionType.INCOME || r.isManualCashDeposit) return asTyped

        val allTx = repository.getAllTransactionsOnce()
        val account = repository.getAccountsOnce().firstOrNull { it.id == accountId }
        val categories = repository.getCategoriesOnce()
        val isTrInterest = account != null && MerchantNameExtractor.isTradeRepublicInterest(
            sourceAccountName = account.name,
            merchantOrCounterparty = merchantName,
            rawPurpose = r.rawPurpose,
            signedCents = mainCents
        )
        if (isTrInterest) {
            val zinsenId = categories.firstOrNull { it.name.equals("Zinsen", ignoreCase = true) }?.id
            return asTyped.copy(categoryId = asTyped.categoryId ?: zinsenId)
        }
        if (r.savingsGoalId == null && MerchantNameExtractor.isAutoRefundMerchant(merchantName, "${r.merchantInput} ${r.rawPurpose}")) {
            // A refund can only belong to a purchase made before it
            val dateKey = DateUtils.makeDateKey(r.yearMonth, r.dayOfMonth.coerceIn(1, DateUtils.daysInMonth(r.yearMonth)))
            val matchedExpense = allTx
                .filter {
                    it.type == TransactionType.EXPENSE &&
                        !it.isAutoGeneratedFixed &&
                        !it.isHidden &&
                        it.dateKey <= dateKey &&
                        it.merchantName.equals(merchantName, ignoreCase = true) &&
                        it.amountCents >= mainCents
                }
                .maxByOrNull { it.dateKey }
            return Recognition(
                type = TransactionType.REFUND,
                categoryId = asTyped.categoryId ?: matchedExpense?.categoryId,
                linkedRefundTxId = asTyped.linkedRefundTxId ?: matchedExpense?.id
            )
        }
        if (account == null || !account.name.contains("paypal", ignoreCase = true) || fixedId != null) return asTyped

        // PayPal rule: >= 2x from the same person on PayPal -> Freizeit & Sport
        val previousFromSameSender = allTx.filter {
            it.accountId == accountId &&
                it.type == TransactionType.INCOME &&
                it.merchantName.equals(merchantName, ignoreCase = true)
        }
        if (previousFromSameSender.isEmpty()) return asTyped
        val freizeitId = categories.firstOrNull { it.name.contains("freizeit", ignoreCase = true) }?.id ?: return asTyped
        val uncategorizedEarlier = previousFromSameSender.filter { it.categoryId == null }
        if (uncategorizedEarlier.isNotEmpty()) {
            undo.retroPayPal = uncategorizedEarlier
            uncategorizedEarlier.forEach { oldTx -> repository.upsertTransaction(oldTx.copy(categoryId = freizeitId)) }
        }
        return asTyped.copy(categoryId = asTyped.categoryId ?: freizeitId)
    }

    /**
     * Target account of a transfer: the chosen one, the previous one or the PayPal account. A transfer without a
     * (different) target account is an expense. Returns the final type and target.
     */
    private suspend fun resolveTransferTarget(
        r: TransactionSaveRequest,
        type: String,
        accountId: Long,
        undo: SaveUndoLog
    ): Pair<String, Long?> {
        if (type != TransactionType.TRANSFER) return type to null
        val existing = r.existing
        // The receiving side of a transfer has no target of its own and stays the receiving side
        val isUnchangedCounterpart = existing?.isTransferCounterpart == true &&
            existing.accountId == accountId &&
            r.transferAccountId == null
        if (isUnchangedCounterpart) return TransactionType.TRANSFER to null

        val rawTargetId = r.transferAccountId
            ?: existing?.transferAccountId
            ?: PayPalTransferMatcher.findPayPalAccount(repository.getAccountsOnce())?.id
        val targetId = rawTargetId
            ?.let { transactionHelpers.ensureAccountId(it, undo.createdAccounts) }
            ?.takeIf { it != accountId }
            ?: return TransactionType.EXPENSE to null
        return TransactionType.TRANSFER to targetId
    }

    /** Default title of a transfer without a name: cash withdrawal, cash deposit or transfer between accounts. */
    private fun defaultTransferTitle(from: AccountEntity?, to: AccountEntity?): String {
        val fromCash = from?.let(CashDepositMatcher::isCashAccount) == true
        val toCash = to?.let(CashDepositMatcher::isCashAccount) == true
        return when {
            toCash && !fromCash -> "Geld abheben"
            fromCash && !toCash -> "Bareinzahlung"
            else -> "Umbuchung"
        }
    }

    /** A category chosen for this booking only is "manual"; one remembered as merchant rule is not. */
    private fun isCategoryManual(r: TransactionSaveRequest, categoryId: Long?): Boolean = when {
        categoryId == null -> false
        r.rememberMerchantRule -> false
        r.existing == null -> true
        r.existing.categoryId != categoryId -> true
        else -> r.existing.isCategoryManual
    }

    /** The purpose text with the manual cash deposit marker and the split note. */
    private fun bookingPurpose(
        r: TransactionSaveRequest,
        becomesRealPayment: Boolean,
        canMarkCashDeposit: Boolean,
        wasManualCashDepositBefore: Boolean,
        split: TransactionSplitSpec?
    ): String {
        // A monthly share turned into the real payment drops the "monatlicher Anteil" text
        var purpose = if (becomesRealPayment) "" else r.rawPurpose.ifBlank { r.existing?.rawPurpose.orEmpty() }
        if (canMarkCashDeposit) {
            purpose = CashDepositMatcher.withManualCashDepositMarker(purpose, r.isManualCashDeposit)
        } else if (wasManualCashDepositBefore) {
            purpose = CashDepositMatcher.withManualCashDepositMarker(purpose, false)
        }
        if (split != null) {
            purpose = CashDepositMatcher.appendSplitNote(
                rawPurpose = purpose,
                currentBeforeSplitCents = r.amountCents,
                newlySplitCents = split.splitAmountCents
            )
        }
        return purpose
    }

    // --- Phase 2: follow-up changes after storing the booking ---

    /** Stores the part split off the booking ("Teil einer Buchung ändern / aufteilen") as its own booking. */
    private suspend fun saveSplitPart(
        r: TransactionSaveRequest,
        booking: ResolvedBooking,
        split: TransactionSplitSpec,
        savedId: Long,
        undo: SaveUndoLog
    ) {
        val main = booking.tx
        val partPurpose = "Teilbetrag von ${main.merchantName} (${CurrencyUtils.formatEuro(r.amountCents)})"
        val part = if (split.splitType == TransactionType.TRANSFER) {
            val otherAccountId = split.splitTransferTargetAccountId
                ?.let { transactionHelpers.ensureAccountId(it, undo.createdAccounts) }
                ?.takeIf { it != main.accountId }
            val accountsById = repository.getAccountsOnce().associateBy { it.id }
            // Money coming in: the part came from the other account; money going out: it goes there
            val isIncomingMain = main.type == TransactionType.INCOME || main.type == TransactionType.REFUND
            val fromId = if (isIncomingMain && otherAccountId != null) otherAccountId else main.accountId
            val toId = if (isIncomingMain && otherAccountId != null) main.accountId else otherAccountId
            TransactionEntity(
                merchantName = split.splitMerchantName.trim()
                    .ifBlank { defaultTransferTitle(accountsById[fromId], toId?.let { accountsById[it] }) },
                rawPurpose = partPurpose,
                amountCents = split.splitAmountCents,
                type = TransactionType.TRANSFER,
                yearMonth = main.yearMonth,
                dayOfMonth = main.dayOfMonth,
                dateKey = main.dateKey,
                accountId = fromId,
                categoryId = null,
                transferAccountId = toId,
                isTransferReviewed = true
            )
        } else {
            val partCategory = split.splitCategoryId?.let { id -> repository.getCategoriesOnce().firstOrNull { it.id == id } }
            val partIncomeScope = if (
                split.splitType == TransactionType.INCOME &&
                partCategory?.isIncome == true &&
                partCategory.budgetPeriod == BudgetPeriod.ANNUAL
            ) {
                IncomeAllocationScope.ANNUAL
            } else {
                IncomeAllocationScope.MONTHLY
            }
            TransactionEntity(
                merchantName = split.splitMerchantName.trim().ifBlank { main.merchantName },
                rawPurpose = partPurpose,
                amountCents = split.splitAmountCents,
                type = split.splitType,
                yearMonth = main.yearMonth,
                dayOfMonth = main.dayOfMonth,
                dateKey = main.dateKey,
                accountId = main.accountId,
                categoryId = split.splitCategoryId,
                incomeAllocationScope = partIncomeScope,
                isCategoryManual = split.splitCategoryId != null
            )
        }
        // The part belongs to the money of the booking: splitting an old one must not move the balance
        val account = repository.getAccountsOnce().firstOrNull { it.id == main.accountId }
        undo.createdSplitTxId = repository.upsertTransaction(
            part.copy(splitParentTxId = savedId, createdAt = AccountBalanceCalculations.storedAtForPartOf(main, account))
        )
    }

    /** Costs linked to the income (only a variable income keeps them). Returns the changed expenses. */
    private suspend fun relinkIncomeCosts(
        r: TransactionSaveRequest,
        saved: TransactionEntity
    ): List<Pair<TransactionEntity, TransactionEntity>> = when {
        saved.type == TransactionType.INCOME && saved.fixedItemId == null ->
            r.linkedCostExpenseIds?.let { transactionHelpers.relinkIncomeCosts(saved.id, it.toSet()) }.orEmpty()
        r.existing?.type == TransactionType.INCOME -> transactionHelpers.relinkIncomeCosts(saved.id, emptySet())
        else -> emptyList()
    }

    /**
     * Still the same side of the same transfer (only amount, date or the paying account changed): the other side keeps
     * its role and follows the amount. Releasing it would create money on one account or lose it on the other. Any
     * other change releases the other side. Returns its previous state for undo.
     */
    private suspend fun updateTransferPartner(existing: TransactionEntity?, tx: TransactionEntity): TransactionEntity? {
        if (existing == null) return null
        val keepsTransferRole = existing.type == TransactionType.TRANSFER &&
            tx.type == TransactionType.TRANSFER &&
            if (existing.isTransferCounterpart) {
                existing.accountId == tx.accountId && tx.transferAccountId == null
            } else {
                existing.transferAccountId == tx.transferAccountId
            }
        if (keepsTransferRole) {
            if (existing.amountCents == tx.amountCents) return null
            return transferActions.resizeTransferPartner(existing, tx.amountCents)
        }
        val changed = existing.type != tx.type || existing.transferAccountId != tx.transferAccountId ||
            existing.accountId != tx.accountId || existing.amountCents != tx.amountCents
        return if (changed) transferActions.releaseTransferPartner(existing) else null
    }

    /**
     * A real booking of a Fixposten replaces the auto-booking of its month, optionally links all bookings of the
     * merchant ("für alle Buchungen"), and moves the Fixposten's planned day. Returns the new planned day, if changed.
     */
    private suspend fun linkToFixedItem(
        r: TransactionSaveRequest,
        booking: ResolvedBooking,
        savedId: Long,
        undo: SaveUndoLog,
        affectedMonths: MutableSet<String>
    ): Int? {
        val tx = booking.tx
        val fixedId = tx.fixedItemId ?: return null
        if (tx.isAutoGeneratedFixed) return null

        // Remove duplicate auto-generated placeholder for this Fixposten in this month
        transactionHelpers.removeAutoPlaceholdersForFixed(fixedId, r.yearMonth, tx.type, undo.deletedAutoPlaceholders)
        if (r.applyFixedRuleToAll && tx.merchantName.isNotBlank()) {
            linkMerchantToFixedItem(booking, fixedId, savedId, undo, affectedMonths)
        }
        // Automatically update Fixposten's planned dayOfMonth from the chronologically latest real booking
        return transactionHelpers.syncFixedItemDayOfMonth(fixedId, undo.fixedSnapshots)
    }

    /** Permanently links all recurring bookings of this merchant to the Fixposten, via a merchant rule. */
    private suspend fun linkMerchantToFixedItem(
        booking: ResolvedBooking,
        fixedId: Long,
        savedId: Long,
        undo: SaveUndoLog,
        affectedMonths: MutableSet<String>
    ) {
        val linkedFixed = booking.linkedFixed
        val already = findRule(booking.tx.merchantName)
        val rule = fixedLinkRule(booking, fixedId, already)
        storeRule(rule, already, undo)

        val matching = merchantBookingsForFixed(booking, fixedId, savedId, rule, repository.getAllTransactionsOnce())
        for ((other, nextCategoryId) in matching) {
            if (other.fixedItemId != fixedId || other.categoryId != nextCategoryId) {
                undo.retroFixedUpdated.add(other)
                val (otherMode, otherCount) = transactionHelpers.resolveAllocationForFixedItem(
                    fixed = linkedFixed,
                    requestedMode = other.allocationMode,
                    requestedSpreadCount = other.spreadMonthsCount
                )
                repository.upsertTransaction(
                    other.copy(
                        fixedItemId = fixedId,
                        categoryId = nextCategoryId,
                        allocationMode = if (other.type == TransactionType.EXPENSE) otherMode else other.allocationMode,
                        spreadMonthsCount = if (other.type == TransactionType.EXPENSE) otherCount else other.spreadMonthsCount,
                        incomeAllocationScope = if (other.type == TransactionType.INCOME) IncomeAllocationScope.MONTHLY else other.incomeAllocationScope
                    )
                )
                affectedMonths.add(other.yearMonth)
            }
            transactionHelpers.removeAutoPlaceholdersForFixed(fixedId, other.yearMonth, other.type, undo.deletedAutoPlaceholders)
        }
    }

    /** The merchant rule "für alle Buchungen" stores: it links the merchant of the booking to the Fixposten. */
    private fun fixedLinkRule(booking: ResolvedBooking, fixedId: Long, already: MerchantRuleEntity?) = ruleFor(
        booking.tx.merchantName, already,
        categoryId = booking.tx.categoryId ?: booking.linkedFixed?.categoryId ?: already?.categoryId ?: 0L,
        linkedFixedItemId = fixedId
    )

    /**
     * Other real bookings of the merchant that "für alle Buchungen" links to the Fixposten, each with the category it
     * gets then (a category the user set by hand on that booking stays).
     */
    private fun merchantBookingsForFixed(
        booking: ResolvedBooking,
        fixedId: Long,
        savedId: Long,
        rule: MerchantRuleEntity,
        all: List<TransactionEntity>
    ): List<Pair<TransactionEntity, Long?>> {
        val tx = booking.tx
        val linkedFixed = booking.linkedFixed
        val merchantKey = tx.merchantName.trim().lowercase()
        return all.filter { other ->
            other.id != savedId &&
                !other.isAutoGeneratedFixed &&
                other.type == tx.type &&
                (linkedFixed == null || other.fixedItemId == fixedId ||
                    CsvFixedItemMatching.isPlausibleFixedAmount(linkedFixed, other.amountCents)) &&
                (other.merchantName.trim().lowercase() == merchantKey ||
                    CsvMerchantRuleMatching.matchesMerchantRule(other.merchantName, other.rawPurpose, rule))
        }.map { other ->
            val keepManualCat = other.isCategoryManual && other.categoryId != null
            other to if (keepManualCat) other.categoryId else tx.categoryId ?: other.categoryId ?: linkedFixed?.categoryId
        }
    }

    /**
     * Only update the merchant rule and retroactively sync other bookings when the user explicitly opted into
     * "Kategorie für diesen Anbieter merken" – single-booking manual edits stay isolated and manually assigned
     * bookings are never overwritten.
     */
    private suspend fun learnMerchantRule(
        r: TransactionSaveRequest,
        tx: TransactionEntity,
        savedId: Long,
        undo: SaveUndoLog,
        affectedMonths: MutableSet<String>
    ) {
        val categoryId = tx.categoryId ?: return
        val cleanName = tx.merchantName
        if (!r.rememberMerchantRule || cleanName.isBlank() || MerchantNameExtractor.isGenericTechnicalLabel(cleanName)) return

        val category = repository.getCategoriesOnce().firstOrNull { it.id == categoryId }
        // "Für alle Buchungen" of a Fixposten has stored the rule already
        val ruleSavedByFixedLink = undo.prevRule != null || undo.createdRule != null
        if (!ruleSavedByFixedLink) {
            val already = findRule(cleanName)
            storeRule(ruleFor(cleanName, already, categoryId, linkedFixedItemId = already?.linkedFixedItemId), already, undo)
        }

        val merchantKey = cleanName.trim().lowercase()
        val alreadyFixedIds = undo.retroFixedUpdated.map { it.id }.toSet()
        val otherMerchantBookings = repository.getAllTransactionsOnce().filter { other ->
            other.id != savedId &&
                other.id !in alreadyFixedIds &&
                !other.isAutoGeneratedFixed &&
                !(other.isCategoryManual && other.categoryId != null) &&
                transactionHelpers.isCompatibleTypeForCategorySync(tx.type, other.type) &&
                other.merchantName.trim().lowercase() == merchantKey &&
                other.categoryId != categoryId
        }
        for (other in otherMerchantBookings) {
            undo.retroCategoryUpdated.add(other)
            repository.upsertTransaction(
                other.copy(
                    categoryId = categoryId,
                    incomeAllocationScope = transactionHelpers.incomeScopeInCategory(other, category)
                )
            )
            affectedMonths.add(other.yearMonth)
        }
    }

    private suspend fun findRule(merchantName: String): MerchantRuleEntity? =
        repository.getMerchantRulesOnce().firstOrNull { it.pattern.equals(merchantName, ignoreCase = true) }

    /** The rule for [merchantName]: the [already] stored one keeps its id, pattern and display name. */
    private fun ruleFor(
        merchantName: String,
        already: MerchantRuleEntity?,
        categoryId: Long,
        linkedFixedItemId: Long?
    ) = MerchantRuleEntity(
        id = already?.id ?: 0L,
        pattern = already?.pattern ?: merchantName,
        displayNameOverride = already?.displayNameOverride?.ifBlank { merchantName } ?: merchantName,
        categoryId = categoryId,
        linkedFixedItemId = linkedFixedItemId
    )

    private suspend fun storeRule(rule: MerchantRuleEntity, already: MerchantRuleEntity?, undo: SaveUndoLog) {
        undo.prevRule = already
        val savedRuleId = repository.upsertMerchantRule(rule)
        if (already == null) undo.createdRule = rule.copy(id = savedRuleId)
    }

    /** Refunds linked to an expense whose category changed move along with it. */
    private suspend fun moveLinkedRefunds(
        existing: TransactionEntity?,
        tx: TransactionEntity,
        undo: SaveUndoLog,
        affectedMonths: MutableSet<String>
    ) {
        if (existing != null && existing.type == TransactionType.EXPENSE && tx.type == TransactionType.EXPENSE) {
            undo.movedRefunds += transactionActions.moveLinkedRefundsWithExpense(existing, tx.categoryId)
        }
        val retroUpdated = undo.retroFixedUpdated + undo.retroCategoryUpdated
        if (retroUpdated.isNotEmpty()) {
            val currentById = repository.getAllTransactionsOnce().associateBy { it.id }
            retroUpdated.forEach { before ->
                undo.movedRefunds += transactionActions.moveLinkedRefundsWithExpense(before, currentById[before.id]?.categoryId)
            }
        }
        undo.movedRefunds.forEach { affectedMonths.add(BookingImpactCalculations.effectiveRefundYearMonth(it)) }
    }

    /** A back payment linked to a Fixposten replaces the auto-bookings of every month it covers. */
    private suspend fun replaceBackPayPlaceholders(
        booking: ResolvedBooking,
        undo: SaveUndoLog,
        affectedMonths: MutableSet<String>
    ) {
        val fixedId = booking.tx.fixedItemId ?: return
        if (!booking.isIncomeBackPay) return
        val spread = BookingImpactCalculations.incomeSpread(booking.tx) ?: return
        BookingImpactCalculations.spreadMonths(spread).forEach { ym ->
            transactionHelpers.removeAutoPlaceholdersForFixed(fixedId, ym, TransactionType.INCOME, undo.deletedAutoPlaceholders)
            affectedMonths.add(ym)
        }
    }

    /** If an existing booking was unlinked from a previous Fixposten, re-sync that old Fixposten's day. */
    private suspend fun resyncPreviousFixedItem(existing: TransactionEntity?, fixedId: Long?, undo: SaveUndoLog) {
        val previousFixedId = existing?.fixedItemId ?: return
        if (previousFixedId != fixedId) {
            transactionHelpers.syncFixedItemDayOfMonth(previousFixedId, undo.fixedSnapshots)
        }
    }

    private fun undoLabel(
        existing: TransactionEntity?,
        cleanName: String,
        split: TransactionSplitSpec?,
        updatedDayOfMonth: Int?,
        undo: SaveUndoLog
    ) = buildString {
        append(if (existing == null) "Buchung „$cleanName“ gespeichert" else "Buchung „$cleanName“ aktualisiert")
        if (split != null) {
            append(" · ${CurrencyUtils.formatEuro(split.splitAmountCents)} abgetrennt")
        }
        if (undo.retroCategoryUpdated.isNotEmpty()) {
            append(" · ${undo.retroCategoryUpdated.size} weitere Buchungen aktualisiert")
        }
        if (undo.retroFixedUpdated.isNotEmpty()) {
            append(" · ${undo.retroFixedUpdated.size} weitere mit Fixposten verknüpft")
        }
        if (updatedDayOfMonth != null) {
            append(" · Plantag auf $updatedDayOfMonth. aktualisiert")
        }
        if (undo.movedRefunds.isNotEmpty()) {
            append(" · Kategorie")
            append(transactionActions.linkedRefundsSuffix(undo.movedRefunds.size).replaceFirst(" und", ""))
            append(" angepasst")
        }
    }

    /** Everything one save changed besides the booking itself, to put it back in one undo step. */
    private inner class SaveUndoLog {
        val createdAccounts = mutableListOf<AccountEntity>()
        var createdFixed: FixedItemEntity? = null
        val fixedSnapshots = mutableMapOf<Long, FixedItemEntity>()
        var syncedPlaceholders = emptyList<TransactionEntity>()
        var retroPayPal = emptyList<TransactionEntity>()
        var createdSplitTxId: Long? = null
        var costLinkChanges = emptyList<Pair<TransactionEntity, TransactionEntity>>()
        var goalSnapshots = emptyList<SavingsGoalEntity>()
        var releasedPartner: TransactionEntity? = null
        val deletedAutoPlaceholders = mutableListOf<TransactionEntity>()
        val retroFixedUpdated = mutableListOf<TransactionEntity>()
        val retroCategoryUpdated = mutableListOf<TransactionEntity>()
        var prevRule: MerchantRuleEntity? = null
        var createdRule: MerchantRuleEntity? = null
        val movedRefunds = mutableListOf<TransactionEntity>()
        var lentMoney: LentMoneyRepayments.Undo? = null

        suspend fun revert(existing: TransactionEntity?, savedId: Long) {
            movedRefunds.forEach { repository.upsertTransaction(it) }
            lentMoney?.revert()
            costLinkChanges.forEach { (previous, _) -> repository.upsertTransaction(previous) }
            createdSplitTxId?.let { repository.deleteTransactionById(it) }
            if (existing == null) {
                repository.deleteTransactionById(savedId)
            } else {
                repository.upsertTransaction(existing)
            }
            releasedPartner?.let { repository.upsertTransaction(it) }
            syncedPlaceholders.forEach { repository.upsertTransaction(it) }
            retroPayPal.forEach { repository.upsertTransaction(it) }
            retroFixedUpdated.forEach { repository.upsertTransaction(it) }
            retroCategoryUpdated.forEach { repository.upsertTransaction(it) }
            deletedAutoPlaceholders.forEach { repository.upsertTransaction(it) }
            val previousRule = prevRule
            val newRule = createdRule
            if (previousRule != null) {
                repository.upsertMerchantRule(previousRule)
            } else if (newRule != null) {
                repository.deleteMerchantRule(newRule)
            }
            createdFixed?.let { repository.deleteFixedItem(it) }
            fixedSnapshots.values.forEach { repository.upsertFixedItem(it) }
            goalSnapshots.forEach { repository.upsertSavingsGoal(it) }
            createdAccounts.forEach { repository.deleteAccount(it) }
        }
    }
}
