package com.example.domain

import com.example.data.model.AccountEntity
import com.example.data.model.ExpenseAllocationMode
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.model.isTransferCounterpart
import kotlin.math.abs

/**
 * Finds money the user moved between two own accounts that are both imported (checking account <-> broker, payouts
 * from PayPal to the bank). Both sides are in the app, so they looked like an expense and an income.
 */
object OwnTransferMatcher {

    data class TransferPair(val outgoing: TransactionEntity, val incoming: TransactionEntity)

    /**
     * [certain] pairs are visible on both accounts. [hidden] pairs were (partly) hidden by the user – hidden bookings
     * don't count in the balances, so the balances of both accounts are off by the amount.
     */
    data class Result(
        val certain: List<TransferPair> = emptyList(),
        val hidden: List<TransferPair> = emptyList()
    )

    /** Banks book both sides on the same day, around holidays a few days apart. */
    private const val MAX_DAYS_BETWEEN_SIDES = 4

    /** Purpose of a transfer side the app booked itself because the account's own statement isn't there yet. */
    const val ADDED_SIDE_MARKER = "Live-Umbuchung"
    private const val PAYPAL_WITHDRAWAL_TEXT = "eingeleitete Abbuchung"

    /**
     * Account name pattern to the BIC or German bank code (BLZ) by which the other side shows this bank.
     * "ing" only as a word of its own: "DKB Banking" or "Spending" are no ING accounts.
     */
    private val bankMarkers = listOf(
        Regex("commerz", RegexOption.IGNORE_CASE) to Regex("COBADE|DE\\d{2} ?\\d{3}4\\d{4}\\d{10}"),
        Regex("trade republic", RegexOption.IGNORE_CASE) to Regex("TRBKDEBB|DE\\d{2} ?10012345\\d{10}"),
        Regex("(?<!\\p{L})ing(?!\\p{L})", RegexOption.IGNORE_CASE) to Regex("INGDDEFF|DE\\d{2} ?50010517\\d{10}"),
        Regex("dkb", RegexOption.IGNORE_CASE) to Regex("BYLADEM1001|DE\\d{2} ?12030000\\d{10}"),
        Regex("n26", RegexOption.IGNORE_CASE) to Regex("NTSBDEB1|DE\\d{2} ?10011001\\d{10}")
    )
    private val whitespace = Regex("\\s")

    fun analyze(accounts: List<AccountEntity>, transactions: List<TransactionEntity>): Result {
        if (accounts.size < 2) return Result()
        val accountById = accounts.associateBy { it.id }
        val paypalId = PayPalTransferMatcher.findPayPalAccount(accounts)?.id
        val candidates = transactions.filter { isCandidate(it) && it.accountId in accountById }
        val openIncomings = candidates.filter { it.type == TransactionType.INCOME }.toMutableList()

        val pairs = candidates
            .filter { it.type == TransactionType.EXPENSE }
            .sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
            .mapNotNull { outgoing ->
                openIncomings
                    .filter {
                        it.accountId != outgoing.accountId && it.amountCents == outgoing.amountCents &&
                            daysBetween(it, outgoing) <= MAX_DAYS_BETWEEN_SIDES &&
                            isOwnTransfer(outgoing, it, accountById, paypalId)
                    }
                    .minWithOrNull(compareBy<TransactionEntity> { daysBetween(it, outgoing) }.thenBy { it.isHidden != outgoing.isHidden })
                    ?.let { incoming ->
                        openIncomings.remove(incoming)
                        TransferPair(outgoing, incoming)
                    }
            }
        val (hidden, certain) = pairs.partition { it.outgoing.isHidden || it.incoming.isHidden }
        return Result(certain, hidden)
    }

    /** Both sides as transfer: the outgoing one moves the money, the incoming one stays visible but counts nothing. */
    fun toTransfers(pair: TransferPair): List<TransactionEntity> = listOf(
        pair.outgoing.copy(
            type = TransactionType.TRANSFER, transferAccountId = pair.incoming.accountId, isHidden = false
        ),
        pair.incoming.copy(type = TransactionType.TRANSFER, transferAccountId = null, isHidden = false)
    )

    /**
     * A transfer of which only one account has the booking so far ([original]). [updated] is that booking as a
     * transfer; [addedSending] is the missing sending side, null when [original] itself is the sending side.
     */
    data class OneSidedTransfer(
        val original: TransactionEntity,
        val updated: TransactionEntity,
        val addedSending: TransactionEntity?
    )

    /**
     * Transfers of which only one side is imported, e.g. money from the broker that the bank connection delivers
     * days before the broker's CSV. Without this the money would be an income and the other account would never
     * change. Certain only if the booking names the bank of exactly one other own account and the name on it is the
     * user's own, i.e. already stands on an earlier transfer between the two accounts: a friend can use the same bank.
     */
    fun findOneSidedTransfers(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>
    ): List<OneSidedTransfer> {
        if (accounts.size < 2) return emptyList()
        val accountById = accounts.associateBy { it.id }
        val paired = receivingRowsOf(transactions.filter { !it.isHidden })
        val openTransfers = transactions.filter {
            !it.isHidden && it.type == TransactionType.TRANSFER && it.transferAccountId != null && !paired.containsKey(it)
        }
        return transactions.mapNotNull { tx ->
            val isIncoming = tx.type == TransactionType.INCOME
            if (tx.isHidden || !isCandidate(tx) || tx.externalHash.isNullOrBlank()) return@mapNotNull null
            if (!isIncoming && tx.type != TransactionType.EXPENSE) return@mapNotNull null
            val account = accountById[tx.accountId] ?: return@mapNotNull null
            val other = accounts.singleOrNull { it.id != account.id && mentionsBank(tx, it) } ?: return@mapNotNull null
            if (normalizedName(tx.merchantName) !in ownNames(account, other, transactions)) return@mapNotNull null
            if (hasOtherSide(tx, isIncoming, account, other, transactions, openTransfers)) return@mapNotNull null
            if (isIncoming) {
                OneSidedTransfer(
                    original = tx,
                    updated = tx.copy(type = TransactionType.TRANSFER, transferAccountId = null, categoryId = null),
                    addedSending = addedSendingSide(tx, account, other)
                )
            } else {
                OneSidedTransfer(
                    original = tx,
                    updated = tx.copy(type = TransactionType.TRANSFER, transferAccountId = other.id, categoryId = null),
                    addedSending = null
                )
            }
        }
    }

    /** Names on the known transfers between the two accounts, as far as they show the bank of the other account. */
    private fun ownNames(a: AccountEntity, b: AccountEntity, transactions: List<TransactionEntity>): Set<String> =
        transactions.filter { tx ->
            tx.type == TransactionType.TRANSFER && when (tx.accountId) {
                a.id -> (tx.transferAccountId == null || tx.transferAccountId == b.id) && mentionsBank(tx, b)
                b.id -> (tx.transferAccountId == null || tx.transferAccountId == a.id) && mentionsBank(tx, a)
                else -> false
            }
        }.mapTo(HashSet()) { normalizedName(it.merchantName) } - ""

    /** The other account already has a booking that can be the other side – also one the user hid or decided on. */
    private fun hasOtherSide(
        tx: TransactionEntity,
        isIncoming: Boolean,
        account: AccountEntity,
        other: AccountEntity,
        transactions: List<TransactionEntity>,
        openTransfers: List<TransactionEntity>
    ): Boolean {
        fun fits(it: TransactionEntity) =
            it.accountId == other.id && it.amountCents == tx.amountCents && daysBetween(it, tx) <= MAX_DAYS_BETWEEN_SIDES
        if (isIncoming && openTransfers.any { fits(it) && it.transferAccountId == account.id }) return true
        val otherType = if (isIncoming) TransactionType.EXPENSE else TransactionType.INCOME
        return transactions.any {
            it.type == otherType && !it.isAutoGeneratedFixed && fits(it) &&
                (normalizedName(it.merchantName) == normalizedName(tx.merchantName) || mentionsBank(it, account))
        }
    }

    /**
     * The booking missing on the sending account. The money left it no later than it arrived: a real balance typed on
     * a later day already contains it, whenever the arrival was imported ([AccountBalanceCalculations.countsAfterAnchor]).
     */
    fun addedSendingSide(
        incoming: TransactionEntity,
        account: AccountEntity,
        sender: AccountEntity,
        merchantName: String = incoming.merchantName
    ) =
        TransactionEntity(
            merchantName = merchantName,
            rawPurpose = "$ADDED_SIDE_MARKER → ${account.name} · ergänzt, weil bisher nur der Eingang vorliegt",
            amountCents = incoming.amountCents,
            type = TransactionType.TRANSFER,
            yearMonth = incoming.yearMonth,
            dayOfMonth = incoming.dayOfMonth,
            dateKey = incoming.dateKey,
            accountId = sender.id,
            transferAccountId = account.id,
            isTransferReviewed = true,
            createdAt = minOf(incoming.createdAt, DateUtils.endOfDayMillis(incoming.dateKey))
        )

    /** Booked by the app itself as the missing side of a transfer and not confirmed by a statement yet. */
    fun isAddedSide(tx: TransactionEntity): Boolean =
        tx.type == TransactionType.TRANSFER && tx.externalHash.isNullOrBlank() &&
            tx.rawPurpose.contains(ADDED_SIDE_MARKER, ignoreCase = true)

    /**
     * The stored receiving side ([isTransferCounterpart]) of each sending transfer in [transactions], paired so that balances, matching and editing use the same pair; each one is used once.
     */
    fun receivingRowsOf(transactions: List<TransactionEntity>): Map<TransactionEntity, TransactionEntity> {
        val open = transactions.filter { it.isTransferCounterpart }
            .sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
            .toMutableList()
        val result = java.util.IdentityHashMap<TransactionEntity, TransactionEntity>()
        if (open.isEmpty()) return result
        transactions.filter { it.type == TransactionType.TRANSFER && it.transferAccountId != null }
            .sortedWith(compareBy<TransactionEntity> { it.dateKey }.thenBy { it.id })
            .forEach { tx ->
                val partner = closestReceivingRow(tx, open) ?: return@forEach
                result[tx] = partner
                open.removeAt(open.indexOfFirst { it === partner })
            }
        return result
    }

    /**
     * The other side of a transfer that is edited, hidden or deleted: it must not stay neutral on its own, otherwise the
     * money would be missing on one account ([partnerLeftAlone]). Returned as the plain income or expense it was, not
     * matched again.
     */
    fun releasedPartner(tx: TransactionEntity, transactions: List<TransactionEntity>): TransactionEntity? {
        val partner = partnerLeftAlone(tx, transactions) ?: return null
        return if (tx.isTransferCounterpart) {
            partner.copy(type = TransactionType.EXPENSE, transferAccountId = null, isTransferReviewed = true)
        } else {
            partner.copy(type = TransactionType.INCOME, isTransferReviewed = true)
        }
    }

    /** The stored row that has no other side any more once [tx] is gone. With a doubled transfer there is none. */
    fun partnerLeftAlone(tx: TransactionEntity, transactions: List<TransactionEntity>): TransactionEntity? {
        if (tx.type != TransactionType.TRANSFER || tx.isHidden) return null
        val others = visibleOthers(tx, transactions)
        val before = receivingRowsOf(others + tx)
        val after = receivingRowsOf(others)
        return if (tx.isTransferCounterpart) {
            before.keys.firstOrNull { !after.containsKey(it) }
        } else {
            before.values.firstOrNull { row -> after.values.none { it === row } }
        }
    }

    /**
     * The other side of the transfer [tx] as it is stored, paired one to one like in [receivingRowsOf]; null when there
     * is none or it belongs to another transfer. A hidden transfer moves no money and has no other side.
     */
    fun partnerOf(tx: TransactionEntity, transactions: List<TransactionEntity>): TransactionEntity? {
        if (tx.type != TransactionType.TRANSFER || tx.isHidden) return null
        val pairs = receivingRowsOf(visibleOthers(tx, transactions) + tx)
        return if (tx.isTransferCounterpart) pairs.entries.firstOrNull { it.value === tx }?.key else pairs[tx]
    }

    /**
     * The booking [releasedPartner] once made of the other side of [tx], as that side again: [tx] was hidden and is
     * brought back. Null unless exactly one fits (same amount, close date, matching account, no decision of the user).
     */
    fun reconnectedPartner(tx: TransactionEntity, transactions: List<TransactionEntity>): TransactionEntity? {
        if (tx.type != TransactionType.TRANSFER) return null
        val releasedType = if (tx.isTransferCounterpart) TransactionType.EXPENSE else TransactionType.INCOME
        val released = visibleOthers(tx, transactions).singleOrNull {
            it.type == releasedType && it.isTransferReviewed && !it.isAutoGeneratedFixed && it.fixedItemId == null &&
                !(it.isCategoryManual && it.categoryId != null) &&
                it.amountCents == tx.amountCents && daysBetween(it, tx) <= MAX_DAYS_BETWEEN_SIDES &&
                if (tx.isTransferCounterpart) it.accountId != tx.accountId else it.accountId == tx.transferAccountId
        } ?: return null
        return released.copy(
            type = TransactionType.TRANSFER,
            transferAccountId = tx.accountId.takeIf { tx.isTransferCounterpart }
        )
    }

    /**
     * The booking among [rows] (same amount, close date) that is the other side of a transfer with [other]: one that
     * names it, else one nobody has sorted in yet. A purchase of the same amount with a category, a Fixposten or a
     * decision of the user stays what it is.
     */
    fun likelyOtherSide(rows: List<TransactionEntity>, other: AccountEntity): TransactionEntity? {
        val open = rows.filter { !it.isHidden && !it.isAutoGeneratedFixed && !it.isTransferReviewed }
        return open.firstOrNull {
            mentionsBank(it, other) || "${it.merchantName} ${it.rawPurpose}".contains(other.name, ignoreCase = true)
        } ?: open.firstOrNull { it.categoryId == null && it.fixedItemId == null }
    }

    private fun visibleOthers(tx: TransactionEntity, transactions: List<TransactionEntity>) =
        transactions.filter { it.id != tx.id && !it.isHidden }

    private fun closestReceivingRow(tx: TransactionEntity, receivingRows: List<TransactionEntity>): TransactionEntity? =
        receivingRows.filter {
            it.id != tx.id && !it.isHidden && it.accountId == tx.transferAccountId && it.amountCents == tx.amountCents &&
                daysBetween(it, tx) <= MAX_DAYS_BETWEEN_SIDES
        }.minByOrNull { daysBetween(it, tx) }

    data class PrebookedReconciliation(
        val toUpsert: List<TransactionEntity>,
        val toDeleteIds: List<Long>,
        val undoRestoreUpsert: List<TransactionEntity>
    )

    /**
     * Reconciles transfers that were booked before the other account's statement was imported (live from a Trade
     * Republic push notification or by [findOneSidedTransfers]):
     * 1) Added unhashed outgoing TRANSFER ([isAddedSide]) + newly imported EXPENSE on the same account -> merges hash & date onto TRANSFER and deletes duplicate EXPENSE.
     *    On PayPal that EXPENSE is PayPal's own row of the payout ([PayPalTransferMatcher.isPayPalWithdrawalRow]), never a purchase.
     * 2) Outgoing TRANSFER without counterpart + newly imported INCOME on its target account -> converts INCOME into receiving TRANSFER counterpart.
     */
    fun findPrebookedTransferReconciliations(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>
    ): PrebookedReconciliation {
        if (accounts.size < 2) return PrebookedReconciliation(emptyList(), emptyList(), emptyList())
        val accountById = accounts.associateBy { it.id }
        val toUpsert = mutableListOf<TransactionEntity>()
        val toDeleteIds = mutableListOf<Long>()
        val undoRestore = mutableListOf<TransactionEntity>()
        val usedIds = mutableSetOf<Long>()

        // 1. Unhashed live-created outgoing TRANSFER (Ref -> TR) matched by imported EXPENSE on Ref
        val precreatedOutgoings = transactions.filter {
            !it.isHidden && it.transferAccountId != null && isAddedSide(it)
        }
        val paypalId = PayPalTransferMatcher.findPayPalAccount(accounts)?.id
        val importedExpenses = transactions.filter {
            !it.isHidden &&
                !it.isAutoGeneratedFixed &&
                it.type == TransactionType.EXPENSE &&
                !it.externalHash.isNullOrBlank()
        }
        for (pre in precreatedOutgoings) {
            val targetAcc = accountById[pre.transferAccountId]
            val match = importedExpenses.firstOrNull { exp ->
                exp.id !in usedIds &&
                    exp.accountId == pre.accountId &&
                    exp.amountCents == pre.amountCents &&
                    daysBetween(exp, pre) <= MAX_DAYS_BETWEEN_SIDES &&
                    if (pre.accountId == paypalId) {
                        PayPalTransferMatcher.isPayPalWithdrawalRow(exp, pre.accountId)
                    } else {
                        normalizedName(exp.merchantName) == normalizedName(pre.merchantName) ||
                            mentionsBank(exp, targetAcc) ||
                            (targetAcc != null && "${exp.merchantName} ${exp.rawPurpose}".contains(targetAcc.name, ignoreCase = true)) ||
                            "${exp.merchantName} ${exp.rawPurpose}".contains("trade republic", ignoreCase = true)
                    }
            } ?: continue
            usedIds.add(pre.id)
            usedIds.add(match.id)
            undoRestore.add(pre)
            undoRestore.add(match)
            toUpsert.add(
                pre.copy(
                    dateKey = match.dateKey,
                    yearMonth = match.yearMonth,
                    dayOfMonth = match.dayOfMonth,
                    rawPurpose = match.rawPurpose.ifBlank { pre.rawPurpose },
                    externalHash = match.externalHash,
                    isTransferReviewed = true
                )
            )
            toDeleteIds.add(match.id)
        }

        // 2. Outgoing TRANSFER without receiving side matched by newly imported INCOME on its target account
        val paired = receivingRowsOf(transactions.filter { !it.isHidden })
        val openTransfers = transactions.filter {
            !it.isHidden && it.type == TransactionType.TRANSFER && it.transferAccountId != null &&
                !it.externalHash.isNullOrBlank() && !paired.containsKey(it)
        }
        val importedIncomes = transactions.filter {
            !it.isHidden &&
                !it.isAutoGeneratedFixed &&
                !it.isTransferReviewed &&
                (it.type == TransactionType.INCOME || it.type == TransactionType.REFUND) &&
                !it.externalHash.isNullOrBlank()
        }
        for (outTx in openTransfers) {
            val destAccountId = outTx.transferAccountId ?: continue
            // PayPal payout booked before the bank's side arrived: the bank names only PayPal
            val isPayPalPayout = outTx.accountId == paypalId && outTx.merchantName == PayPalTransferMatcher.PAYOUT_NAME
            // A live payout names only the account; a bank row must show the same person on both sides
            val isLivePayout = outTx.externalHash?.startsWith(CsvLiveCaptureMatching.LIVE_CAPTURE_HASH_PREFIX) == true
            val srcAcc = accountById[outTx.accountId]
            val incMatch = importedIncomes.firstOrNull { inc ->
                inc.id !in usedIds &&
                    inc.accountId == destAccountId &&
                    inc.amountCents == outTx.amountCents &&
                    daysBetween(inc, outTx) <= MAX_DAYS_BETWEEN_SIDES &&
                    if (isPayPalPayout) {
                        PayPalTransferMatcher.isPayoutArrival(inc)
                    } else if (inc.type != TransactionType.INCOME) {
                        false
                    } else if (isLivePayout) {
                        mentionsBank(inc, srcAcc) ||
                            (srcAcc != null && "${inc.merchantName} ${inc.rawPurpose}".contains(srcAcc.name, ignoreCase = true)) ||
                            "${inc.merchantName} ${inc.rawPurpose}".contains("trade republic", ignoreCase = true)
                    } else {
                        normalizedName(inc.merchantName) == normalizedName(outTx.merchantName) &&
                            (mentionsBank(inc, srcAcc) || mentionsBank(outTx, accountById[destAccountId]))
                    }
            } ?: continue
            usedIds.add(incMatch.id)
            undoRestore.add(incMatch)
            toUpsert.add(incMatch.copy(type = TransactionType.TRANSFER, transferAccountId = null, categoryId = null, isTransferReviewed = true))
        }

        return PrebookedReconciliation(toUpsert, toDeleteIds, undoRestore)
    }

    private fun isCandidate(tx: TransactionEntity): Boolean =
        !tx.isAutoGeneratedFixed && tx.fixedItemId == null && !tx.isTransferReviewed &&
            tx.allocationMode == ExpenseAllocationMode.SINGLE_MONTH

    private fun isOwnTransfer(
        outgoing: TransactionEntity,
        incoming: TransactionEntity,
        accounts: Map<Long, AccountEntity>,
        paypalId: Long?
    ): Boolean {
        if (outgoing.accountId == paypalId) {
            return outgoing.rawPurpose.contains(PAYPAL_WITHDRAWAL_TEXT, ignoreCase = true) &&
                "${incoming.merchantName} ${incoming.rawPurpose}".contains("paypal", ignoreCase = true)
        }
        if (incoming.accountId == paypalId) return false
        // Same name on both sides alone isn't enough: a friend can pay back the same amount to the other account
        return normalizedName(outgoing.merchantName) == normalizedName(incoming.merchantName) &&
            (mentionsBank(outgoing, accounts[incoming.accountId]) || mentionsBank(incoming, accounts[outgoing.accountId]))
    }

    private fun mentionsBank(tx: TransactionEntity, otherAccount: AccountEntity?): Boolean {
        val name = otherAccount?.name ?: return false
        val marker = bankMarkers.firstOrNull { it.first.containsMatchIn(name) } ?: return false
        // IBANs are usually printed in blocks of four ("DE12 5001 0517 …")
        return marker.second.containsMatchIn(tx.rawPurpose.replace(whitespace, ""))
    }

    private fun normalizedName(name: String): String = name.lowercase().filter { it.isLetter() }

    private fun daysBetween(a: TransactionEntity, b: TransactionEntity): Int =
        abs(DateUtils.daysBetweenDateKeys(a.dateKey, b.dateKey))
}
