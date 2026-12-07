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
     * The other side of a transfer that is edited, hidden or deleted: it must not stay neutral on its own, otherwise the
     * money would be missing on one account. Returned as the plain income or expense it was, not matched again.
     */
    fun releasedPartner(tx: TransactionEntity, transactions: List<TransactionEntity>): TransactionEntity? {
        val partner = partnerOf(tx, transactions) ?: return null
        return if (tx.isTransferCounterpart) {
            partner.copy(type = TransactionType.EXPENSE, transferAccountId = null, isTransferReviewed = true)
        } else {
            partner.copy(type = TransactionType.INCOME, isTransferReviewed = true)
        }
    }

    /** The other side of the transfer [tx] as it is stored (same amount, close date), or null. */
    fun partnerOf(tx: TransactionEntity, transactions: List<TransactionEntity>): TransactionEntity? {
        if (tx.type != TransactionType.TRANSFER) return null
        val partners = transactions.filter {
            it.id != tx.id && it.type == TransactionType.TRANSFER && !it.isHidden && it.amountCents == tx.amountCents &&
                daysBetween(it, tx) <= MAX_DAYS_BETWEEN_SIDES
        }
        return if (tx.isTransferCounterpart) {
            partners.filter { it.transferAccountId == tx.accountId }.minByOrNull { daysBetween(it, tx) }
        } else {
            partners.filter { it.isTransferCounterpart && it.accountId == tx.transferAccountId }.minByOrNull { daysBetween(it, tx) }
        }
    }

    data class PrebookedReconciliation(
        val toUpsert: List<TransactionEntity>,
        val toDeleteIds: List<Long>,
        val undoRestoreUpsert: List<TransactionEntity>
    )

    /**
     * Reconciles transfers that were pre-booked live from a Trade Republic push notification before the
     * reference bank account (e.g. the checking account) was imported:
     * 1) Pre-created unhashed outgoing TRANSFER (Ref -> TR) + newly imported EXPENSE on Ref -> merges hash & date onto TRANSFER and deletes duplicate EXPENSE.
     * 2) Live outgoing TRANSFER (TR -> Ref) without counterpart + newly imported INCOME on Ref -> converts INCOME into receiving TRANSFER counterpart.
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
            !it.isHidden &&
                it.type == TransactionType.TRANSFER &&
                it.transferAccountId != null &&
                it.externalHash.isNullOrBlank() &&
                it.rawPurpose.contains("Live-Umbuchung", ignoreCase = true)
        }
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
                    (mentionsBank(exp, targetAcc) ||
                        (targetAcc != null && "${exp.merchantName} ${exp.rawPurpose}".contains(targetAcc.name, ignoreCase = true)) ||
                        "${exp.merchantName} ${exp.rawPurpose}".contains("trade republic", ignoreCase = true))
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

        // 2. Live outgoing TRANSFER (TR -> Ref, tr_notif_*) matched by newly imported INCOME on Ref
        val livePayoutTransfers = transactions.filter {
            !it.isHidden &&
                it.type == TransactionType.TRANSFER &&
                it.transferAccountId != null &&
                it.externalHash?.startsWith("tr_notif_") == true
        }
        val existingCounterparts = transactions.filter { !it.isHidden && it.isTransferCounterpart }
        val importedIncomes = transactions.filter {
            !it.isHidden &&
                !it.isAutoGeneratedFixed &&
                !it.isTransferReviewed &&
                it.type == TransactionType.INCOME &&
                !it.externalHash.isNullOrBlank()
        }
        for (outTx in livePayoutTransfers) {
            val destAccountId = outTx.transferAccountId ?: continue
            val alreadyHasCounterpart = existingCounterparts.any {
                it.accountId == destAccountId && it.amountCents == outTx.amountCents && daysBetween(it, outTx) <= MAX_DAYS_BETWEEN_SIDES
            }
            if (alreadyHasCounterpart) continue
            val srcAcc = accountById[outTx.accountId]
            val incMatch = importedIncomes.firstOrNull { inc ->
                inc.id !in usedIds &&
                    inc.accountId == destAccountId &&
                    inc.amountCents == outTx.amountCents &&
                    daysBetween(inc, outTx) <= MAX_DAYS_BETWEEN_SIDES &&
                    (mentionsBank(inc, srcAcc) ||
                        (srcAcc != null && "${inc.merchantName} ${inc.rawPurpose}".contains(srcAcc.name, ignoreCase = true)) ||
                        "${inc.merchantName} ${inc.rawPurpose}".contains("trade republic", ignoreCase = true))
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
