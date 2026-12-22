// AccountEditDialog (with its delete-with-bookings confirmation) to create or edit an account, and
// BalanceTakeoverDialog ("Kontostände übernehmen") to take over real account balances.
// Both are opened from FinanzKompassApp.

package com.example.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.AccountEntity
import com.example.viewmodel.BalanceTakeoverState
import com.example.data.model.BalanceAnchorSource
import com.example.data.model.AccountType
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.PayPalTransferMatcher
import com.example.ui.components.IconAndColorPickerSection
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors

/** Value of the "Nicht verknüpft" choice (no account has this id). */
private const val NOT_LINKED = 0L

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountEditDialog(
    existing: AccountEntity?,
    currentBalanceCents: Long = existing?.initialBalanceCents ?: 0L,
    onDismiss: () -> Unit,
    onDelete: ((account: AccountEntity, moveBookingsToAccountId: Long?) -> Unit)? = null,
    onSave: (
        name: String, accountType: String, targetCurrentBalanceCents: Long?, iconKey: String, colorHex: String, fundingAccountId: Long?
    ) -> Unit,
    otherAccounts: List<AccountEntity> = emptyList(),
    linkedBookingsCount: Int = 0
) {
    val ext = LocalFinanceColors.current
    var showMoveBookingsDialog by remember { mutableStateOf(false) }
    if (showMoveBookingsDialog && existing != null && onDelete != null) {
        DeleteAccountWithBookingsDialog(
            account = existing,
            bookingsCount = linkedBookingsCount,
            otherAccounts = otherAccounts,
            onDismiss = { showMoveBookingsDialog = false },
            onConfirm = { targetId ->
                showMoveBookingsDialog = false
                onDelete(existing, targetId)
            }
        )
    }
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var accountType by remember { mutableStateOf(existing?.accountType ?: AccountType.CHECKING) }
    val initialBalanceText = remember(existing?.id, currentBalanceCents) {
        if (existing != null) CurrencyUtils.centsToSignedEditText(currentBalanceCents) else ""
    }
    var balanceText by remember(existing?.id) { mutableStateOf(initialBalanceText) }
    var iconKey by remember { mutableStateOf(existing?.iconKey ?: "account_balance") }
    var colorHex by remember { mutableStateOf(existing?.colorHex ?: "#00A89D") }
    var fundingAccountId by remember { mutableStateOf(existing?.fundingAccountId) }
    var showValidationErrors by remember { mutableStateOf(false) }

    // The app recognises the PayPal account by its name; of several, only the first in the account order counts
    val edited = existing?.copy(name = name) ?: AccountEntity(name = name, sortOrder = Int.MAX_VALUE)
    val isPayPal = PayPalTransferMatcher.findPayPalAccount(
        (otherAccounts + edited).sortedWith(compareBy<AccountEntity> { it.sortOrder }.thenBy { it.id })
    ) === edited
    val fundingAccounts = if (isPayPal) otherAccounts.filter { PayPalTransferMatcher.canFundPayPal(it, existing?.id) } else emptyList()
    val selectedFundingId = fundingAccountId?.takeIf { id -> fundingAccounts.any { it.id == id } }

    val bookingsDeltaCents = if (existing == null) 0L else currentBalanceCents - existing.initialBalanceCents
    val parsedBalanceCents = if (balanceText.isBlank()) 0L else CurrencyUtils.parseEuroInputToCents(balanceText)
    val balanceInvalid = balanceText.isNotBlank() && parsedBalanceCents == null
    val isNegativeInput = balanceText.trim().startsWith("-")
    val nameInvalid = showValidationErrors && name.isBlank()

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("account_edit_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(if (existing == null) "Neues Konto" else "Konto bearbeiten", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Kontoname (z. B. Girokonto, Tagesgeld, PayPal)") },
                    isError = nameInvalid,
                    supportingText = if (nameInvalid) {
                        { Text("Bitte einen Kontonamen eingeben") }
                    } else null,
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("account_name_field")
                )
                OutlinedTextField(
                    value = balanceText,
                    onValueChange = { balanceText = it },
                    label = { Text("Aktueller Kontostand (€)") },
                    placeholder = { Text("0,00") },
                    isError = balanceInvalid && (showValidationErrors || balanceText.trim() != "-"),
                    trailingIcon = {
                        TextButton(
                            onClick = {
                                val trimmed = balanceText.trim()
                                balanceText = when {
                                    trimmed.startsWith("-") -> trimmed.removePrefix("-")
                                    trimmed.isEmpty() || trimmed == "0" -> "-"
                                    else -> "-$trimmed"
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier.testTag("account_balance_sign_toggle")
                        ) {
                            Text(
                                text = "+/−",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isNegativeInput) ext.negative else MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    supportingText = {
                        when {
                            balanceInvalid && (showValidationErrors || balanceText.trim() != "-") -> {
                                Text("Bitte gültigen Betrag eingeben (z. B. 1250,50 oder -200)")
                            }
                            existing == null -> {
                                Text("Neue Buchungen rechnen ab diesem Stand weiter")
                            }
                            existing.balanceAnchorCents != null -> {
                                Text(
                                    "Echter Kontostand ${BalanceAnchorSource.labelGerman(existing.balanceAnchorSource)} " +
                                        "vom ${DateUtils.formatDateGerman(existing.balanceAnchorDateKey)}: " +
                                        "${CurrencyUtils.formatEuro(existing.balanceAnchorCents)} · spätere Buchungen kommen dazu"
                                )
                            }
                            bookingsDeltaCents != 0L && parsedBalanceCents != null -> {
                                val resultingInitial = parsedBalanceCents - bookingsDeltaCents
                                Text(
                                    "Enthält Buchungen (${CurrencyUtils.formatEuro(bookingsDeltaCents, showPlus = true)}) · " +
                                        "Startsaldo: ${CurrencyUtils.formatEuro(resultingInitial)}"
                                )
                            }
                            else -> {
                                Text("Neue Buchungen rechnen ab diesem Stand weiter")
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("account_balance_field")
                )
                ChoiceDropdown(
                    label = "Kontoart",
                    options = listOf(
                        AccountType.CHECKING,
                        AccountType.SAVINGS_DEPOT,
                        AccountType.WALLET,
                        AccountType.CASH
                    ).map { typeKey -> DropdownOption(typeKey, AccountType.labelGerman(typeKey)) },
                    selected = accountType,
                    onSelect = { accountType = it },
                    fieldTestTag = "account_type_dropdown"
                )
                if (fundingAccounts.isNotEmpty()) {
                    ChoiceDropdown(
                        label = "PayPal bucht ab von",
                        options = listOf(DropdownOption(NOT_LINKED, "Nicht verknüpft")) +
                            fundingAccounts.map { DropdownOption(it.id, it.name) },
                        selected = selectedFundingId ?: NOT_LINKED,
                        onSelect = { id -> fundingAccountId = id.takeIf { it != NOT_LINKED } },
                        fieldTestTag = "account_funding_dropdown"
                    )
                }
                IconAndColorPickerSection(iconKey, { iconKey = it }, colorHex, { colorHex = it })
                Spacer(Modifier.height(28.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (existing != null && onDelete != null) {
                    TextButton(
                        onClick = {
                            if (linkedBookingsCount > 0) showMoveBookingsDialog = true
                            else onDelete(existing, null)
                        },
                        colors = ButtonDefaults.textButtonColors(contentColor = ext.negative)
                    ) { Text("Löschen") }
                } else Spacer(Modifier.width(1.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Button(
                        onClick = {
                            showValidationErrors = true
                            if (name.isNotBlank() && parsedBalanceCents != null) {
                                val balanceToSave = if (existing != null && balanceText == initialBalanceText) {
                                    null
                                } else {
                                    parsedBalanceCents
                                }
                                onSave(name, accountType, balanceToSave, iconKey, colorHex, selectedFundingId)
                            }
                        },
                        modifier = Modifier.testTag("account_save_btn")
                    ) { Text("Speichern") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeleteAccountWithBookingsDialog(
    account: AccountEntity,
    bookingsCount: Int,
    otherAccounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onConfirm: (targetAccountId: Long) -> Unit
) {
    val ext = LocalFinanceColors.current
    // Cash is never preselected: all bookings of a bank account would move there with one tap
    var targetId by remember { mutableStateOf(CashDepositMatcher.firstNonCashAccount(otherAccounts)?.id) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Konto „${account.name}“ löschen") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Noch $bookingsCount Buchung${if (bookingsCount == 1) "" else "en"} auf diesem Konto:\n" +
                        "• Umzug aufs gewählte Konto, samt Kontostand\n" +
                        "• Gesamtvermögen bleibt gleich",
                    style = MaterialTheme.typography.bodyMedium
                )
                if (otherAccounts.isEmpty()) {
                    Text("Lege zuerst ein weiteres Konto an.", color = ext.negative)
                } else {
                    ChoiceDropdown(
                        label = "Umbuchen auf",
                        placeholder = "Konto wählen",
                        options = otherAccounts.map { acc -> DropdownOption(acc.id, acc.name) },
                        selected = targetId,
                        onSelect = { targetId = it }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { targetId?.let(onConfirm) },
                enabled = targetId != null,
                colors = ButtonDefaults.buttonColors(containerColor = ext.negative)
            ) { Text("Umbuchen & löschen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

/**
 * "Kontostände übernehmen": shows per account the real balance from the bank or the last statement plus the bookings
 * that came after it, or a field to type the balance for accounts without such a source (Trade Republic, cash).
 */
@Composable
fun BalanceTakeoverDialog(
    state: BalanceTakeoverState,
    onDismiss: () -> Unit,
    onApply: (fromSourceIds: Set<Long>, typedCents: Map<Long, Long>) -> Unit
) {
    val ext = LocalFinanceColors.current
    var selectedSourceIds by remember(state.rows) {
        mutableStateOf(state.rows.filter { it.proposedCents != null && it.proposedCents != it.appBalanceCents }.map { it.account.id }.toSet())
    }
    var typedTexts by remember(state.rows) { mutableStateOf(mapOf<Long, String>()) }
    val typedCents = typedTexts.mapNotNull { (id, text) ->
        if (text.isBlank()) null else CurrencyUtils.parseEuroInputToCents(text)?.let { id to it }
    }.toMap()
    val hasInvalidInput = typedTexts.any { (_, text) -> text.isNotBlank() && CurrencyUtils.parseEuroInputToCents(text) == null }

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("balance_takeover_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Kontostände übernehmen", style = MaterialTheme.typography.titleLarge)
                if (state.isLoading) {
                    Text(
                        "Kontostände werden bei der Bank abgefragt …",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        "Echter Kontostand plus spätere Buchungen",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (state.notice.isNotBlank()) {
                        Text(state.notice, style = MaterialTheme.typography.bodySmall, color = ext.negative)
                    }
                    state.rows.forEach { row ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(row.account.name, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "In der App: ${CurrencyUtils.formatEuro(row.appBalanceCents)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (row.proposedCents != null) {
                                Checkbox(
                                    checked = row.account.id in selectedSourceIds,
                                    onCheckedChange = { checked ->
                                        selectedSourceIds = if (checked) selectedSourceIds + row.account.id else selectedSourceIds - row.account.id
                                    },
                                    modifier = Modifier.testTag("balance_takeover_check_${row.account.id}")
                                )
                            }
                        }
                        val proposed = row.proposedCents
                        if (proposed != null && row.sourceCents != null) {
                            Text(
                                "${BalanceAnchorSource.labelGerman(row.source)} am ${DateUtils.formatDateGerman(row.sourceDateKey)}: " +
                                    CurrencyUtils.formatEuro(row.sourceCents),
                                style = MaterialTheme.typography.bodySmall
                            )
                            if (row.newBookingsCount > 0) {
                                Text(
                                    "+ ${row.newBookingsCount} neue Buchung${if (row.newBookingsCount == 1) "" else "en"} seitdem " +
                                        "(${CurrencyUtils.formatEuro(row.newBookingsSumCents, showPlus = true)})",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (row.openDebitCents > 0L) {
                                Text(
                                    "PayPal bucht noch ${CurrencyUtils.formatEuro(row.openDebitCents)} vom Bankkonto ab",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Text(
                                "Neuer Kontostand: ${CurrencyUtils.formatEuro(proposed)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = if (proposed < 0L) ext.negative else MaterialTheme.colorScheme.onSurface
                            )
                        } else {
                            val text = typedTexts[row.account.id].orEmpty()
                            val invalid = text.isNotBlank() && CurrencyUtils.parseEuroInputToCents(text) == null
                            OutlinedTextField(
                                value = text,
                                onValueChange = { typedTexts = typedTexts + (row.account.id to it) },
                                label = { Text("Echter Kontostand jetzt (€)") },
                                placeholder = { Text(CurrencyUtils.centsToSignedEditText(row.appBalanceCents)) },
                                isError = invalid,
                                supportingText = {
                                    Text(
                                        if (invalid) "Bitte gültigen Betrag eingeben (z. B. 1250,50 oder -200)"
                                        else "Keine Quelle · leer = unverändert"
                                    )
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("balance_takeover_input_${row.account.id}")
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("Abbrechen") }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onApply(selectedSourceIds, typedCents) },
                    enabled = !state.isLoading && !hasInvalidInput && (selectedSourceIds.isNotEmpty() || typedCents.isNotEmpty()),
                    modifier = Modifier.testTag("balance_takeover_apply_btn")
                ) { Text("Übernehmen") }
            }
        }
    }
}
