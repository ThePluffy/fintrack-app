package com.example.viewmodel

import com.example.data.model.AccountEntity
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.TransactionType
import com.example.domain.AccountBalanceCalculations

/**
 * Accounts of [FinanzKompassViewModel]: save and delete (moving or removing their bookings and bank links).
 */
interface AccountActions : ViewModelCore, BankConnectionActions {

    fun saveAccount(
        existing: AccountEntity?,
        name: String,
        accountType: String,
        targetCurrentBalanceCents: Long?,
        iconKey: String,
        colorHex: String,
        /**
         * The typed balance of a new account is its real balance of today (setup wizard): Fixposten placeholders due
         * up to today, e.g. salary and rent on the 1st, are already part of it and don't shift it again.
         */
        anchorNewBalance: Boolean = false
    ) {
        launchIo {
            val base = existing ?: AccountEntity(
                name = name.trim(),
                initialBalanceCents = targetCurrentBalanceCents ?: 0L,
                sortOrder = uiState.value.accounts.size
            )
            // A typed balance of an existing account becomes its real balance from now on: later bookings are added
            // to it, older ones imported afterwards no longer shift it.
            val anchored = if (targetCurrentBalanceCents != null && (existing != null || anchorNewBalance)) {
                base.copy(
                    balanceAnchorCents = targetCurrentBalanceCents,
                    balanceAnchorDateKey = _todayDateKey.value,
                    balanceAnchorMillis = System.currentTimeMillis(),
                    balanceAnchorSource = BalanceAnchorSource.MANUAL
                )
            } else {
                base
            }
            val entity = anchored.copy(
                name = name.trim(),
                accountType = accountType,
                iconKey = iconKey,
                colorHex = colorHex
            )
            val id = repository.upsertAccount(entity)
            pushUndo(if (existing == null) "Konto „${entity.name}“ erstellt" else "Konto „${entity.name}“ geändert") {
                if (existing == null) repository.deleteAccount(entity.copy(id = id))
                else repository.upsertAccount(existing)
            }
        }
    }

    /**
     * Deletes an account. If it still has bookings, they must be moved to [moveBookingsToAccountId]
     * (incl. its starting balance, so the total wealth stays the same) – otherwise deletion is refused,
     * because orphaned bookings would vanish from balances but still count in budgets.
     */
    fun deleteAccount(account: AccountEntity, moveBookingsToAccountId: Long? = null) {
        launchIo {
            val allAccounts = repository.getAccountsOnce()
            if (allAccounts.size <= 1) {
                emitMessage("Das letzte Konto kann nicht gelöscht werden.")
                return@launchIo
            }
            val targetAccount = moveBookingsToAccountId
                ?.takeIf { it != account.id }
                ?.let { id -> allAccounts.firstOrNull { it.id == id } }
            val linkedTxs = repository.getAllTransactionsOnce().filter {
                it.accountId == account.id || it.transferAccountId == account.id
            }
            if (linkedTxs.isNotEmpty() && targetAccount == null) {
                emitMessage("„${account.name}“ hat noch ${linkedTxs.size} Buchung${if (linkedTxs.size == 1) "" else "en"} – bitte ein Zielkonto zum Umbuchen wählen.")
                return@launchIo
            }

            // With a real balance on either account, the merged account keeps the sum of both current balances
            val mergedBalanceAnchor = if (targetAccount != null &&
                (account.balanceAnchorCents != null || targetAccount.balanceAnchorCents != null)
            ) {
                AccountBalanceCalculations.computeAccountBalances(
                    listOf(account, targetAccount),
                    repository.getAllTransactionsOnce(),
                    _todayDateKey.value
                ).sumOf { it.balanceCents }
            } else {
                null
            }

            // 1. Move bookings to target account (collapsing internal transfers between the merged accounts cleanly)
            if (targetAccount != null) {
                linkedTxs.forEach { tx ->
                    val newAccountId = if (tx.accountId == account.id) targetAccount.id else tx.accountId
                    val newTransferAccountId = if (tx.transferAccountId == account.id) targetAccount.id else tx.transferAccountId
                    val becameSelfTransfer = tx.type == TransactionType.TRANSFER &&
                        newTransferAccountId != null &&
                        newAccountId == newTransferAccountId
                    if (becameSelfTransfer) {
                        if (tx.externalHash.isNullOrBlank()) {
                            repository.deleteTransaction(tx)
                        } else {
                            // Keep externalHash hidden so future CSV/PSD2 imports don't re-import the old transfer leg
                            repository.upsertTransaction(
                                tx.copy(
                                    accountId = newAccountId,
                                    transferAccountId = null,
                                    isHidden = true,
                                    isTransferReviewed = true
                                )
                            )
                        }
                    } else {
                        repository.upsertTransaction(
                            tx.copy(
                                accountId = newAccountId,
                                transferAccountId = newTransferAccountId
                            )
                        )
                    }
                }
            }
            // 2. Move the starting balance so the total wealth doesn't change
            val targetSnapshot = targetAccount
            if (targetAccount != null && mergedBalanceAnchor != null) {
                repository.upsertAccount(
                    targetAccount.copy(
                        balanceAnchorCents = mergedBalanceAnchor,
                        balanceAnchorDateKey = _todayDateKey.value,
                        balanceAnchorMillis = System.currentTimeMillis(),
                        balanceAnchorSource = BalanceAnchorSource.MANUAL
                    )
                )
            } else if (targetAccount != null && account.initialBalanceCents != 0L) {
                repository.upsertAccount(
                    targetAccount.copy(initialBalanceCents = targetAccount.initialBalanceCents + account.initialBalanceCents)
                )
            }
            // 3. Fixposten: re-point to the target account (or fall back to the default account)
            val linkedFixed = repository.getFixedItemsOnce().filter { it.accountId == account.id }
            linkedFixed.forEach { repository.upsertFixedItem(it.copy(accountId = targetAccount?.id)) }
            // 4. Update PSD2 bank connection mapping & Trade Republic account mapping if linked to this local account
            val bankSnapshot = bankSync.onLocalAccountDeleted(account.id, targetAccount?.id)
            if (bankSnapshot != null) refreshBankState()
            val currentSettings = preferences.getSettingsOnce()
            val prevTrAccId = currentSettings.tradeRepublicAccountId
            val prevTrRefId = currentSettings.tradeRepublicReferenceAccountId
            val prevLiveBankAccounts = currentSettings.liveCaptureBankAccounts
            if (prevTrAccId == account.id) {
                preferences.setTradeRepublicAccountId(targetAccount?.id)
            }
            if (prevTrRefId == account.id) {
                preferences.setTradeRepublicReferenceAccountId(
                    targetAccount?.id?.takeIf { it != (if (prevTrAccId == account.id) targetAccount.id else prevTrAccId) }
                )
            }
            if (prevLiveBankAccounts.containsValue(account.id)) {
                // Banks that booked onto the deleted account follow its bookings to the target account (or stop)
                preferences.setLiveCaptureBankAccounts(
                    prevLiveBankAccounts.mapNotNull { (bankId, accId) ->
                        if (accId != account.id) bankId to accId else targetAccount?.id?.let { bankId to it }
                    }.toMap()
                )
            }
            repository.deleteAccount(account)

            val label = if (targetAccount != null && linkedTxs.isNotEmpty()) {
                "Konto „${account.name}“ gelöscht · ${linkedTxs.size} Buchungen → „${targetAccount.name}“"
            } else {
                "Konto „${account.name}“ gelöscht"
            }
            pushUndo(label) {
                repository.upsertAccount(account)
                targetSnapshot?.let { repository.upsertAccount(it) }
                linkedTxs.forEach { repository.upsertTransaction(it) }
                linkedFixed.forEach { repository.upsertFixedItem(it) }
                if (prevTrAccId == account.id) preferences.setTradeRepublicAccountId(prevTrAccId)
                if (prevTrRefId == account.id) preferences.setTradeRepublicReferenceAccountId(prevTrRefId)
                if (prevLiveBankAccounts.containsValue(account.id)) preferences.setLiveCaptureBankAccounts(prevLiveBankAccounts)
                if (bankSnapshot != null) {
                    bankSync.restoreStateSnapshot(bankSnapshot)
                    refreshBankState()
                }
            }
        }
    }
}
