// Settings sub-screen „Hilfe & Datenschutz“: common questions with short answers, the link to the privacy policy
// and the button to restart the setup wizard. Opened from SettingsScreen.kt.

package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.components.ExpandableSectionCard

/** One question of the in-app help. Button names in „…“ must match the app word for word. */
internal data class HelpQuestion(val question: String, val answer: String)

/** Questions under one small heading. */
internal data class HelpTopic(val title: String, val questions: List<HelpQuestion>)

internal val helpTopics = listOf(
    HelpTopic(
        "Konten",
        listOf(
            HelpQuestion(
                "Wie lege ich ein Konto an?",
                "Tippe im Tab „Prognose“ neben „Vermögen & Konten“ auf + und gib den heutigen Kontostand ein."
            ),
            HelpQuestion(
                "Wie trage ich Bargeld ein?",
                "Das Konto „Bargeld“ ist schon da. Wenn du Geld abhebst, lege eine Umbuchung mit der Vorlage " +
                    "„Geld abheben (→ Bargeld)“ an. Bar bezahlte Einkäufe buchst du direkt auf „Bargeld“."
            ),
            HelpQuestion(
                "Mein Kontostand stimmt nicht",
                "Tippe im Tab „Prognose“ auf das Konto und trage den echten Kontostand ein. " +
                    "Alle Konten auf einmal änderst du über das Symbol mit den zwei Pfeilen neben „Vermögen & Konten“."
            )
        )
    ),
    HelpTopic(
        "Buchungen",
        listOf(
            HelpQuestion(
                "Wie kommen Buchungen in die App?",
                "Tippe im Tab „Buchungen“ auf + und wähle „Neue Buchung“, „Beleg scannen (KI)“ oder „CSV importieren“. " +
                    "Automatisch geht es über deine Bank oder die Benachrichtigungen deiner Bank-App."
            ),
            HelpQuestion(
                "Wie importiere ich eine CSV-Datei?",
                "1. Lade die CSV-Datei bei deiner Bank herunter\n" +
                    "2. Tippe im Tab „Buchungen“ auf + und dann auf „CSV importieren“\n" +
                    "3. Wähle Konto und Datei und prüfe die Vorschau\n\n" +
                    "Doppelte Buchungen überspringt FinTrack. PDF-Auszüge funktionieren nicht."
            ),
            HelpQuestion(
                "Wie ändere ich die Kategorie?",
                "Tippe bei der Buchung auf ⋮ und dann auf „Kategorie ändern“. " +
                    "Mit „Kategorie für diesen Händler merken“ gilt sie auch für neue Buchungen."
            ),
            HelpQuestion(
                "Jemand schuldet mir Geld",
                "Tippe bei der Ausgabe auf ⋮ und dann auf „Bekomme ich zurück (verliehen)“. " +
                    "Trage ein, wie viel du zurückbekommst. Dieser Betrag zählt nicht als deine Ausgabe."
            ),
            HelpQuestion(
                "Ich habe Geld zurückbekommen",
                "Tippe beim Zahlungseingang auf ⋮ und dann auf „Als Rückzahlung markieren“. " +
                    "Danach wählst du die passende Ausgabe aus. " +
                    "Kam verliehenes Geld bar zurück, tippe auf der Übersicht auf „Zurückbekommen“."
            ),
            HelpQuestion(
                "Wie verteile ich eine Zahlung auf mehrere Monate?",
                "Öffne die Ausgabe über ⋮ und „Bearbeiten“ und schalte „Auf mehrere Monate verteilen“ ein. " +
                    "Vorgegeben sind 12 Monate, eine andere Anzahl geht auch."
            ),
            HelpQuestion(
                "Wo finde ich versteckte Buchungen?",
                "In den Einstellungen unter „Versteckte Buchungen“. " +
                    "Mit „Zurückholen (wieder im Saldo anzeigen)“ zählt eine Buchung wieder mit."
            )
        )
    ),
    HelpTopic(
        "Umbuchungen",
        listOf(
            HelpQuestion(
                "Warum zählt eine Überweisung nicht als Ausgabe?",
                "Geld zwischen deinen eigenen Konten hast du nicht ausgegeben. FinTrack macht daraus eine Umbuchung. " +
                    "Passt das nicht, ändere die Buchung über ⋮ und „Bearbeiten“."
            ),
            HelpQuestion(
                "Warum steht mein PayPal-Einkauf nicht beim Girokonto?",
                "Er steht beim PayPal-Konto. Beim Girokonto ist die Abbuchung nur eine Umbuchung, sonst würde er doppelt zählen. " +
                    "Wähle im PayPal-Konto unter „PayPal bucht ab von“ dein Girokonto, dann rutscht es nicht ins Minus."
            )
        )
    ),
    HelpTopic(
        "Budgets",
        listOf(
            HelpQuestion(
                "Monatsbudget oder Jahresbudget?",
                "Ein Monatsbudget passt für laufende Ausgaben wie Lebensmittel. " +
                    "Ein Jahresbudget passt für seltene, größere Ausgaben wie Urlaub."
            ),
            HelpQuestion(
                "Was ist „Freies Geld“?",
                "Alles, was in den Monaten dieses Jahres übrig geblieben ist, minus deine Jahresausgaben. " +
                    "Du kannst es sparen oder mit „Teil umlegen“ auf ein Budget verschieben."
            ),
            HelpQuestion(
                "Warum startet mein Monat mit einem Minus?",
                "Im Vormonat hast du mehr ausgegeben als eingenommen. FinTrack zieht das vom neuen Monat ab. " +
                    "Im Tab „Budgets“ schaltest du das auf der Karte „Geplantes freies Geld“ aus."
            )
        )
    ),
    HelpTopic(
        "Fixkosten",
        listOf(
            HelpQuestion(
                "Wie trage ich einen Vertrag ein?",
                "Tippe im Tab „Fixkosten“ neben „Ausgaben & Verträge“ auf + und trage Betrag, Intervall und Kündigungsfrist ein. " +
                    "Jährliche Beträge rechnet FinTrack auf den Monat um."
            ),
            HelpQuestion(
                "Wann werde ich an die Kündigung erinnert?",
                "14 Tage vor dem letzten Kündigungstag und noch einmal 3 Tage davor. " +
                    "Trage dafür beim Vertrag die Kündigungsfrist und „Laufzeit bis“ ein. " +
                    "In den Einstellungen kannst du bei „Kündigungswecker für Verträge“ auch 7 oder 30 Tage wählen."
            )
        )
    ),
    HelpTopic(
        "Bank und KI",
        listOf(
            HelpQuestion(
                "Wie verbinde ich meine Bank?",
                "Öffne in den Einstellungen „Bankverbindung & Live-Übertragung“ und folge den Schritten unter „Einmalig einrichten“. " +
                    "Der Dienst dahinter heißt Enable Banking und ist für eigene Konten kostenlos. " +
                    "FinTrack kann nur lesen, nichts überweisen."
            ),
            HelpQuestion(
                "Wie bucht FinTrack aus Benachrichtigungen?",
                "1. Öffne in den Einstellungen „Bankverbindung & Live-Übertragung“\n" +
                    "2. Schalte „Live-Erfassung per Benachrichtigung“ ein\n" +
                    "3. Tippe auf „Benachrichtigungszugriff in Android freigeben“\n" +
                    "4. Wähle bei deiner Bank das passende Konto\n\n" +
                    "Danach stehen neue Zahlungen sofort in FinTrack."
            ),
            HelpQuestion(
                "Wie schalte ich die KI ein?",
                "1. Öffne in den Einstellungen „KI-Verbindung (Gemini API Key)“\n" +
                    "2. Erstelle über „Kostenlosen Key holen (aistudio.google.com)“ einen Key\n" +
                    "3. Füge ihn in FinTrack ein und tippe auf „Key speichern“\n\n" +
                    "Ohne Key geht nichts an Google."
            )
        )
    ),
    HelpTopic(
        "Daten",
        listOf(
            HelpQuestion(
                "Wie ziehe ich auf ein neues Handy um?",
                "1. Altes Handy: „Backup & Export“ → „Komplettes Backup sichern (JSON)“\n" +
                    "2. Die Datei auf das neue Handy kopieren\n" +
                    "3. Neues Handy: Datei mit „Backup wiederherstellen (JSON)“ öffnen\n\n" +
                    "Einstellungen, Gemini Key und Bankzugang richtest du neu ein."
            ),
            HelpQuestion(
                "Wo liegen meine Daten?",
                "Nur auf deinem Handy, ohne Anmeldung und ohne Cloud. " +
                    "Etwas verlässt das Handy erst, wenn du die KI oder den Bankabruf einrichtest."
            ),
            HelpQuestion(
                "Wie lösche ich alles?",
                "Öffne in den Einstellungen „Daten bereinigen & löschen“. " +
                    "„Alles vollständig löschen“ entfernt deine Finanzdaten und lässt sich direkt danach rückgängig machen. " +
                    "„App komplett zurücksetzen“ löscht auch Einstellungen und Zugänge, und zwar endgültig."
            )
        )
    )
)

private const val PRIVACY_URL = "https://github.com/ThePluffy/fintrack-app/blob/main/PRIVACY.md"

@Composable
internal fun HelpAndPrivacySubscreen(modifier: Modifier, onRestartOnboarding: () -> Unit) {
    val context = LocalContext.current
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("help_privacy_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        helpTopics.forEach { topic ->
            item(key = "topic_${topic.title}") {
                Text(
                    topic.title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            // The key keeps an opened answer open when it is scrolled out of view
            items(topic.questions, key = { it.question }) { entry ->
                ExpandableSectionCard(title = entry.question) {
                    Text(
                        entry.answer,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item(key = "privacy_policy") {
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_URL)))
                    }.onFailure {
                        Toast.makeText(context, "Kein Browser gefunden: $PRIVACY_URL", Toast.LENGTH_LONG).show()
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .testTag("help_open_privacy_policy")
            ) { Text("Datenschutzerklärung öffnen") }
        }
        item(key = "restart_onboarding") {
            OutlinedButton(
                onClick = onRestartOnboarding,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("help_restart_onboarding")
            ) { Text("Einrichtungs-Assistent erneut starten") }
        }
        item(key = "disclaimer") {
            Text(
                "FinTrack rechnet ohne Gewähr und ersetzt keine Finanz-, Steuer-, Rechts- oder Versicherungsberatung.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
