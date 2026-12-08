// „Darstellung, Benachrichtigungen & Optionen“ card of the main settings list (theme, alerts, app lock,
// savings goals). Used by SettingsMainContent in SettingsScreen.kt.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Savings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.components.ChoiceDropdown
import com.example.ui.components.DropdownOption
import androidx.compose.ui.platform.LocalContext
import com.example.system.BiometricLockHelper
import com.example.ui.components.FinanceCard
import com.example.ui.theme.LocalFinanceColors
import com.example.ui.theme.ThemeMode
import kotlin.math.roundToInt
import com.example.data.prefs.UserSettings

/**
 * Appearance, notifications & options: theme, budget warnings, contract deadline alarm, start day for
 * „Tage übrig“, app lock (with widget amounts) and savings goals.
 */
@Composable
internal fun SettingsPreferencesCard(
    settings: UserSettings,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetBudgetAlertsEnabled: (Boolean) -> Unit,
    onSetBudgetThreshold: (Int) -> Unit,
    onSetContractDeadlineAlertsEnabled: (Boolean) -> Unit,
    onSetContractDeadlineLeadDays: (Int) -> Unit,
    onSetMonthStartDay: (Int) -> Unit,
    onSetAppLockEnabled: (Boolean) -> Unit,
    onSetHideWidgetAmountsWhenLocked: (Boolean) -> Unit,
    onSetSavingsGoalsEnabled: (Boolean) -> Unit
) {
    val ext = LocalFinanceColors.current
    FinanceCard {
        Text("Darstellung, Benachrichtigungen & Optionen", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.height(10.dp))

        // Theme selector
        ChoiceDropdown(
            label = "Farbschema",
            options = listOf(
                DropdownOption(ThemeMode.SYSTEM, "System"),
                DropdownOption(ThemeMode.LIGHT, "Hell"),
                DropdownOption(ThemeMode.DARK, "Dunkel")
            ),
            selected = settings.themeMode,
            onSelect = { onSetThemeMode(it) },
            fieldTestTag = "settings_theme_dropdown"
        )

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))

        // Budget Warning Notifications
        // Local slider state: writing to DataStore on every drag tick made the thumb jump back and forth
        val thresholdSliderState = remember(settings.budgetAlertThresholdPercent) {
            SliderState(
                value = settings.budgetAlertThresholdPercent.toFloat(),
                steps = 6,
                trackRange = 60f..95f
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Budget-Warnungen", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Meldung ab ${thresholdSliderState.value.roundToInt()} % Verbrauch",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.budgetAlertsEnabled,
                onCheckedChange = onSetBudgetAlertsEnabled
            )
        }
        if (settings.budgetAlertsEnabled) {
            Slider(
                state = thresholdSliderState,
                onValueChange = { thresholdSliderState.value = it },
                onValueChangeFinished = { onSetBudgetThreshold(thresholdSliderState.value.roundToInt()) }
            )
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))

        // Contract Cancellation Deadline Warnings (Kündigungswecker)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Kündigungswecker für Verträge", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Erinnert ${settings.contractDeadlineLeadDays} Tage & 3 Tage vor letztem Kündigungstag",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = settings.contractDeadlineAlertsEnabled,
                onCheckedChange = onSetContractDeadlineAlertsEnabled,
                modifier = Modifier.testTag("settings_contract_deadline_switch")
            )
        }
        if (settings.contractDeadlineAlertsEnabled) {
            Spacer(Modifier.height(6.dp))
            ChoiceDropdown(
                label = "Vorlaufzeit",
                options = listOf(7, 14, 30).map { days -> DropdownOption(days, "$days Tage vorher") },
                selected = settings.contractDeadlineLeadDays,
                onSelect = { onSetContractDeadlineLeadDays(it) }
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))

        // Financial month start day
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                // Only drives the "Der Monat hat noch X Tage" counter – budgets & overview always use
                // calendar months, so the label must not promise a shifted financial month.
                Text("Starttag für „Tage übrig“", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Am ${settings.financialMonthStartDay}. (z. B. Gehaltseingang) – zählt nur die verbleibenden Tage in der Übersicht. Budgets laufen weiter nach Kalendermonat.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { onSetMonthStartDay((settings.financialMonthStartDay - 1).coerceAtLeast(1)) }
                ) { Text("-") }
                Text("${settings.financialMonthStartDay}.", fontWeight = FontWeight.Bold)
                TextButton(
                    onClick = { onSetMonthStartDay((settings.financialMonthStartDay + 1).coerceAtMost(28)) }
                ) { Text("+") }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))

        // Option A: Toggleable Biometric App Lock
        // Without biometrics / screen lock the gate can't authenticate and would just let everyone in.
        val lockContext = LocalContext.current
        val deviceLockAvailable = remember { BiometricLockHelper.isDeviceLockAvailable(lockContext) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null, tint = ext.accentText, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("App-Sperre (Biometrie / PIN)", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (deviceLockAvailable) {
                            "Beim Öffnen per Fingerabdruck oder PIN schützen"
                        } else {
                            "Nicht verfügbar: Richte zuerst eine Bildschirmsperre oder Biometrie in den Geräteeinstellungen ein (ab Android 9)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (deviceLockAvailable) MaterialTheme.colorScheme.onSurfaceVariant else ext.warning
                    )
                }
            }
            Switch(
                checked = settings.appLockEnabled,
                onCheckedChange = onSetAppLockEnabled,
                // Turning it OFF must always stay possible
                enabled = deviceLockAvailable || settings.appLockEnabled,
                modifier = Modifier.testTag("settings_app_lock_switch")
            )
        }
        if (settings.appLockEnabled) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Widget-Beträge bei App-Sperre ausblenden", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Zeigt auf dem Homescreen-Widget ••• € statt des echten Betrags",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.hideWidgetAmountsWhenLocked,
                    onCheckedChange = onSetHideWidgetAmountsWhenLocked,
                    modifier = Modifier.testTag("settings_hide_widget_switch")
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(10.dp))

        // Option B: Toggleable Savings Goals
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Savings, contentDescription = null, tint = ext.freeMoney, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("Sparziele anzeigen", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Monatsersparnisse als Sparziel-Fortschritt im Budgets-Tab",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Switch(
                checked = settings.savingsGoalsEnabled,
                onCheckedChange = onSetSavingsGoalsEnabled,
                modifier = Modifier.testTag("settings_savings_goals_switch")
            )
        }
    }
}
