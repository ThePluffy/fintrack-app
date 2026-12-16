// FixedItemEditDialog: create or edit a Fixposten (fixed expense or fixed income), also prefilled from an
// analysed contract; InsuranceAdoptDialog: adopt a suggested insurance as a new or existing Fixposten.
// Both are opened from FinanzKompassApp.

package com.example.ui.sheets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ai.UploadedContractAnalysis
import com.example.data.model.AccountEntity
import com.example.data.model.BillingInterval
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.InsuranceCheckEntity
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.IndividualTariff
import com.example.ui.components.SafeAppDialog
import com.example.ui.theme.LocalFinanceColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FixedItemEditDialog(
    existing: FixedItemEntity?,
    prefillFromContract: UploadedContractAnalysis? = null,
    /** [existing] already contains the data of its contract document, which is not saved yet. */
    isFilledFromDocument: Boolean = false,
    /** Reads the contract document of this Fixposten, null when that isn't possible. */
    onReadContract: (() -> Unit)? = null,
    initialType: String = existing?.type ?: FixedItemType.EXPENSE,
    categories: List<CategoryEntity>,
    accounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onDelete: ((FixedItemEntity) -> Unit)? = null,
    onSave: (
        title: String,
        type: String,
        amountCents: Long,
        interval: String,
        dayOfMonth: Int,
        categoryId: Long?,
        accountId: Long?,
        isContract: Boolean,
        providerName: String,
        cancellationDays: Int,
        cancellationMonths: Int,
        contractEndDate: String,
        startYearMonthInput: String,
        tariffDetails: String,
        switchDisadvantages: String,
        isBestTariff: Boolean,
        contractExtract: String
    ) -> Unit
) {
    val ext = LocalFinanceColors.current
    val initialCatId = remember(existing, prefillFromContract, categories) {
        existing?.categoryId ?: prefillFromContract?.suggestedCategoryName?.takeIf { it.isNotBlank() }?.let { sugName ->
            categories.firstOrNull {
                it.name.equals(sugName, ignoreCase = true) ||
                    it.name.contains(sugName, ignoreCase = true) ||
                    sugName.contains(it.name, ignoreCase = true)
            }?.id
        }
    }
    var title by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.title ?: prefillFromContract?.title.orEmpty())
    }
    var type by remember(existing, prefillFromContract) { mutableStateOf(initialType) }
    var amountText by remember(existing, prefillFromContract) {
        val cents = existing?.amountCents ?: prefillFromContract?.amountCents ?: 0L
        mutableStateOf(if (cents > 0L) CurrencyUtils.centsToEditText(cents) else "")
    }
    var interval by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.interval ?: prefillFromContract?.interval ?: BillingInterval.MONTHLY)
    }
    var dayText by remember(existing, prefillFromContract) {
        mutableStateOf((existing?.dayOfMonth ?: prefillFromContract?.dayOfMonth ?: 1).toString())
    }
    var categoryId by remember(initialCatId) { mutableStateOf(initialCatId) }
    var accountId by remember(existing, accounts) { mutableStateOf(existing?.accountId ?: accounts.firstOrNull()?.id) }
    var isContract by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.isContract ?: (prefillFromContract != null || initialType == FixedItemType.EXPENSE))
    }
    var provider by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.providerName ?: prefillFromContract?.providerName.orEmpty())
    }
    // Notice period in months ("3 Monate zum Laufzeitende") or in days; the same field holds the number
    var noticeInMonths by remember(existing, prefillFromContract) {
        mutableStateOf((existing?.cancellationNoticeMonths ?: prefillFromContract?.cancellationNoticeMonths ?: 0) > 0)
    }
    var noticeDaysText by remember(existing, prefillFromContract) {
        mutableStateOf(
            (existing?.cancellationNoticeMonths?.takeIf { it > 0 }
                ?: existing?.cancellationNoticeDays
                ?: prefillFromContract?.cancellationNoticeMonths?.takeIf { it > 0 }
                ?: prefillFromContract?.cancellationNoticeDays?.takeIf { it >= 0 }
                ?: 30).toString()
        )
    }
    var endDate by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.contractEndDate ?: prefillFromContract?.contractEndDate.orEmpty())
    }
    var tariffDetails by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.tariffDetails ?: prefillFromContract?.individualDetails.orEmpty())
    }
    var switchDisadvantages by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.switchDisadvantages ?: prefillFromContract?.switchDisadvantages.orEmpty())
    }
    var contractExtract by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.contractExtract ?: prefillFromContract?.contractExtract.orEmpty())
    }
    val hasExtract = remember(existing, prefillFromContract) { contractExtract.isNotBlank() }
    var isBestTariff by remember(existing, prefillFromContract) {
        mutableStateOf(existing?.let { IndividualTariff.isConfirmedBest(it) } ?: false)
    }
    var startText by remember(existing, prefillFromContract) {
        mutableStateOf(
            // Existing items show their stored start (empty = no restriction); new items default to this month
            DateUtils.formatYearMonthForInput(existing?.startYearMonth ?: DateUtils.currentYearMonth())
        )
    }
    val startInvalid = startText.isNotBlank() && DateUtils.parseFlexibleYearMonth(startText) == null
    // Only a warning (not blocking): e.g. AI prefill "unbefristet" is simply ignored for planning
    val endInvalid = endDate.isNotBlank() && DateUtils.parseFlexibleYearMonth(endDate) == null

    val parsedCents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
    val monthlyEq = BillingInterval.monthlyEquivalent(parsedCents, interval)
    var showValidationErrors by remember { mutableStateOf(false) }
    val titleInvalid = showValidationErrors && title.isBlank()
    val amountInvalid = showValidationErrors && parsedCents <= 0L

    SafeAppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("fixed_item_edit_dialog")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                    Text(
                        text = when {
                            prefillFromContract != null -> "Vertrag aus Dokument übernehmen"
                            existing == null -> "Neuer Fixposten"
                            else -> "Fixposten bearbeiten"
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                    if (isFilledFromDocument) {
                        Text(
                            "Die Angaben aus dem Dokument sind eingetragen. Bitte prüfen und speichern.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.accentText
                        )
                    }
                    if (prefillFromContract != null &&
                        prefillFromContract.hasCheaperOption &&
                        prefillFromContract.estimatedMonthlySavingsCents > 0L &&
                        prefillFromContract.assessmentSummary.isNotBlank()
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text("KI-Vertragsauswertung", style = MaterialTheme.typography.labelLarge, color = ext.accentText)
                                Text(prefillFromContract.assessmentSummary, style = MaterialTheme.typography.bodySmall)
                                if (prefillFromContract.hasCheaperOption && prefillFromContract.estimatedMonthlySavingsCents > 0L) {
                                    Text(
                                        "Geschätztes Sparpotenzial: ca. ${CurrencyUtils.formatEuro(prefillFromContract.estimatedMonthlySavingsCents)}/Monat",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = ext.positive
                                    )
                                }
                            }
                        }
                    }
                ChoiceDropdown(
                    label = "Art",
                    options = listOf(
                        DropdownOption(FixedItemType.EXPENSE, "Ausgabe"),
                        DropdownOption(FixedItemType.INCOME, "Einnahme")
                    ),
                    selected = type,
                    onSelect = { type = it },
                    fieldTestTag = "fixed_type_dropdown"
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Bezeichnung (z. B. Miete, Gehalt, Versicherung)") },
                    isError = titleInvalid,
                    supportingText = if (titleInvalid) {
                        { Text("Bitte eine Bezeichnung eingeben") }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("Betrag pro Intervall (€)") },
                    isError = amountInvalid,
                    supportingText = if (amountInvalid) {
                        { Text("Bitte einen Betrag größer 0 eingeben") }
                    } else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                ChoiceDropdown(
                    label = "Intervall",
                    options = listOf(
                        BillingInterval.MONTHLY,
                        BillingInterval.QUARTERLY,
                        BillingInterval.SEMI_ANNUAL,
                        BillingInterval.ANNUAL
                    ).map { iv -> DropdownOption(iv, BillingInterval.labelGerman(iv)) },
                    selected = interval,
                    onSelect = { interval = it }
                )
                if (interval != BillingInterval.MONTHLY && parsedCents > 0L) {
                    Text(
                        "Auf den Monat heruntergerechnet: ${CurrencyUtils.formatEuro(monthlyEq)}/Monat",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.accentText
                    )
                }
                OutlinedTextField(
                    value = dayText,
                    onValueChange = { dayText = it.filter { ch -> ch.isDigit() } },
                    label = { Text("Fälligkeitstag im Monat (1–31)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = startText,
                    onValueChange = { startText = it },
                    label = { Text("Gültig ab (Monat)") },
                    placeholder = { Text("z. B. 01.2026") },
                    isError = startInvalid,
                    supportingText = {
                        Text(
                            when {
                                startInvalid -> "Bitte als MM.JJJJ eingeben"
                                startText.isBlank() -> "Leer = ohne Einschränkung."
                                else -> "Automatische Buchungen entstehen erst ab diesem Monat."
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                ChoiceDropdown(
                    label = "Konto",
                    placeholder = "Konto wählen",
                    options = accounts.map { acc -> DropdownOption(acc.id, acc.name) },
                    selected = accountId,
                    onSelect = { accountId = it }
                )

                val orderedCats = remember(categories, type) {
                    val targetIncome = type == FixedItemType.INCOME
                    categories.filter { it.isIncome == targetIncome } + categories.filter { it.isIncome != targetIncome }
                }
                ChoiceDropdown(
                    label = "Kategorie",
                    placeholder = "Kategorie wählen",
                    options = orderedCats.map { cat -> DropdownOption(cat.id, cat.name) },
                    selected = categoryId,
                    onSelect = { categoryId = it }
                )

                if (type == FixedItemType.EXPENSE) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isContract, onCheckedChange = { isContract = it })
                        Text("Vertrag / Abo (im monatlichen Tarif-Check prüfen)", style = MaterialTheme.typography.bodySmall)
                    }
                    if (isContract) {
                        OutlinedTextField(
                            value = provider,
                            onValueChange = { provider = it },
                            label = { Text("Anbieter (optional, z. B. Telekom, Allianz)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = noticeDaysText,
                                onValueChange = { noticeDaysText = it.filter { ch -> ch.isDigit() } },
                                label = { Text(if (noticeInMonths) "Kündigungsfrist (Monate)" else "Kündigungsfrist (Tage)") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = endDate,
                                onValueChange = { endDate = it },
                                label = { Text("Laufzeit bis") },
                                placeholder = { Text("z. B. 12.2027") },
                                isError = endInvalid,
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        ChoiceDropdown(
                            label = "Kündigungsfrist angeben in",
                            options = listOf(
                                DropdownOption(false, "Tagen"),
                                DropdownOption(true, "Monaten", "fixed_notice_months_chip")
                            ),
                            selected = noticeInMonths,
                            onSelect = { noticeInMonths = it },
                            fieldTestTag = "fixed_notice_unit_dropdown"
                        )
                        Text(
                            text = if (endInvalid) {
                                "„Laufzeit bis“ nicht als Datum erkannt – wird bei der Planung ignoriert (Format MM.JJJJ)."
                            } else {
                                "„Laufzeit bis“ ist das Ende der aktuellen Laufzeit, daraus berechnet der Kündigungswecker die Frist. " +
                                    "Ohne Kündigung läuft der Vertrag danach weiter und bleibt eingeplant."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (endInvalid) ext.negative else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = tariffDetails,
                            onValueChange = { tariffDetails = it },
                            label = { Text("Deine individuellen Tarifdaten") },
                            placeholder = { Text("z. B. SF 10 / 40 %, jüngster Fahrer 1990, 12.000 km") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth().testTag("fixed_tariff_details")
                        )
                        OutlinedTextField(
                            value = switchDisadvantages,
                            onValueChange = { switchDisadvantages = it },
                            label = { Text("Entfällt bei einem Wechsel") },
                            placeholder = { Text("z. B. Young-Driver-Hochstufung") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth().testTag("fixed_switch_disadvantages")
                        )
                        if (hasExtract) {
                            OutlinedTextField(
                                value = contractExtract,
                                onValueChange = { contractExtract = it },
                                label = { Text("Auszug aus dem Vertrag") },
                                supportingText = { Text("Geht beim Tarif-Check mit an Google. Was dort nicht hin soll, löschen.") },
                                minLines = 3,
                                maxLines = 10,
                                modifier = Modifier.fillMaxWidth().testTag("fixed_contract_extract")
                            )
                        }
                        if (onReadContract != null) {
                            OutlinedButton(
                                onClick = onReadContract,
                                modifier = Modifier.fillMaxWidth().testTag("fixed_read_contract_btn")
                            ) { Text("Vertrag einlesen (PDF / Foto)") }
                            Text(
                                "Das Dokument geht zum Auslesen an Google und wird nicht gespeichert. " +
                                    "Speichere andere Änderungen hier vorher.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = isBestTariff,
                                onCheckedChange = { isBestTariff = it },
                                modifier = Modifier.testTag("fixed_best_tariff")
                            )
                            Text(
                                "Günstigster Tarif für mich – ein Jahr lang keinen Wechsel vorschlagen",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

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
                        onClick = { onDelete(existing) },
                        colors = ButtonDefaults.textButtonColors(contentColor = ext.negative)
                    ) { Text("Löschen") }
                } else Spacer(Modifier.width(1.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = onDismiss) { Text("Abbrechen") }
                    Button(
                        onClick = {
                            val cents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
                            if (title.isNotBlank() && cents > 0L && !startInvalid) {
                                onSave(
                                    title,
                                    type,
                                    cents,
                                    interval,
                                    dayText.toIntOrNull()?.coerceIn(1, 31) ?: 1,
                                    categoryId,
                                    accountId,
                                    isContract,
                                    provider,
                                    if (noticeInMonths) 0 else noticeDaysText.toIntOrNull() ?: 30,
                                    if (noticeInMonths) (noticeDaysText.toIntOrNull() ?: 0).coerceIn(0, 36) else 0,
                                    // "Laufzeit bis" only applies to contracts
                                    if (type == FixedItemType.EXPENSE && isContract) endDate else "",
                                    startText,
                                    tariffDetails,
                                    switchDisadvantages,
                                    type == FixedItemType.EXPENSE && isContract && isBestTariff,
                                    contractExtract
                                )
                            } else {
                                showValidationErrors = true
                            }
                        }
                    ) { Text("Speichern") }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InsuranceAdoptDialog(
    insurance: InsuranceCheckEntity,
    fixedExpenseItems: List<FixedItemEntity>,
    onDismiss: () -> Unit,
    onAdoptAsNew: (amountCents: Long, interval: String, provider: String) -> Unit,
    onLinkExisting: (fixedItemId: Long) -> Unit,
    onMarkNotNeeded: () -> Unit
) {
    var mode by remember { mutableStateOf("NEW") } // "NEW" or "LINK"
    var amountText by remember { mutableStateOf("") }
    var interval by remember { mutableStateOf(BillingInterval.ANNUAL) }
    var provider by remember { mutableStateOf("") }
    var selectedFixedId by remember { mutableStateOf(fixedExpenseItems.firstOrNull()?.id) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(insurance.insuranceType) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ChoiceDropdown(
                    label = "Vorgehen",
                    options = buildList {
                        add(DropdownOption("NEW", "Neu anlegen"))
                        if (fixedExpenseItems.isNotEmpty()) add(DropdownOption("LINK", "Mit Fixposten koppeln"))
                    },
                    selected = mode,
                    onSelect = { mode = it }
                )
                if (mode == "NEW") {
                    OutlinedTextField(
                        value = amountText,
                        onValueChange = { amountText = it },
                        label = { Text("Beitrag (€)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = provider,
                        onValueChange = { provider = it },
                        label = { Text("Anbieter (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    ChoiceDropdown(
                        label = "Intervall",
                        options = listOf(BillingInterval.MONTHLY, BillingInterval.QUARTERLY, BillingInterval.ANNUAL)
                            .map { iv -> DropdownOption(iv, BillingInterval.labelGerman(iv)) },
                        selected = interval,
                        onSelect = { interval = it }
                    )
                } else {
                    ChoiceDropdown(
                        label = "Mit bestehendem Fixposten verknüpfen",
                        placeholder = "Fixposten wählen",
                        options = fixedExpenseItems.map { fix -> DropdownOption(fix.id, fix.title) },
                        selected = selectedFixedId,
                        onSelect = { selectedFixedId = it }
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onMarkNotNeeded) { Text("Nicht nötig") }
                Button(onClick = {
                    if (mode == "NEW") {
                        val cents = CurrencyUtils.parseEuroInputToCents(amountText) ?: 0L
                        if (cents > 0L) onAdoptAsNew(cents, interval, provider)
                    } else {
                        selectedFixedId?.let(onLinkExisting)
                    }
                }) { Text("Übernehmen") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}
