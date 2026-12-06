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
import androidx.compose.material3.FilterChip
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
import com.example.bank.TradeRepublicNotificationService
import com.example.data.model.AccountEntity
import com.example.data.prefs.UserSettings
import com.example.domain.DateUtils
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
    onSetTrLiveEnabled: (Boolean) -> Unit = {},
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
            TradeRepublicLiveSyncCard(
                accounts = accounts,
                settings = settings,
                onSetEnabled = onSetTrLiveEnabled,
                onSetAccountId = onSetTrAccountId,
                onSetReferenceAccountId = onSetTrReferenceAccountId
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
                    "Für Trade Republic steht oben die lokale Live-Übertragung per Benachrichtigung sowie weiterhin der CSV-Import bereit.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TradeRepublicLiveSyncCard(
    accounts: List<AccountEntity>,
    settings: UserSettings,
    onSetEnabled: (Boolean) -> Unit,
    onSetAccountId: (Long?) -> Unit,
    onSetReferenceAccountId: (Long?) -> Unit
) {
    val context = LocalContext.current
    val ext = LocalFinanceColors.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasNotificationAccess by remember {
        mutableStateOf(TradeRepublicNotificationService.isNotificationAccessGranted(context))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationAccess = TradeRepublicNotificationService.isNotificationAccessGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val resolvedTrAccount: AccountEntity? = remember(accounts, settings.tradeRepublicAccountId) {
        settings.tradeRepublicAccountId?.let { id -> accounts.firstOrNull { it.id == id } }
            ?: accounts.firstOrNull { it.name.contains("trade republic", ignoreCase = true) }
    }
    val otherAccounts = remember(accounts, resolvedTrAccount?.id) {
        accounts.filter { it.id != resolvedTrAccount?.id }
    }

    FinanceCard(modifier = Modifier.testTag("tr_live_sync_card")) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Trade Republic Live-Übertragung", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = if (hasNotificationAccess && settings.tradeRepublicLiveSyncEnabled) {
                        "Aktiv · Zahlungen, Überweisungen, Zinsen & Dividenden werden sofort lokal erfasst"
                    } else if (!hasNotificationAccess) {
                        "Benachrichtigungszugriff noch nicht erteilt"
                    } else {
                        "Pausiert · Schalter aktivieren für Live-Buchungen"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hasNotificationAccess && settings.tradeRepublicLiveSyncEnabled) ext.positive else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.tradeRepublicLiveSyncEnabled,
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
            Text("Zielkonto für Trade Republic", style = MaterialTheme.typography.labelLarge)
            FlowButtons {
                accounts.forEach { acc ->
                    FilterChip(
                        selected = resolvedTrAccount?.id == acc.id,
                        onClick = { onSetAccountId(acc.id) },
                        label = { Text(acc.name) },
                        modifier = Modifier.testTag("tr_target_account_${acc.id}")
                    )
                }
            }

            if (otherAccounts.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Referenz-Girokonto für eigene Ein-/Auszahlungen (optional)",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(
                    "Eigene Überweisungen werden sofort als Umbuchung statt als Einnahme gebucht und beim späteren Girokonto-Import duplikatfrei abgeglichen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowButtons {
                    FilterChip(
                        selected = settings.tradeRepublicReferenceAccountId == null,
                        onClick = { onSetReferenceAccountId(null) },
                        label = { Text("Automatisch") },
                        modifier = Modifier.testTag("tr_ref_account_auto")
                    )
                    otherAccounts.forEach { acc ->
                        FilterChip(
                            selected = settings.tradeRepublicReferenceAccountId == acc.id,
                            onClick = {
                                onSetReferenceAccountId(
                                    if (settings.tradeRepublicReferenceAccountId == acc.id) null else acc.id
                                )
                            },
                            label = { Text(acc.name) },
                            modifier = Modifier.testTag("tr_ref_account_${acc.id}")
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        val statsText = if (settings.tradeRepublicImportedCount > 0 && settings.tradeRepublicLastSyncMillis > 0L) {
            "${settings.tradeRepublicImportedCount} Live-Buchung(en) erfasst · zuletzt ${DateUtils.formatDateTimeGerman(settings.tradeRepublicLastSyncMillis)}"
        } else {
            "Noch keine Live-Buchung empfangen · Aktien-/ETF-Käufe, Sparpläne, Saveback & Round-up werden automatisch ignoriert."
        }
        Text(
            text = statsText,
            style = MaterialTheme.typography.labelSmall,
            color = ext.accentText
        )
    }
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
        FlowButtons {
            accounts.forEach { local ->
                FilterChip(
                    selected = account.localAccountId == local.id,
                    enabled = !busy,
                    onClick = { actions.onAssign(account.identificationHash, local.id.takeIf { account.localAccountId != local.id }) },
                    label = { Text(local.name) }
                )
            }
        }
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
