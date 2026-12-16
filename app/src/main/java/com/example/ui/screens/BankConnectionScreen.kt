package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.BuildConfig
import com.example.bank.BankConnection
import com.example.bank.BankInfo
import com.example.bank.LinkedAccount
import com.example.bank.LiveCaptureBanks
import com.example.bank.TradeRepublicNotificationService
import com.example.data.model.AccountEntity
import com.example.data.prefs.UserSettings
import com.example.domain.DateUtils
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import com.example.ui.components.FinanceCard
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.BankUiState

class BankActions(
    val onConfigure: (applicationId: String, keyFile: Uri) -> Unit = { _, _ -> },
    val onLoadBanks: () -> Unit = {},
    val onConnect: (BankInfo) -> Unit = {},
    val onFinish: (String) -> Unit = {},
    val onAssign: (String, Long?) -> Unit = { _, _ -> },
    val onFirstImport: (String) -> Unit = {},
    val onSync: () -> Unit = {},
    val onDisconnect: (String) -> Unit = {},
    val onRemoveAccess: () -> Unit = {}
)

private const val CONTROL_PANEL_URL = "https://enablebanking.com/cp/applications"

@Composable
internal fun BankConnectionSubscreen(
    modifier: Modifier,
    bankState: BankUiState,
    accounts: List<AccountEntity>,
    settings: UserSettings = UserSettings(),
    onSetLiveEnabled: (Boolean) -> Unit = {},
    onSetLiveBankAccount: (String, Long?) -> Unit = { _, _ -> },
    onSetTrAccountId: (Long?) -> Unit = {},
    onSetTrReferenceAccountId: (Long?) -> Unit = {},
    actions: BankActions
) {
    val ext = LocalFinanceColors.current
    var showSetup by rememberSaveable { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
            .testTag("bank_connection_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            LiveCaptureCard(
                accounts = accounts,
                settings = settings,
                onSetEnabled = onSetLiveEnabled,
                onSetTrAccountId = onSetTrAccountId,
                onSetTrReferenceAccountId = onSetTrReferenceAccountId,
                onSetBankAccount = onSetLiveBankAccount
            )
        }

        if (bankState.isBusy) {
            item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        }
        if (bankState.message.isNotBlank()) {
            item {
                FinanceCard {
                    Text(bankState.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("bank_message"))
                }
            }
        }

        items(bankState.connections, key = { it.sessionId }) { connection ->
            ConnectionCard(connection, accounts, bankState.isBusy, actions)
        }

        if (bankState.isConfigured) {
            if (bankState.connections.any { c -> c.accounts.any { it.firstImportDone } }) {
                item {
                    Button(
                        onClick = actions.onSync,
                        enabled = !bankState.isBusy,
                        modifier = Modifier.fillMaxWidth().testTag("bank_sync_btn")
                    ) { Text("Jetzt abrufen") }
                }
            }
            if (bankState.isWaitingForReturn) {
                item { ReturnCard(bankState.isBusy, actions) }
            }
            item { ConnectBankCard(bankState, actions) }
            item {
                FinanceCard {
                    Text("Zugang zu Enable Banking", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Application ID endet auf ${bankState.applicationId.takeLast(4)}. Der Schlüssel liegt verschlüsselt nur auf diesem Handy und ist in keinem Backup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { showSetup = !showSetup }) { Text("Zugang ändern") }
                        TextButton(
                            enabled = !bankState.isBusy,
                            onClick = {
                                if (confirmRemove) actions.onRemoveAccess()
                                confirmRemove = !confirmRemove
                            }
                        ) { Text(if (confirmRemove) "Wirklich löschen?" else "Zugang löschen", color = ext.negative) }
                    }
                }
            }
        }
        if (!bankState.isConfigured || showSetup) {
            item { SetupCard(bankState.isBusy, actions) }
        }
        item {
            Text(
                "Enable Banking ist für die private Nutzung mit eigenen Konten kostenlos. Die App kann Buchungen nur lesen, niemals Geld bewegen. " +
                    "Neue Buchungen erscheinen, sobald die Bank sie fest gebucht hat – abgerufen wird beim Öffnen der App und etwa alle 6 Stunden im Hintergrund. " +
                    "Zusätzlich oder stattdessen bucht die Live-Erfassung oben Zahlungen sofort aus den Push-Mitteilungen deiner Bank-Apps; der Abgleich mit späteren Abrufen und CSV-Importen läuft duplikatfrei.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun LiveCaptureCard(
    accounts: List<AccountEntity>,
    settings: UserSettings,
    onSetEnabled: (Boolean) -> Unit,
    onSetTrAccountId: (Long?) -> Unit,
    onSetTrReferenceAccountId: (Long?) -> Unit,
    onSetBankAccount: (String, Long?) -> Unit
) {
    val context = LocalContext.current
    val ext = LocalFinanceColors.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasNotificationAccess by remember {
        mutableStateOf(TradeRepublicNotificationService.isNotificationAccessGranted(context))
    }
    var installedBankIds by remember { mutableStateOf(installedBankIds(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationAccess = TradeRepublicNotificationService.isNotificationAccessGranted(context)
                installedBankIds = installedBankIds(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val targetByBank: Map<String, AccountEntity?> = remember(accounts, settings) {
        LiveCaptureBanks.ALL.associate { bank ->
            bank.id to TradeRepublicNotificationService.resolveTargetAccount(bank, settings, accounts)
        }
    }
    var showAllBanks by rememberSaveable { mutableStateOf(false) }
    var expandedBankId by rememberSaveable { mutableStateOf<String?>(null) }
    // Installed or already set-up banks first; the long tail stays behind "Alle Banken anzeigen"
    val relevantBanks = LiveCaptureBanks.ALL.filter { bank ->
        bank.id in installedBankIds || targetByBank[bank.id] != null
    }
    val visibleBanks = if (showAllBanks || relevantBanks.isEmpty()) LiveCaptureBanks.ALL else relevantBanks
    val active = hasNotificationAccess && settings.liveCaptureEnabled
    val activeBankCount = LiveCaptureBanks.ALL.count { !it.purposeOnly && targetByBank[it.id] != null }
    val isPurposeSourceActive = LiveCaptureBanks.ALL.any { it.purposeOnly && targetByBank[it.id] != null }

    FinanceCard(modifier = Modifier.testTag("tr_live_sync_card")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Live-Erfassung per Benachrichtigung", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = when {
                        !hasNotificationAccess -> "Benachrichtigungszugriff noch nicht erteilt"
                        !settings.liveCaptureEnabled -> "Pausiert · Schalter aktivieren für Live-Buchungen"
                        activeBankCount == 0 && isPurposeSourceActive -> "Aktiv · PayPal ergänzt nur Verwendungszwecke"
                        activeBankCount == 0 -> "Aktiv · wähle unten für mindestens eine Bank ein Konto"
                        else -> "Aktiv · Zahlungen & Überweisungen von $activeBankCount Bank(en) werden sofort lokal erfasst"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (active && (activeBankCount > 0 || isPurposeSourceActive)) ext.positive else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.liveCaptureEnabled,
                onCheckedChange = onSetEnabled,
                modifier = Modifier.testTag("tr_live_sync_switch")
            )
        }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = { open(context, TradeRepublicNotificationService.buildPermissionSettingsIntent(context)) },
            modifier = Modifier.fillMaxWidth().testTag("tr_open_notification_access_btn")
        ) {
            Text(
                if (hasNotificationAccess) "Benachrichtigungszugriff aktiv ✓ (Einstellungen)"
                else "Benachrichtigungszugriff in Android freigeben"
            )
        }
        if (!hasNotificationAccess && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Hinweis ab Android 13: Falls FinTrack in der Liste ausgegraut ist, öffne Einstellungen → Apps → FinTrack → ⋮ oben rechts → „Eingeschränkte Einstellungen zulassen“.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (accounts.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text("Banken", style = MaterialTheme.typography.labelLarge)
            Text(
                "Tippe eine Bank an und wähle das Konto, auf das ihre Push-Mitteilungen gebucht werden. " +
                    "Gelesen werden nur Mitteilungen der Bank-Apps aus dieser Liste – alle anderen Apps werden sofort verworfen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            visibleBanks.forEach { bank ->
                val target = targetByBank[bank.id]
                val isTr = bank.id == LiveCaptureBanks.TRADE_REPUBLIC_ID
                val expanded = expandedBankId == bank.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { expandedBankId = if (expanded) null else bank.id }
                        .padding(vertical = 8.dp)
                        .testTag("live_bank_${bank.id}"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(bank.displayName, style = MaterialTheme.typography.bodyMedium)
                        if (bank.id in installedBankIds) {
                            Text("App installiert", style = MaterialTheme.typography.labelSmall, color = ext.accentText)
                        }
                    }
                    Text(
                        target?.let { "→ ${it.name}" } ?: "Aus",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (target != null) ext.positive else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (expanded) {
                    if (bank.purposeOnly) {
                        Text(
                            "Wähle dein PayPal-Konto. Die Mitteilungen der PayPal-App werden nicht gebucht, damit nichts doppelt zählt. " +
                                "Sie ergänzen nur den Verwendungszweck, sobald dieselbe Zahlung per Bankabruf oder CSV kommt.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    ChoiceDropdown(
                        label = if (bank.purposeOnly) "PayPal-Konto" else "Zielkonto",
                        placeholder = "Konto wählen",
                        options = buildList<DropdownOption<Long?>> {
                            // Trade Republic has no "Aus": it always falls back to an account named "Trade Republic"
                            if (!isTr) add(DropdownOption(null, "Aus", "live_bank_${bank.id}_off"))
                            accounts.forEach { acc ->
                                add(
                                    DropdownOption(
                                        acc.id,
                                        acc.name,
                                        if (isTr) "tr_target_account_${acc.id}" else "live_bank_${bank.id}_${acc.id}"
                                    )
                                )
                            }
                        },
                        selected = target?.id,
                        onSelect = { accId -> if (isTr) onSetTrAccountId(accId) else onSetBankAccount(bank.id, accId) },
                        fieldTestTag = "live_bank_${bank.id}_dropdown"
                    )
                    if (isTr && target != null) {
                        TradeRepublicReferencePicker(
                            accounts = accounts.filter { it.id != target.id },
                            referenceAccountId = settings.tradeRepublicReferenceAccountId,
                            onSetReferenceAccountId = onSetTrReferenceAccountId
                        )
                    }
                }
            }
            if (relevantBanks.isNotEmpty() && relevantBanks.size < LiveCaptureBanks.ALL.size) {
                TextButton(onClick = { showAllBanks = !showAllBanks }) {
                    Text(if (showAllBanks) "Nur installierte Banken zeigen" else "Alle ${LiveCaptureBanks.ALL.size} Banken anzeigen")
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        val statsText = if (settings.liveCaptureImportedCount > 0 && settings.liveCaptureLastSyncMillis > 0L) {
            "${settings.liveCaptureImportedCount} Live-Buchung(en) erfasst · zuletzt ${DateUtils.formatDateTimeGerman(settings.liveCaptureLastSyncMillis)}"
        } else {
            "Noch keine Live-Buchung empfangen · Aktien-/ETF-Käufe, Sparpläne, Kontostand-Hinweise, TAN-Codes und abgelehnte Zahlungen werden automatisch ignoriert."
        }
        Text(
            text = statsText,
            style = MaterialTheme.typography.labelSmall,
            color = ext.accentText
        )
    }
}

@Composable
private fun TradeRepublicReferencePicker(
    accounts: List<AccountEntity>,
    referenceAccountId: Long?,
    onSetReferenceAccountId: (Long?) -> Unit
) {
    if (accounts.isEmpty()) return
    Spacer(Modifier.height(6.dp))
    Text("Referenz-Girokonto für eigene Ein-/Auszahlungen (optional)", style = MaterialTheme.typography.labelLarge)
    Text(
        "Eigene Überweisungen werden sofort als Umbuchung statt als Einnahme gebucht und beim späteren Girokonto-Import duplikatfrei abgeglichen.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    ChoiceDropdown(
        options = listOf(DropdownOption<Long?>(null, "Automatisch", "tr_ref_account_auto")) +
            accounts.map { acc -> DropdownOption<Long?>(acc.id, acc.name, "tr_ref_account_${acc.id}") },
        selected = referenceAccountId,
        onSelect = onSetReferenceAccountId,
        fieldTestTag = "tr_ref_account_dropdown"
    )
}

/** Banks of [LiveCaptureBanks] whose app is on this device (visible through the manifest's <queries>). */
private fun installedBankIds(context: Context): Set<String> {
    val pm = context.packageManager
    return LiveCaptureBanks.ALL.filter { bank ->
        bank.packageNames.any { pkg -> runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess }
    }.map { it.id }.toSet()
}

@Composable
private fun SetupCard(busy: Boolean, actions: BankActions) {
    val context = LocalContext.current
    var applicationId by rememberSaveable { mutableStateOf("") }
    var keyUri by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            keyUri = uri.toString()
            // The file is named after the application: <application-id>.pem
            val fromName = Regex("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}").find(displayName(context, uri))?.value
            if (fromName != null) applicationId = fromName
        }
    }
    FinanceCard {
        Text("Einmalig einrichten", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        listOf(
            "1. Im Control Panel von Enable Banking mit deiner E-Mail anmelden (kostenlos).",
            "2. Neue Anwendung registrieren: Environment „Production“, Schlüssel im Browser erzeugen und diese Redirect-URL eintragen:"
        ).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text(
            BuildConfig.BANK_REDIRECT_URL,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(vertical = 4.dp)
        )
        FlowButtons {
            OutlinedButton(onClick = { copy(context, BuildConfig.BANK_REDIRECT_URL) }) { Text("URL kopieren") }
            OutlinedButton(onClick = { open(context, Intent(Intent.ACTION_VIEW, Uri.parse(CONTROL_PANEL_URL))) }) {
                Text("Control Panel öffnen")
            }
        }
        listOf(
            "3. Bei der Anwendung „Activate by linking accounts“ wählen und jedes Konto verknüpfen, das die App lesen soll.",
            "4. Damit du nach der Bank-Freigabe automatisch zurückkommst: unterstützte Links für FinTrack erlauben."
        ).forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            OutlinedButton(onClick = {
                open(context, Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, Uri.parse("package:${context.packageName}")))
            }) { Text("Links erlauben") }
        }
        Text("5. Die heruntergeladene .pem-Datei auswählen:", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(
            onClick = { picker.launch(arrayOf("*/*")) },
            modifier = Modifier.testTag("bank_pick_key_btn")
        ) { Text(if (keyUri == null) "Schlüsseldatei wählen" else "Schlüsseldatei gewählt ✓") }
        OutlinedTextField(
            value = applicationId,
            onValueChange = { applicationId = it.trim() },
            label = { Text("Application ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("bank_app_id_field")
        )
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = { keyUri?.let { actions.onConfigure(applicationId, Uri.parse(it)) } },
            enabled = !busy && keyUri != null && applicationId.isNotBlank(),
            modifier = Modifier.fillMaxWidth().testTag("bank_configure_btn")
        ) { Text("Zugang prüfen und speichern") }
    }
}

@Composable
private fun ReturnCard(busy: Boolean, actions: BankActions) {
    var address by remember { mutableStateOf("") }
    FinanceCard {
        Text("Freigabe läuft", style = MaterialTheme.typography.titleSmall)
        Text(
            "Bist du nach der Bank im Browser hängen geblieben (z. B. „Site Not Found“)? Kopiere dort die komplette Adresse aus der Adresszeile und füge sie hier ein. Der Code gilt nur kurz.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text("Adresse aus dem Browser") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("bank_return_field")
        )
        TextButton(
            enabled = !busy && address.isNotBlank(),
            onClick = {
                actions.onFinish(address)
                address = ""
            }
        ) { Text("Freigabe abschließen") }
    }
}

@Composable
private fun ConnectBankCard(bankState: BankUiState, actions: BankActions) {
    var query by rememberSaveable { mutableStateOf("") }
    FinanceCard {
        Text("Bank verbinden", style = MaterialTheme.typography.titleSmall)
        if (bankState.banks.isEmpty()) {
            FilledTonalButton(
                onClick = actions.onLoadBanks,
                enabled = !bankState.isBusy,
                modifier = Modifier.fillMaxWidth().testTag("bank_load_list_btn")
            ) { Text("Bankliste laden") }
        } else {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Bank suchen, z. B. Sparkasse") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("bank_search_field")
            )
            val hits = remember(query, bankState.banks) {
                if (query.trim().length < 2) emptyList()
                else bankState.banks.filter { it.name.contains(query.trim(), ignoreCase = true) }.take(8)
            }
            hits.forEach { bank ->
                Text(
                    "${bank.name} (${bank.country})",
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !bankState.isBusy) { actions.onConnect(bank) }
                        .padding(vertical = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun ConnectionCard(
    connection: BankConnection,
    accounts: List<AccountEntity>,
    busy: Boolean,
    actions: BankActions
) {
    val ext = LocalFinanceColors.current
    var confirmDisconnect by rememberSaveable(connection.sessionId) { mutableStateOf(false) }
    val expired = connection.isExpired(System.currentTimeMillis())
    FinanceCard {
        Text(connection.bankName, style = MaterialTheme.typography.titleMedium)
        Text(
            if (expired) "Freigabe abgelaufen" else "Freigabe gültig bis ${DateUtils.formatDateTimeGerman(connection.validUntilMillis)}",
            style = MaterialTheme.typography.bodySmall,
            color = if (expired) ext.negative else MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (connection.lastError.isNotBlank() && !expired) {
            Text(connection.lastError, style = MaterialTheme.typography.bodySmall, color = ext.negative)
        }
        connection.accounts.forEach { account ->
            Spacer(Modifier.height(10.dp))
            AccountRow(account, accounts, busy, expired, actions)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { actions.onConnect(connection.bank) }, enabled = !busy) { Text("Freigabe erneuern") }
            TextButton(
                enabled = !busy,
                onClick = {
                    if (confirmDisconnect) actions.onDisconnect(connection.sessionId)
                    confirmDisconnect = !confirmDisconnect
                }
            ) { Text(if (confirmDisconnect) "Wirklich trennen?" else "Trennen", color = ext.negative) }
        }
    }
}

@Composable
private fun AccountRow(
    account: LinkedAccount,
    accounts: List<AccountEntity>,
    busy: Boolean,
    expired: Boolean,
    actions: BankActions
) {
    Column {
        Text(
            account.label + account.currency.takeIf { it.isNotBlank() && it != "EUR" }?.let { " ($it)" }.orEmpty(),
            style = MaterialTheme.typography.titleSmall
        )
        Text(
            "Buchungen kommen auf dieses Konto der App:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ChoiceDropdown(
            placeholder = "Konto wählen",
            options = listOf(DropdownOption<Long?>(null, "Nicht zuordnen")) +
                accounts.map { local -> DropdownOption<Long?>(local.id, local.name) },
            selected = account.localAccountId,
            enabled = !busy,
            onSelect = { localId ->
                if (localId != account.localAccountId) actions.onAssign(account.identificationHash, localId)
            }
        )
        when {
            account.localAccountId == null -> Unit
            !account.firstImportDone -> FilledTonalButton(
                onClick = { actions.onFirstImport(account.identificationHash) },
                enabled = !busy && !expired,
                modifier = Modifier.fillMaxWidth().testTag("bank_first_import_btn")
            ) { Text("Erste Buchungen prüfen") }
            else -> Text(
                "Automatisch · zuletzt ${DateUtils.formatDateTimeGerman(account.lastSuccessMillis)}",
                style = MaterialTheme.typography.bodySmall,
                color = LocalFinanceColors.current.accentText
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowButtons(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

private fun copy(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    clipboard?.setPrimaryClip(ClipData.newPlainText("Redirect-URL", text))
}

private fun open(context: Context, intent: Intent) {
    runCatching { context.startActivity(intent) }
}

private fun displayName(context: Context, uri: Uri): String = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }
}.getOrNull().orEmpty()
