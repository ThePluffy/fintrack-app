package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemType
import com.example.data.model.TransactionEntity
import com.example.domain.AccountBalanceSummary
import com.example.domain.CashDepositMatcher
import com.example.domain.CurrencyUtils
import com.example.ui.components.FinanceCard

/** Icon and colour a new account of [accountType] gets when it is created in the setup wizard. */
fun defaultAccountStyle(accountType: String): Pair<String, String> = when (accountType) {
    AccountType.SAVINGS_DEPOT -> "trending_up" to "#857AF5"
    AccountType.WALLET -> "wallet" to "#3B82F6"
    AccountType.CASH -> "payments" to "#10B981"
    else -> "account_balance" to "#F59E0B"
}

/**
 * Whether the setup wizard should open: a new install without own accounts and bookings (the untouched cash account
 * every install starts with doesn't count) whose wizard was neither finished nor skipped. Installs with data are marked
 * done silently by the ViewModel. [transactions] must include the hidden ones.
 */
fun shouldStartOnboarding(
    onboardingDone: Boolean,
    accounts: List<AccountEntity>,
    transactions: List<TransactionEntity>
): Boolean = !onboardingDone && !CashDepositMatcher.hasOwnData(accounts, transactions)

/** The wizard still asks for the first account: nothing but cash is there yet. */
private fun isFirstAccountMissing(accounts: List<AccountBalanceSummary>): Boolean =
    CashDepositMatcher.firstNonCashAccount(accounts.map { it.account }) == null

private const val STEP_WELCOME = 0
private const val STEP_ACCOUNTS = 1
private const val STEP_FIXED = 2
private const val STEP_AI = 3
private const val STEP_DONE = 4
private const val STEP_COUNT = 5

/** Answers of the AI step. "Überspringen" keeps the AI available but sends nothing on its own (no search, no tariff check). */
data class OnboardingAiChoices(
    val aiEnabled: Boolean = true,
    val webSearchEnabled: Boolean = false,
    val tariffCheckEnabled: Boolean = false
) {
    companion object {
        val Saver: Saver<OnboardingAiChoices, Any> = listSaver(
            save = { listOf(it.aiEnabled, it.webSearchEnabled, it.tariffCheckEnabled) },
            restore = { OnboardingAiChoices(it[0], it[1], it[2]) }
        )
    }
}

/**
 * Inputs of the income/rent step. Held by [OnboardingScreen] and not inside the step: the step leaves the composition
 * on "Zurück", which would drop its saved state, and saving again would create a second Fixposten.
 */
internal data class OnboardingFixedDraft(
    val incomeText: String = "",
    val incomeSaved: Boolean = false,
    val rentText: String = "",
    val rentSaved: Boolean = false
) {
    companion object {
        val Saver: Saver<OnboardingFixedDraft, Any> = listSaver(
            save = { listOf(it.incomeText, it.incomeSaved, it.rentText, it.rentSaved) },
            restore = { OnboardingFixedDraft(it[0] as String, it[1] as Boolean, it[2] as String, it[3] as Boolean) }
        )
    }
}

/**
 * First-start setup wizard: welcome, own accounts with current balance, optional monthly income and rent,
 * pointers to the optional features. Everything can be skipped and changed later in the app.
 */
@Composable
fun OnboardingScreen(
    accounts: List<AccountBalanceSummary>,
    categories: List<CategoryEntity>,
    onAddAccount: (name: String, accountType: String, balanceCents: Long) -> Unit,
    onAddMonthlyFixedItem: (title: String, type: String, amountCents: Long, dayOfMonth: Int, categoryId: Long?) -> Unit,
    onApplyAiChoices: (aiEnabled: Boolean, webSearchEnabled: Boolean, tariffCheckEnabled: Boolean, apiKey: String) -> Unit = { _, _, _, _ -> },
    /** The current AI settings when the wizard is restarted from the settings; null on the first start. */
    initialAiChoices: OnboardingAiChoices? = null,
    onFinish: (openSettings: SettingsSubRoute?) -> Unit
) {
    var step by rememberSaveable { mutableIntStateOf(STEP_WELCOME) }
    var fixedDraft by rememberSaveable(stateSaver = OnboardingFixedDraft.Saver) { mutableStateOf(OnboardingFixedDraft()) }
    var aiChoices by rememberSaveable(stateSaver = OnboardingAiChoices.Saver) {
        mutableStateOf(initialAiChoices ?: OnboardingAiChoices())
    }
    // Not saveable on purpose: the key must not end up in the saved instance state
    val apiKeyState = remember { TextFieldState() }
    // Stored once when the AI step is left forward, and on "Überspringen" (then with the defaults above)
    var aiChoicesApplied by rememberSaveable { mutableStateOf(false) }
    fun applyAiChoices() {
        onApplyAiChoices(aiChoices.aiEnabled, aiChoices.webSearchEnabled, aiChoices.tariffCheckEnabled, apiKeyState.text.toString())
        apiKeyState.edit { replace(0, length, "") }
        aiChoicesApplied = true
    }
    BackHandler(enabled = step > STEP_WELCOME) { step -= 1 }

    Surface(modifier = Modifier.fillMaxSize().testTag("onboarding_screen"), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                LinearProgressIndicator(
                    progress = { (step + 1f) / STEP_COUNT },
                    modifier = Modifier.weight(1f)
                )
                if (step != STEP_DONE) {
                    TextButton(
                        onClick = {
                            // A restarted wizard keeps the existing AI settings unless the AI step was answered
                            if (!aiChoicesApplied && (initialAiChoices == null || step == STEP_AI)) applyAiChoices()
                            onFinish(null)
                        },
                        modifier = Modifier.testTag("onboarding_skip")
                    ) { Text("Überspringen") }
                }
            }
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                when (step) {
                    STEP_WELCOME -> WelcomeStep()
                    STEP_ACCOUNTS -> AccountsStep(accounts = accounts, onAddAccount = onAddAccount)
                    STEP_FIXED -> FixedCostsStep(
                        categories = categories,
                        draft = fixedDraft,
                        onDraftChange = { fixedDraft = it },
                        onAddMonthlyFixedItem = onAddMonthlyFixedItem
                    )
                    STEP_AI -> AiStep(
                        choices = aiChoices,
                        onChoicesChange = { aiChoices = it },
                        apiKeyState = apiKeyState
                    )
                    else -> DoneStep(aiEnabled = aiChoices.aiEnabled, onFinish = onFinish)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (step > STEP_WELCOME) {
                    OutlinedButton(onClick = { step -= 1 }, modifier = Modifier.weight(1f)) { Text("Zurück") }
                }
                Button(
                    onClick = {
                        if (step == STEP_AI) applyAiChoices()
                        if (step == STEP_DONE) onFinish(null) else step += 1
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("onboarding_next")
                ) {
                    Text(
                        when (step) {
                            STEP_WELCOME -> "Einrichtung starten"
                            STEP_ACCOUNTS -> if (isFirstAccountMissing(accounts)) "Später anlegen" else "Weiter"
                            STEP_FIXED, STEP_AI -> "Weiter"
                            else -> "Los geht's"
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeStep() {
    Text("Willkommen bei FinTrack", style = MaterialTheme.typography.headlineSmall)
    Text(
        "In wenigen Schritten: Konten anlegen, auf Wunsch auch Einkommen und Miete.",
        style = MaterialTheme.typography.bodyLarge
    )
    FinanceCard {
        Text("Deine Daten bleiben bei dir", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "• Daten nur auf diesem Gerät, ohne Registrierung und Cloud\n" +
                "• KI und Bankabruf optional, mit eigenen Zugängen",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Text(
        "Ersetzt keine Finanz-, Steuer- oder Versicherungsberatung",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AccountsStep(
    accounts: List<AccountBalanceSummary>,
    onAddAccount: (name: String, accountType: String, balanceCents: Long) -> Unit
) {
    var name by rememberSaveable { mutableStateOf("") }
    var accountType by rememberSaveable { mutableStateOf(AccountType.CHECKING) }
    var balanceText by rememberSaveable { mutableStateOf("") }
    val balanceCents = if (balanceText.isBlank()) 0L else CurrencyUtils.parseEuroInputToCents(balanceText)

    Text("Deine Konten", style = MaterialTheme.typography.headlineSmall)
    Text(
        "Alle Konten mit heutigem Kontostand, z. B. Girokonto, PayPal oder Bargeld",
        style = MaterialTheme.typography.bodyMedium
    )

    if (accounts.isNotEmpty()) {
        FinanceCard {
            Text("Angelegt", style = MaterialTheme.typography.titleSmall)
            accounts.forEach { summary ->
                Row(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text(summary.account.name, modifier = Modifier.weight(1f))
                    Text(CurrencyUtils.formatEuro(summary.balanceCents))
                }
            }
        }
    }

    FinanceCard {
        Text(if (isFirstAccountMissing(accounts)) "Erstes Konto" else "Weiteres Konto", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(8.dp))
        ChoiceDropdown(
            label = "Kontoart",
            options = listOf(AccountType.CHECKING, AccountType.SAVINGS_DEPOT, AccountType.WALLET, AccountType.CASH)
                .map { type -> DropdownOption(type, AccountType.labelGerman(type)) },
            selected = accountType,
            onSelect = { type ->
                accountType = type
                if (type == AccountType.CASH && name.isBlank()) name = "Bargeld"
            },
            fieldTestTag = "onboarding_account_type_dropdown"
        )
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Name (z. B. Girokonto, Tagesgeld)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("onboarding_account_name")
        )
        OutlinedTextField(
            value = balanceText,
            onValueChange = { balanceText = it },
            label = { Text("Aktueller Kontostand in €") },
            placeholder = { Text("0,00") },
            singleLine = true,
            isError = balanceCents == null,
            supportingText = { if (balanceCents == null) Text("Bitte einen Betrag wie 1.234,56 eingeben") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("onboarding_account_balance")
        )
        Button(
            onClick = {
                onAddAccount(name.trim(), accountType, balanceCents ?: 0L)
                name = ""
                balanceText = ""
                accountType = AccountType.CHECKING
            },
            enabled = name.isNotBlank() && balanceCents != null,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .testTag("onboarding_add_account")
        ) { Text("Konto hinzufügen") }
    }
    Text(
        "Später änderbar im Tab „Prognose“",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun FixedCostsStep(
    categories: List<CategoryEntity>,
    draft: OnboardingFixedDraft,
    onDraftChange: (OnboardingFixedDraft) -> Unit,
    onAddMonthlyFixedItem: (title: String, type: String, amountCents: Long, dayOfMonth: Int, categoryId: Long?) -> Unit
) {
    Text("Einkommen & Miete (optional)", style = MaterialTheme.typography.headlineSmall)
    Text(
        "• Basis für dein freies Monatsbudget\n" +
            "• Weitere Fixkosten später im Tab „Fixkosten“",
        style = MaterialTheme.typography.bodyMedium
    )
    MonthlyAmountCard(
        title = "Monatliches Nettoeinkommen",
        hint = "Gehalt, Lohn oder andere feste Einnahmen",
        amountText = draft.incomeText,
        onAmountChange = { onDraftChange(draft.copy(incomeText = it)) },
        saved = draft.incomeSaved,
        testTag = "onboarding_income",
        onSave = { cents ->
            val categoryId = categories.firstOrNull { it.isIncome && it.name.equals("Einkommen", ignoreCase = true) }?.id
                ?: categories.firstOrNull { it.isIncome }?.id
            onAddMonthlyFixedItem("Einkommen", FixedItemType.INCOME, cents, 1, categoryId)
            onDraftChange(draft.copy(incomeSaved = true))
        }
    )
    MonthlyAmountCard(
        title = "Monatliche Miete / Wohnkosten",
        hint = "Warmmiete oder Rate inkl. Nebenkosten",
        amountText = draft.rentText,
        onAmountChange = { onDraftChange(draft.copy(rentText = it)) },
        saved = draft.rentSaved,
        testTag = "onboarding_rent",
        onSave = { cents ->
            val categoryId = categories.firstOrNull { !it.isIncome && it.name.equals("Wohnen", ignoreCase = true) }?.id
            onAddMonthlyFixedItem("Miete", FixedItemType.EXPENSE, cents, 1, categoryId)
            onDraftChange(draft.copy(rentSaved = true))
        }
    )
}

@Composable
private fun MonthlyAmountCard(
    title: String,
    hint: String,
    amountText: String,
    onAmountChange: (String) -> Unit,
    saved: Boolean,
    testTag: String,
    onSave: (Long) -> Unit
) {
    val cents = CurrencyUtils.parseEuroInputToCents(amountText)?.takeIf { it > 0L }
    FinanceCard {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (saved) {
            Spacer(Modifier.height(8.dp))
            Text("✓ Als monatlicher Fixposten gespeichert", color = MaterialTheme.colorScheme.primary)
        } else {
            OutlinedTextField(
                value = amountText,
                onValueChange = onAmountChange,
                label = { Text("Betrag in €") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("${testTag}_amount")
            )
            OutlinedButton(
                onClick = { cents?.let(onSave) },
                enabled = cents != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("${testTag}_save")
            ) { Text("Speichern") }
        }
    }
}

@Composable
private fun AiStep(
    choices: OnboardingAiChoices,
    onChoicesChange: (OnboardingAiChoices) -> Unit,
    apiKeyState: TextFieldState
) {
    var showKey by remember { mutableStateOf(false) }
    Text("KI und Online-Suche", style = MaterialTheme.typography.headlineSmall)
    Text(
        "• FinTrack läuft auch ohne KI\n" +
            "• Google Gemini hilft bei Belegen, Verträgen, Händlern und Budgets\n" +
            "• Später in den Einstellungen änderbar",
        style = MaterialTheme.typography.bodyMedium
    )
    OnboardingSwitchCard(
        title = "KI-Funktionen nutzen",
        text = "• Daten gehen erst an Google Gemini, wenn du eine Funktion startest (z. B. das Belegfoto)\n" +
            "• Aus: keine KI-Knöpfe, nichts an Google",
        checked = choices.aiEnabled,
        testTag = "onboarding_ai_switch",
        onCheckedChange = { on ->
            onChoicesChange(
                if (on) choices.copy(aiEnabled = true)
                else OnboardingAiChoices(aiEnabled = false, webSearchEnabled = false, tariffCheckEnabled = false)
            )
        }
    )
    if (choices.aiEnabled) {
        OnboardingSwitchCard(
            title = "Online-Suche über Google",
            text = "• Sucht unbekannte Händler per Google, auch nach einem Import\n" +
                "• Gesendet: Händlername, Verwendungszweck ohne IBAN und Referenznummern\n" +
                "• Sucht aktuelle Preise für den Tarif-Check",
            checked = choices.webSearchEnabled,
            testTag = "onboarding_web_search_switch",
            onCheckedChange = { onChoicesChange(choices.copy(webSearchEnabled = it)) }
        )
        OnboardingSwitchCard(
            title = "Monatlicher Tarif-Check",
            text = "• Verträge und Lebenssituations-Profil gehen monatlich an Google Gemini\n" +
                "• Nachricht bei günstigeren Tarifen",
            checked = choices.tariffCheckEnabled,
            testTag = "onboarding_tariff_switch",
            onCheckedChange = { onChoicesChange(choices.copy(tariffCheckEnabled = it)) }
        )
        FinanceCard {
            Text("Gemini API Key (optional)", style = MaterialTheme.typography.titleSmall)
            Text(
                "• Kostenlos unter aistudio.google.com/apikey\n" +
                    "• Nur auf diesem Gerät gespeichert, verschlüsselt\n" +
                    "• Auch später unter Einstellungen → KI-Verbindung",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedSecureTextField(
                state = apiKeyState,
                label = { Text("Gemini API Key (AIza… / AQ.…)") },
                textObfuscationMode = if (showKey) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .testTag("onboarding_ai_key")
            )
            TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Key verbergen" else "Key anzeigen") }
        }
    }
}

@Composable
private fun OnboardingSwitchCard(
    title: String,
    text: String,
    checked: Boolean,
    testTag: String,
    onCheckedChange: (Boolean) -> Unit
) {
    FinanceCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.testTag(testTag))
        }
    }
}

@Composable
private fun DoneStep(aiEnabled: Boolean, onFinish: (openSettings: SettingsSubRoute?) -> Unit) {
    Text("Fertig eingerichtet", style = MaterialTheme.typography.headlineSmall)
    Text(
        (if (aiEnabled) "• Ausgaben: manuell, per Beleg-Foto oder CSV-Datei (Tab „Buchungen“)\n"
        else "• Ausgaben: manuell oder per CSV-Datei (Tab „Buchungen“)\n") +
            "• Budgets: im Tab „Budgets“",
        style = MaterialTheme.typography.bodyMedium
    )
    FinanceCard {
        Text(if (aiEnabled) "KI-Funktionen" else "KI-Funktionen sind aus", style = MaterialTheme.typography.titleSmall)
        Text(
            if (aiEnabled) "• Nur mit Gemini API Key nutzbar\n" +
                "• Ändern: Einstellungen → KI-Verbindung"
            else "Einschalten: Einstellungen → KI-Verbindung",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = { onFinish(SettingsSubRoute.MAIN) }) { Text("Einstellungen öffnen") }
    }
    FinanceCard {
        Text("Optional: Automatischer Bankabruf", style = MaterialTheme.typography.titleSmall)
        Text(
            "Holt Buchungen unterstützter Banken per kostenlosem Enable-Banking-Zugang",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(onClick = { onFinish(SettingsSubRoute.BANK_CONNECTION) }) { Text("Bankverbindung einrichten") }
    }
    Text(
        "Erneut starten: Einstellungen → Hilfe & Datenschutz",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
