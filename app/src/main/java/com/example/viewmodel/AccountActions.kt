package com.example.viewmodel

import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.TransactionEntity
import com.example.data.model.TransactionType
import com.example.data.prefs.UserSettings
import com.example.domain.AccountBalanceCalculations
import com.example.domain.CashDepositMatcher
import com.example.domain.PayPalTransferMatcher
import kotlinx.coroutines.flow.StateFlow

/**
 * Accounts of [FinanzKompassViewModel]: save and delete (moving or removing their bookings and bank links).
 */
class AccountActions(
    private val core: ViewModelCore,
    private val bankStatus: BankStatus,
    private val transferActions: TransferActions,
    private val uiState: StateFlow<FinanzKompassUiState>
) {
    private val repository = core.repository
    private val preferences = core.preferences
    private val bankSync = core.bankSync

    fun saveAccount(
        existing: AccountEntity?,
        name: String,
        accountType: String,
        targetCurrentBalanceCents: Long?,
        iconKey: String,
        colorHex: String,
        fundingAccountId: Long?
    ) {
        core.launchIo {
            saveAccountNow(
                existing, name, accountType, targetCurrentBalanceCents, iconKey, colorHex,
                anchorNewBalance = false, fundingAccountId = fundingAccountId
            )
        }
    }

    /**
     * Account of the setup wizard. The typed balance is its real balance of today: Fixposten placeholders due up to
     * today, e.g. salary and rent on the 1st, are already part of it and don't shift it again.
     *
     * "Bargeld" fills in the untouched cash account every install starts with instead of adding a second one. A cash
     * account already in use stays as it is: the wizard can be restarted, and an empty amount would set it to 0 €.
     */
    fun addOnboardingAccount(name: String, accountType: String, balanceCents: Long, iconKey: String, colorHex: String) {
        core.launchIo {
            val untouchedCash = if (accountType == AccountType.CASH) {
                CashDepositMatcher.findUntouchedCashAccount(repository.getAccountsOnce(), repository.getAllTransactionsOnce())
            } else {
                null
            }
            saveAccountNow(
                untouchedCash, name, accountType, balanceCents, iconKey, colorHex, anchorNewBalance = true, fundingAccountId = null
            )
        }
    }

    /**
     * One-time startup step for installs from before every install started with "Bargeld". Runs only once, so that a
     * cash account deleted later stays deleted.
     */
    suspend fun addDefaultCashAccountOnce() {
        if (preferences.isDefaultCashAccountChecked()) return
        if (CashDepositMatcher.findCashAccount(repository.getAccountsOnce()) == null) {
            repository.upsertAccount(CashDepositMatcher.newDefaultCashAccount())
        }
        preferences.setDefaultCashAccountChecked()
    }

    private suspend fun saveAccountNow(
        existing: AccountEntity?,
        name: String,
        accountType: String,
        targetCurrentBalanceCents: Long?,
        iconKey: String,
        colorHex: String,
        anchorNewBalance: Boolean,
        fundingAccountId: Long?
    ) {
        val storedAccounts = repository.getAccountsOnce()
        // Work with the stored account: a bank sync may have changed its balance while the dialog was open
        val before = existing?.let { e -> storedAccounts.firstOrNull { it.id == e.id } ?: e }
        val base = before ?: AccountEntity(
            name = name.trim(),
            initialBalanceCents = targetCurrentBalanceCents ?: 0L,
            sortOrder = uiState.value.accounts.size
        )
        // A typed balance of an existing account becomes its real balance from now on: later bookings are added
        // to it, older ones imported afterwards no longer shift it.
        val anchored = if (targetCurrentBalanceCents != null && (existing != null || anchorNewBalance)) {
            base.copy(
                balanceAnchorCents = targetCurrentBalanceCents,
                balanceAnchorDateKey = core.todayDateKey.value,
                balanceAnchorMillis = System.currentTimeMillis(),
                balanceAnchorSource = BalanceAnchorSource.MANUAL
            )
        } else {
            base
        }
        val edited = anchored.copy(
            name = name.trim(),
            accountType = accountType,
            iconKey = iconKey,
            colorHex = colorHex,
            fundingAccountId = fundingAccountId
        )
        val entity = edited.copy(
            openFundingCents = when {
                fundingAccountId == null -> 0L
                before != null && targetCurrentBalanceCents != null -> AccountBalanceCalculations.openFundingAtNewBalance(
                    edited, storedAccounts, repository.getAllTransactionsOnce(), core.todayDateKey.value
                )
                // Also when switching to another bank account: the open amount is still to be collected
                else -> edited.openFundingCents
            }
        )
        val id = repository.upsertAccount(entity)
        core.pushUndo(if (before == null) "Konto „${entity.name}“ erstellt" else "Konto „${entity.name}“ geändert") {
            if (before == null) repository.deleteAccount(entity.copy(id = id))
            else repository.upsertAccount(before)
        }
        // Debits of the newly linked account no longer need a decision
        if (fundingAccountId != null && fundingAccountId != before?.fundingAccountId) transferActions.markCertainTransfers()
    }

    /**
     * Deletes an account. If it still has bookings, they must be moved to [moveBookingsToAccountId]
     * (incl. its starting balance, so the total wealth stays the same) – otherwise deletion is refused,
     * because orphaned bookings would vanish from balances but still count in budgets.
     */
    fun deleteAccount(accountOnScreen: AccountEntity, moveBookingsToAccountId: Long?) {
        core.launchIo {
            // No bank sync in between: it would book to the deleted account or save its old bank mapping back
            bankStatus.withoutBankActivity { deleteAccountNow(accountOnScreen, moveBookingsToAccountId) }
        }
    }

    private suspend fun deleteAccountNow(accountOnScreen: AccountEntity, moveBookingsToAccountId: Long?) {
        val allAccounts = repository.getAccountsOnce()
        // Work with the stored account: the screen's copy may be outdated (balance, name), and undo restores it
        val account = allAccounts.firstOrNull { it.id == accountOnScreen.id } ?: return
        if (allAccounts.size <= 1) {
            core.emitMessage("Das letzte Konto kann nicht gelöscht werden.")
            return
        }
        val targetAccount = moveBookingsToAccountId
            ?.takeIf { it != account.id }
            ?.let { id -> allAccounts.firstOrNull { it.id == id } }
        val linkedTxs = repository.getAllTransactionsOnce().filter {
            it.accountId == account.id || it.transferAccountId == account.id
        }
        if (linkedTxs.isNotEmpty() && targetAccount == null) {
            val bookings = "${linkedTxs.size} Buchung${if (linkedTxs.size == 1) "" else "en"}"
            core.emitMessage("„${account.name}“ hat noch $bookings – bitte ein Zielkonto zum Umbuchen wählen.")
            return
        }

        val linkedPayPal = allAccounts.filter { it.id != account.id && it.fundingAccountId == account.id }

        // 1. - 3. All database changes land together or not at all
        val linkedFixed = repository.atomically {
            // 1. + 2. Bookings and balance move to the target account
            if (targetAccount != null) {
                val mergedBalanceAnchor = mergedBalanceAnchor(account, targetAccount)
                moveBookings(linkedTxs, account.id, targetAccount.id)
                moveBalance(account, targetAccount, mergedBalanceAnchor)
            }
            relinkPayPal(linkedPayPal, targetAccount)
            // 3. Fixposten: re-point to the target account (or fall back to the default account)
            val linkedFixed = repository.getFixedItemsOnce().filter { it.accountId == account.id }
            linkedFixed.forEach { repository.upsertFixedItem(it.copy(accountId = targetAccount?.id)) }
            repository.deleteAccount(account)
            linkedFixed
        }
        // 4. PSD2 bank connection mapping, Trade Republic and live capture settings (stored outside the database,
        // so only once the database changes are in)
        val bankSnapshot = bankSync.onLocalAccountDeleted(account.id, targetAccount?.id)
        if (bankSnapshot != null) bankStatus.refresh()
        val settingsBefore = moveAccountSettings(account.id, targetAccount?.id)

        val label = if (targetAccount != null && linkedTxs.isNotEmpty()) {
            "Konto „${account.name}“ gelöscht · ${linkedTxs.size} Buchungen → „${targetAccount.name}“"
        } else {
            "Konto „${account.name}“ gelöscht"
        }
        core.pushUndo(label) {
            bankStatus.withoutBankActivity {
                repository.upsertAccount(account)
                targetAccount?.let { repository.upsertAccount(it) }
                linkedPayPal.forEach { repository.upsertAccount(it) }
                linkedTxs.forEach { repository.upsertTransaction(it) }
                linkedFixed.forEach { repository.upsertFixedItem(it) }
                restoreAccountSettings(settingsBefore, account.id)
                if (bankSnapshot != null) {
                    bankSync.restoreStateSnapshot(bankSnapshot)
                    bankStatus.refresh()
                }
            }
        }
    }

    /**
     * PayPal accounts that collected from the deleted account collect from the target instead. Without a target, or if
     * the target cannot be linked (PayPal itself, cash), the link is removed.
     */
    private suspend fun relinkPayPal(linkedPayPal: List<AccountEntity>, target: AccountEntity?) {
        if (linkedPayPal.isEmpty()) return
        val linkedIds = linkedPayPal.map { it.id }
        // Read again: the balance of a PayPal account that is the target itself has just changed
        repository.getAccountsOnce().filter { it.id in linkedIds }.forEach { paypal ->
            val newFundingId = target?.takeIf { PayPalTransferMatcher.canFundPayPal(it, paypal.id) }?.id
            repository.upsertAccount(
                paypal.copy(
                    fundingAccountId = newFundingId,
                    openFundingCents = if (newFundingId == null) 0L else paypal.openFundingCents
                )
            )
        }
    }

    /**
     * With a real balance on either account, the merged account keeps the sum of both current balances (computed
     * before the bookings move). Null if neither has one: then the starting balance moves instead.
     */
    private suspend fun mergedBalanceAnchor(account: AccountEntity, target: AccountEntity): Long? {
        if (account.balanceAnchorCents == null && target.balanceAnchorCents == null) return null
        return AccountBalanceCalculations.computeAccountBalances(
            listOf(account, target),
            repository.getAllTransactionsOnce(),
            core.todayDateKey.value
        ).sumOf { it.ledgerCents }
    }

    /**
     * Moves the bookings of the deleted account to the target. A transfer between both accounts would become a
     * transfer to itself: a typed one is deleted, an imported one stays hidden so future CSV/PSD2 imports don't
     * re-import the old transfer leg.
     */
    private suspend fun moveBookings(linkedTxs: List<TransactionEntity>, deletedId: Long, targetId: Long) {
        for (tx in linkedTxs) {
            val moved = tx.copy(
                accountId = if (tx.accountId == deletedId) targetId else tx.accountId,
                transferAccountId = if (tx.transferAccountId == deletedId) targetId else tx.transferAccountId
            )
            val becameSelfTransfer = tx.type == TransactionType.TRANSFER &&
                moved.transferAccountId != null &&
                moved.accountId == moved.transferAccountId
            when {
                !becameSelfTransfer -> repository.upsertTransaction(moved)
                tx.externalHash.isNullOrBlank() -> repository.deleteTransaction(tx)
                else -> repository.upsertTransaction(
                    moved.copy(transferAccountId = null, isHidden = true, isTransferReviewed = true)
                )
            }
        }
    }

    /** Moves the balance to the target so the total wealth doesn't change: as real balance or as starting balance. */
    private suspend fun moveBalance(account: AccountEntity, target: AccountEntity, mergedBalanceAnchor: Long?) {
        if (mergedBalanceAnchor != null) {
            repository.upsertAccount(
                target.copy(
                    balanceAnchorCents = mergedBalanceAnchor,
                    balanceAnchorDateKey = core.todayDateKey.value,
                    balanceAnchorMillis = System.currentTimeMillis(),
                    balanceAnchorSource = BalanceAnchorSource.MANUAL,
                    // Already part of the merged balance
                    openFundingCents = 0L
                )
            )
        } else if (account.initialBalanceCents != 0L) {
            repository.upsertAccount(
                target.copy(initialBalanceCents = target.initialBalanceCents + account.initialBalanceCents)
            )
        }
    }

    /**
     * Trade Republic and live capture settings that pointed to the deleted account follow its bookings to the target
     * (or are cleared). Returns the settings before, for [restoreAccountSettings].
     */
    private suspend fun moveAccountSettings(deletedId: Long, targetId: Long?): UserSettings {
        val before = preferences.getSettingsOnce()
        val trAccountId = before.tradeRepublicAccountId
        if (trAccountId == deletedId) {
            preferences.setTradeRepublicAccountId(targetId)
        }
        if (before.tradeRepublicReferenceAccountId == deletedId) {
            // The reference account must not be the Trade Republic account itself
            val trAccountAfter = if (trAccountId == deletedId) targetId else trAccountId
            preferences.setTradeRepublicReferenceAccountId(targetId?.takeIf { it != trAccountAfter })
        }
        if (before.liveCaptureBankAccounts.containsValue(deletedId)) {
            // Banks that booked onto the deleted account follow its bookings to the target account (or stop)
            preferences.setLiveCaptureBankAccounts(
                before.liveCaptureBankAccounts.mapNotNull { (bankId, accId) ->
                    if (accId != deletedId) bankId to accId else targetId?.let { bankId to it }
                }.toMap()
            )
        }
        return before
    }

    private suspend fun restoreAccountSettings(before: UserSettings, deletedId: Long) {
        if (before.tradeRepublicAccountId == deletedId) {
            preferences.setTradeRepublicAccountId(before.tradeRepublicAccountId)
        }
        if (before.tradeRepublicReferenceAccountId == deletedId) {
            preferences.setTradeRepublicReferenceAccountId(before.tradeRepublicReferenceAccountId)
        }
        if (before.liveCaptureBankAccounts.containsValue(deletedId)) {
            preferences.setLiveCaptureBankAccounts(before.liveCaptureBankAccounts)
        }
    }
}
