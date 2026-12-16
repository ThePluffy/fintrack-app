// AI cards of the main settings list: budget & saving suggestions, insurance & tariff check and the
// AI connection (Gemini API key, AI / search switches). Used by SettingsMainContent in SettingsScreen.kt.

package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.ai.AiBudgetSuggestion
import com.example.data.model.BudgetPeriod
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import androidx.compose.ui.platform.LocalContext
import com.example.ui.components.ExpandableSectionCard
import com.example.ui.components.FinanceCard
import com.example.ui.theme.LocalFinanceColors
import com.example.viewmodel.AiAuxiliaryState
import com.example.data.prefs.UserSettings

/** AI budget & saving suggestions (collapsible); each suggestion can be adjusted before it is adopted. */
@Composable
internal fun BudgetSuggestionsCard(
    aiState: AiAuxiliaryState,
    onLoadBudgetSuggestions: () -> Unit,
    onAdoptBudgetSuggestionEditable: (AiBudgetSuggestion) -> Unit
) {
    val ext = LocalFinanceColors.current
    ExpandableSectionCard(
        title = "Budget- & Sparvorschläge",
        subtitle = "KI-Empfehlungen – vor Übernahme frei anpassbar",
        initiallyExpanded = aiState.budgetSuggestions.isNotEmpty()
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FilledTonalButton(
                onClick = onLoadBudgetSuggestions,
                enabled = !aiState.isLoadingBudgetSuggestions,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("load_budget_suggestions_btn")
            ) {
                if (aiState.isLoadingBudgetSuggestions) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Analysiere Ausgaben…")
                } else {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Vorschläge jetzt erstellen")
                }
            }

            aiState.budgetSuggestionsError?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
            }

            aiState.budgetSuggestions.forEach { sug ->
                val unitSuffix = if (sug.period == BudgetPeriod.ANNUAL) "/Jahr" else "/Monat"
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (sug.isReallocation) {
                            Text(
                                text = "Budget-Umschichtung",
                                style = MaterialTheme.typography.labelMedium,
                                color = ext.accentText,
                                fontWeight = FontWeight.SemiBold
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "↓ ${sug.reduceBudgetTitle.ifBlank { sug.reduceCategoryName }}",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "auf ${CurrencyUtils.formatEuroCompact(sug.reduceToLimitCents)}$unitSuffix",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ext.positive
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "↑ ${sug.title}",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "auf ${CurrencyUtils.formatEuroCompact(sug.suggestedLimitCents)}$unitSuffix",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ext.accentText
                                )
                            }
                            Text(
                                text = sug.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { onAdoptBudgetSuggestionEditable(sug) },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Anpassen & gemeinsam übernehmen")
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(sug.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Text(
                                    text = CurrencyUtils.formatEuroCompact(sug.suggestedLimitCents) + unitSuffix,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ext.accentText
                                )
                            }
                            Text(
                                text = "${sug.categoryName} · ${sug.reason}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { onAdoptBudgetSuggestionEditable(sug) },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text("Anpassen & übernehmen")
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Insurance & tariff check: last run, monthly background check, manual check and contract upload.
 * Switching the monthly check on goes through [onRequestEnableTariffCheck] (confirmation dialog in SettingsMainContent).
 */
@Composable
internal fun InsuranceTariffCheckCard(
    settings: UserSettings,
    aiState: AiAuxiliaryState,
    onRequestEnableTariffCheck: () -> Unit,
    onSetTariffCheckEnabled: (Boolean) -> Unit,
    onRunInsuranceAndTariffCheck: () -> Unit,
    onCancelContractCheck: () -> Unit,
    onUploadContract: () -> Unit
) {
    val ext = LocalFinanceColors.current
    FinanceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Rounded.Shield, contentDescription = null, tint = ext.accentText)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Versicherungs- & Tarif-Check", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = "Zuletzt aktualisiert: ${DateUtils.formatDateTimeGerman(settings.lastInsuranceCheckMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.accentText,
                    modifier = Modifier.testTag("settings_last_insurance_check")
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Monatlich automatisch prüfen", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Sendet Verträge und Profil monatlich an Google und meldet günstigere Tarife",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.tariffCheckEnabled,
                onCheckedChange = { on -> if (on) onRequestEnableTariffCheck() else onSetTariffCheckEnabled(false) },
                modifier = Modifier.testTag("settings_tariff_check_switch")
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = onRunInsuranceAndTariffCheck,
                enabled = !aiState.isCheckingContracts,
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_run_contract_check_btn")
            ) {
                if (aiState.isCheckingContracts) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Prüfung läuft…")
                } else {
                    Text("Versicherungen & Verträge jetzt prüfen")
                }
            }
            if (aiState.isCheckingContracts) {
                OutlinedButton(
                    onClick = onCancelContractCheck,
                    modifier = Modifier.testTag("settings_cancel_contract_check_btn")
                ) {
                    Text("Abbrechen")
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onUploadContract,
            enabled = !aiState.isAnalyzingContract,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_upload_contract_btn")
        ) {
            if (aiState.isAnalyzingContract) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Analysiere Vertragsdokument…")
            } else {
                Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Vertrag hochladen (PDF / Foto)")
            }
        }
        aiState.contractCheckSummary?.takeIf { it.isNotBlank() }?.let { summary ->
            Spacer(Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            ) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
        aiState.contractCheckError?.let { err ->
            Spacer(Modifier.height(6.dp))
            Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
        }
        aiState.contractUploadError?.let { err ->
            Spacer(Modifier.height(6.dp))
            Text(err, style = MaterialTheme.typography.bodySmall, color = ext.negative)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Hinweis: Unverbindliche KI-Orientierung – keine Finanz-, Rechts- oder Versicherungsberatung. Vor einem Tarifwechsel bitte stets alle Vertragsbedingungen selbst prüfen.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** AI connection: master switch for all AI features, own Gemini API key, Google search and automatic merchant lookup. */
@Composable
internal fun GeminiApiKeyCard(
    settings: UserSettings,
    onSetAiFeaturesEnabled: (Boolean) -> Unit,
    onSetGeminiApiKey: (String) -> Unit,
    onSetAiWebSearchEnabled: (Boolean) -> Unit,
    onSetAutoMerchantLookupEnabled: (Boolean) -> Unit
) {
    val ext = LocalFinanceColors.current
    val aiOn = settings.aiFeaturesEnabled
    val keyContext = LocalContext.current
    val envKeyActive = remember { BuildConfig.GEMINI_API_KEY.trim().trim('"').isNotBlank() }
    // Never pre-filled with the stored key: even hidden, the field's text is readable by accessibility services
    val keyFieldState = remember { TextFieldState() }
    var showKey by remember { mutableStateOf(false) }
    val hasStoredKey = settings.geminiApiKey.isNotBlank()
    val currentInput = keyFieldState.text.toString()

    FinanceCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Rounded.Key,
                contentDescription = null,
                tint = if (hasStoredKey || envKeyActive) ext.positive else ext.accentText,
                modifier = Modifier.size(20.dp)
            )
            Text("KI-Verbindung (Gemini API Key)", style = MaterialTheme.typography.titleSmall)
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("KI-Funktionen nutzen", style = MaterialTheme.typography.bodyMedium)
                Text(
                    if (aiOn) "Beleg-Scan, Vertragsanalyse, Kategorie erkennen, Budgetvorschläge und Tarif-Check"
                    else "Aus: Alle KI-Knöpfe sind ausgeblendet, es wird nichts an Google gesendet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = aiOn,
                onCheckedChange = onSetAiFeaturesEnabled,
                modifier = Modifier.testTag("settings_ai_features_switch")
            )
        }
        if (aiOn) {
        Spacer(Modifier.height(8.dp))
        Text(
            text = when {
                hasStoredKey ->
                    "Aktiv: Eigener Gemini API Key gespeichert – KI-Anfragen laufen direkt über dein Konto."
                envKeyActive ->
                    "Aktiv: Gemini API Key aus lokaler Debug-.env-Konfiguration."
                else ->
                    "Erforderlich für KI-Funktionen (Beleg-Scan, Vertrags-Upload, Tarif-Check & KI-Vorschläge): Kostenloser eigener Key von Google AI Studio. Wird nur auf diesem Gerät gespeichert, verschlüsselt mit dem Android Keystore."
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (hasStoredKey || envKeyActive) ext.positive else MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (!hasStoredKey && !envKeyActive) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    runCatching {
                        keyContext.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("settings_open_aistudio_key_btn")
            ) {
                Text("Kostenlosen Key holen (aistudio.google.com)")
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedSecureTextField(
            state = keyFieldState,
            label = {
                Text(if (hasStoredKey) "Neuen Key eingeben (ersetzt den gespeicherten)" else "Gemini API Key (AIza… / AQ.…)")
            },
            textObfuscationMode = if (showKey) {
                TextObfuscationMode.Visible
            } else {
                TextObfuscationMode.Hidden
            },
            trailingIcon = {
                IconButton(onClick = { showKey = !showKey }) {
                    Icon(
                        imageVector = if (showKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (showKey) "Key verbergen" else "Key anzeigen"
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("settings_gemini_api_key_input")
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = {
                    onSetGeminiApiKey(currentInput)
                    keyFieldState.clearText()
                },
                enabled = currentInput.isNotBlank(),
                modifier = Modifier
                    .weight(1f)
                    .testTag("settings_save_gemini_key_btn")
            ) {
                Text("Key speichern")
            }
            if (hasStoredKey) {
                OutlinedButton(
                    onClick = {
                        keyFieldState.clearText()
                        onSetGeminiApiKey("")
                    },
                    modifier = Modifier.testTag("settings_clear_gemini_key_btn")
                ) {
                    Text("Entfernen")
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Online-Suche über Google", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Die KI darf unbekannte Händler und beim Tarif-Check aktuelle Tarifpreise mit der Google-Suche " +
                        "nachschlagen. Aus: Die KI nutzt nur ihr eigenes Wissen, Vergleichspreise sind dann geschätzt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.aiWebSearchEnabled,
                onCheckedChange = onSetAiWebSearchEnabled,
                modifier = Modifier.testTag("settings_ai_web_search_switch")
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Automatische KI-Händlersuche", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Sucht unbekannte Händler nach CSV-Import, erstem Bankabruf und bei Live-Buchungen selbst " +
                        "(mit Google-Suche). Dabei gehen der Händlername und der Verwendungszweck ohne IBAN, " +
                        "Referenzen und lange Nummern an Google. Braucht die Online-Suche. " +
                        "Aus: Du ordnest selbst zu oder tippst im Buchungsdialog auf „Online erkennen“.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.autoMerchantLookupEnabled && settings.aiWebSearchEnabled,
                onCheckedChange = onSetAutoMerchantLookupEnabled,
                enabled = settings.aiWebSearchEnabled,
                modifier = Modifier.testTag("settings_auto_merchant_lookup_switch")
            )
        }
        } // if (aiOn)
    }
}
