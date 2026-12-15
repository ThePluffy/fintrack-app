// "Verliehenes Geld zurückbekommen?": links a refund with the lent money it pays back. Used by
// MarkAsRefundDialog and TransactionEditDialog.

package com.example.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.example.data.model.IouShareEntity
import com.example.domain.CurrencyUtils
import com.example.domain.LentMoneyOption
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.theme.LocalFinanceColors

/** Lent money the booking [txId] already pays back. */
internal fun repaidShareIdOf(txId: Long?, iouShares: List<IouShareEntity>): Long? =
    txId?.let { id -> iouShares.firstOrNull { it.isSettled && it.settledByTransactionId == id }?.id }

/**
 * Chosen lent money after the linked expense changed to [expenseId]: kept while it belongs to that expense, otherwise
 * the lent money of the new expense, if there is any.
 */
internal fun repaidShareAfterLinkChange(current: Long?, expenseId: Long?, options: List<LentMoneyOption>): Long? =
    options.firstOrNull { it.shareId == current && it.expenseTx.id == expenseId }?.shareId
        ?: options.firstOrNull { it.expenseTx.id == expenseId }?.shareId

/** Shows nothing when there is no lent money to choose from. */
@Composable
internal fun LentMoneyRepaymentSection(
    options: List<LentMoneyOption>,
    selectedShareId: Long?,
    repaymentCents: Long,
    onSelect: (LentMoneyOption?) -> Unit
) {
    if (options.isEmpty()) return
    val ext = LocalFinanceColors.current
    val selected = options.firstOrNull { it.shareId == selectedShareId }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ChoiceDropdown(
            label = "Verliehenes Geld zurückbekommen?",
            options = listOf(DropdownOption<Long?>(null, "Nein", "refund_lent_money_none")) + options.map {
                DropdownOption(
                    it.shareId,
                    "${it.personName} · ${CurrencyUtils.formatEuro(it.amountCents)} · ${it.expenseTx.merchantName}",
                    "refund_lent_money_${it.shareId}"
                )
            },
            selected = selected?.shareId,
            onSelect = { id -> onSelect(options.firstOrNull { it.shareId == id }) },
            fieldTestTag = "refund_lent_money_dropdown"
        )
        if (selected != null) {
            val rest = selected.amountCents - repaymentCents
            Text(
                text = when {
                    repaymentCents <= 0L || rest == 0L -> "Damit ist das verliehene Geld zurück. Es zählt nicht als Einnahme."
                    rest > 0L -> "Danach sind noch ${CurrencyUtils.formatEuro(rest)} offen. Zählt nicht als Einnahme."
                    else -> "Damit ist das verliehene Geld zurück. Die übrigen ${CurrencyUtils.formatEuro(-rest)} zählen als normale Rückzahlung."
                },
                style = MaterialTheme.typography.bodySmall,
                color = ext.accentText
            )
        }
    }
}
