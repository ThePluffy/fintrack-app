// Settings sub-screen „Hilfe & Datenschutz“: the in-app guide texts and the button to restart the setup
// wizard. Opened from SettingsScreen.kt.

package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.components.FinanceCard

/** One card of the in-app guide: a title and its bullet points (a single entry is shown as a plain paragraph). */
private data class HelpSection(val title: String, val bullets: List<String>)

private val helpSections = listOf(
    HelpSection(
        "Erste Schritte",
        listOf(
            "Beim ersten Start führt dich der Einrichtungs-Assistent durch Konten sowie Einkommen & Miete. Über den Button oben startest du ihn jederzeit erneut.",
            "Konten legst du im Tab „Prognose“ unter „Vermögen & Konten“ (+) mit dem aktuellen Kontostand an: Girokonto, Depot / Tagesgeld, Wallet / PayPal oder Bargeld.",
            "Buchungen kommen auf fünf Wegen in die App: von Hand („Neue Buchung“), per Beleg-Scan (KI), per CSV-Import, per automatischem Bankabruf oder per Live-Erfassung aus den Benachrichtigungen deiner Bank-App.",
            "Die Einstellungen öffnest du über das Zahnrad oben rechts. Erscheint daneben der Pfeil „Rückgängig“, machst du damit die letzte Änderung rückgängig.",
            "Schnellzugriff ohne App-Start: das Homescreen-Widget (verfügbarer Betrag, „+ Buchung“, „Beleg-Scan“) und die App-Shortcuts beim langen Drücken des App-Symbols."
        )
    ),
    HelpSection(
        "Übersicht",
        listOf(
            "Oben steht, was dir in diesem Monat nach Fixkosten und Budgets noch frei bleibt, samt „≈ X / Tag frei“. Gibt es mehrere Monate, wechselst du über die Monatsauswahl.",
            "„Einnahmen“, „Fixkosten“ und „Gesamtvermögen“ führen per Tippen zum passenden Tab.",
            "Kündigungswecker: Läuft eine Kündigungsfrist bald ab, erscheint eine Karte mit „Ist gekündigt“ und „Behalten / Verlängert“.",
            "„Verliehenes Geld“ zeigt, wie viel du noch zurückbekommst. Ein Tipp öffnet die Liste nach Personen, einen passenden Zahlungseingang verknüpfst du direkt mit „Verknüpfen“.",
            "„Monatsverteilung“: Ein Tipp auf ein Segment zeigt die Buchungen dieser Kategorie.",
            "Prüfkarten fragen nach, wenn FinTrack unsicher ist, z. B. „Versteckte Umbuchungen prüfen“ und „Mögliche doppelte Buchungen“.",
            "„Vertrags- & Sparhinweise“ zeigen günstigere Tarife. Mit „Mein Tarif ist besser“ hältst du fest, was bei einem Wechsel wegfallen würde."
        )
    ),
    HelpSection(
        "Budgets & Freies Geld",
        listOf(
            "Monatsbudgets steuern laufende Ausgaben (z. B. Lebensmittel), Jahresbudgets größere Posten (z. B. Urlaub). Beim Anlegen kannst du direkt eine neue Kategorie erstellen.",
            "Die Kopfkarte zeigt, ob deine Budgets das freie Geld über- oder unterplanen.",
            "„Freies Geld“ ist dein Jahrespool: was in den Monaten übrig blieb, dazu Jahres-Einnahmen (z. B. Zinsen) und das Budget-Guthaben am Monatsende, abzüglich der Jahresausgaben. Hast du davon schon etwas angelegt, zeigt „Noch verfügbar“ den Rest. Mit „Teil umlegen“ verschiebst du Geld auf ein Budget, mit „Monat sparen“ legst du es fest zurück. Hast du mehr ausgegeben als eingenommen, steht dort ein Minus.",
            "Gibst du in einem Monat mehr aus, als er bringt, startet der nächste Monat mit diesem Minus. Auf der Karte „Geplantes freies Geld“ schaltest du das für jeden Monat aus.",
            "„Jahresausgaben ansehen“ listet alle Buchungen, die vom freien Geld des Jahres abgehen, mit und ohne Jahresbudget. Buchungen in einer Jahreskategorie „Sparen“, „Sparplan“ oder „Geldanlage“ zählen nicht als Ausgabe, stehen dort getrennt und lassen sich nicht noch einmal umlegen.",
            "Sparziele erscheinen, sobald du in den Einstellungen „Sparziele anzeigen“ einschaltest.",
            "Budget-Warnungen melden sich ab einem einstellbaren Verbrauch (60–95 %) und wenn ein Budget überzogen ist."
        )
    ),
    HelpSection(
        "Fixkosten & Verträge",
        listOf(
            "Unter „Einnahmen“ und „Ausgaben & Verträge“ trägst du feste Posten ein: monatlich, vierteljährlich, halbjährlich oder jährlich. Nicht-monatliche Posten werden auf den Monat heruntergerechnet.",
            "Posten mit „Vertrag / Abo“ bekommen Kündigungsfrist und Laufzeit. Der Kündigungswecker erinnert 7, 14 oder 30 Tage und nochmals 3 Tage vor dem letzten Kündigungstag.",
            "Verträge kannst du auch per „Vertrag hochladen (PDF / Foto)“ auslesen lassen (KI).",
            "Mit deinen individuellen Tarifdaten und „Günstigster Tarif für mich“ vermeidest du unpassende Wechselvorschläge.",
            "Ein Tipp auf einen Posten springt zu seiner letzten Buchung."
        )
    ),
    HelpSection(
        "Buchungen",
        listOf(
            "Filter: „Ungeprüft“, Ausgaben, Einnahmen, Rückzahlungen, Umbuchungen und Fixposten. Dazu kommen Suche, Sortierung sowie Konto- und Kategoriefilter.",
            "Die Liste zeigt nur, was im Monat wirklich gebucht wurde. Offene Fixposten und umgelegte Beträge aus anderen Monaten stehen ganz unten hinter „Nicht in diesem Monat gebucht“.",
            "Symbole neben dem Tag: Kette = mit einer anderen Buchung verknüpft, Kalender = auf mehrere Monate verteilt, Pfeil = erstattet, Personen = verliehenes Geld. Einzelheiten stehen in der Buchung.",
            "Das ⋮-Menü einer Buchung bietet „Bekomme ich zurück (verliehen)“, „Als Rückzahlung markieren“, „Kategorie ändern“ und „Bearbeiten“. Verstecken und Löschen stehen ganz unten im Bearbeiten-Dialog.",
            "Verliehenes Geld: Trage bei der Ausgabe ein, wie viel du zurückbekommst, auf Wunsch mit Namen. Das kann auch nur ein Teil sein, z. B. 20 € von einem gemeinsamen Essen. Dieser Betrag zählt nicht als deine Ausgabe. Markierst du den Eingang später als Rückzahlung, wählst du dort das verliehene Geld aus. Kommt weniger zurück, bleibt der Rest offen.",
            "Rückzahlungen (Retouren, Erstattungen) werden mit der ursprünglichen Ausgabe verrechnet. Du wählst, in welchem Monat sie zählen.",
            "Eine umgelegte Buchung steht im Monat der Zahlung mit dem bezahlten Betrag, in den anderen Monaten unter „Umgelegte Beträge“ mit ihrem Anteil. Zählt sie im Monat der Zahlung noch nicht, ist sie dort ausgegraut.",
            "Im Bearbeiten-Dialog: „Kategorie für diesen Anbieter merken“ und der Schalter „Auf mehrere Monate verteilen“ (12 Monate oder eine andere Anzahl). Seltener Gebrauchtes liegt unter „Weitere Optionen“: Rückzahlungen der Ausgabe, mit Fixkosten verknüpfen (bei 12 Monaten: bestehender oder neuer Jahres-Fixposten), „Nachzahlung – auf mehrere Monate verteilen“ und Kosten abziehen für Einnahmen sowie „Teil einer Buchung ändern / aufteilen“ (z. B. beim Einkauf Bargeld abgehoben).",
            "Bargeld: Umbuchung „Geld abheben (→ Bargeld)“ oder „Bargeld → Konto“. Das Bargeld-Konto wird bei Bedarf automatisch angelegt.",
            "Versteckte Buchungen zählen nicht zum Saldo. Du holst sie unter „Einstellungen → Versteckte Buchungen“ zurück."
        )
    ),
    HelpSection(
        "Prognose & Was-wäre-wenn-Planer",
        listOf(
            "„Vermögen & Konten“ zeigt alle Konten und dein Gesamtvermögen.",
            "„Kontostände übernehmen“ (Symbol neben der Überschrift) gleicht die App-Salden mit dem echten Kontostand ab, von der Bank oder von Hand eingegeben. Spätere Buchungen werden darauf aufgerechnet.",
            "Beim Löschen eines Kontos verschiebst du seine Buchungen mit „Umbuchen & löschen“ auf ein anderes Konto.",
            "Trends der letzten 6 Monate, Prognose für den Monat und Jahresübersicht mit Überschuss oder Fehlbetrag.",
            "„Versicherungscheck & Lebenssituation“: Verträge hochladen, Lebenssituations-Profil pflegen und Verträge als Fixposten übernehmen.",
            "Der „Was-wäre-wenn-Planer“ simuliert neue Fixkosten, Einnahmen und Budgets (auch geteilt, z. B. : 2) und zeigt den Verlauf über 3 bis 24 Monate. Deine echten Daten bleiben dabei unverändert."
        )
    ),
    HelpSection(
        "Umbuchungen & PayPal",
        listOf(
            "Überweisungen zwischen deinen eigenen Konten werden als Umbuchung zusammengeführt und zählen weder als Ausgabe noch als Einnahme. Liegt erst eine Seite vor, ergänzt FinTrack die andere, sobald dein Name schon von einer früheren Umbuchung zwischen den beiden Konten bekannt ist.",
            "Importierst du Girokonto und PayPal, wird jede Abbuchung von PayPal und jede Gutschrift von PayPal auf einem deiner Konten (außer Bargeld) ohne Nachfrage zur Umbuchung, auch wenn PayPal nur einen Teil eines Einkaufs abbucht. Der Einkauf zählt nur im PayPal-Konto. Fehlt die PayPal-Seite einer Gutschrift noch, ergänzt FinTrack sie. Willst du eine davon doch als Ausgabe oder Einnahme, änderst du die Buchung.",
            "Im PayPal-Konto wählst du unter „PayPal bucht ab von“ dein Bankkonto. Reicht das PayPal-Guthaben nicht, bleibt PayPal bei 0 € und beim Bankkonto steht, was noch abgebucht wird.",
            "Aufgelöste PayPal-Reservierungen („Rückbuchung allgemeiner Einbehaltung“) sind keine Einnahme und werden automatisch versteckt.",
            "„Versteckte Umbuchungen prüfen“ klärt Sonderfälle. Mit „Alle …“ entscheidest du alle Fälle auf einmal."
        )
    ),
    HelpSection(
        "CSV-Import",
        listOf(
            "Über „CSV-Import“ (Übersicht) oder + → „CSV importieren“ (Buchungen) wählst du Zielkonto und Datei. Erkannt werden Commerzbank, PayPal, Trade Republic und allgemeine CSV-Dateien; PDF-Auszüge nicht.",
            "Doppelte, bereits importierte oder versteckte Buchungen werden übersprungen. Live-Buchungen werden erkannt und mit der Bankbuchung zusammengeführt.",
            "Unbekannte Händler sucht FinTrack mit KI online (überspringbar). Kategorien und Fixposten-Zuordnungen kannst du als Regeln merken."
        )
    ),
    HelpSection(
        "Live-Erfassung per Benachrichtigung (optional)",
        listOf(
            "Unter „Einstellungen → Bankverbindung & Live-Übertragung“ liest FinTrack auf Wunsch die Push-Benachrichtigungen von 33 Bank-Apps (u. a. Sparkasse, VR Banking, N26, ING, DKB, comdirect, Commerzbank, Trade Republic) und bucht sie sofort.",
            "Einrichtung: Live-Erfassung einschalten, „Benachrichtigungszugriff in Android freigeben“ und je Bank das Konto wählen. Banken ohne gewähltes Konto bleiben aus (Ausnahme Trade Republic: dann ein Konto mit „Trade Republic“ im Namen). Ist FinTrack in der Android-Liste ausgegraut (ab Android 13), erst „Eingeschränkte Einstellungen zulassen“.",
            "Gebucht werden Kartenzahlungen, Überweisungen, Zahlungseingänge, Erstattungen, Bargeldabhebungen, Zinsen und Dividenden. Ignoriert werden u. a. abgelehnte und vorgemerkte Zahlungen, TAN- und Sicherheitsmeldungen, reine Kontostandsmeldungen, Wertpapierkäufe und Sparpläne.",
            "Trade Republic: Eigene Ein- und Auszahlungen werden sofort als Umbuchung zum Referenz-Girokonto gebucht (wählbar, sonst automatisch).",
            "Kommt dieselbe Buchung später per CSV oder Bankabruf, erkennt FinTrack sie (Bankdatum 1 Tag vor bis 4 Tage nach der Benachrichtigung) und führt beide zusammen.",
            "PayPal: Wählst du in der Liste dein PayPal-Konto, ergänzt FinTrack den Verwendungszweck aus den Benachrichtigungen der PayPal-App, sobald dieselbe Zahlung per Bankabruf oder CSV kommt. Gebucht wird daraus nichts, damit nichts doppelt zählt.",
            "TAN-Apps und Wallets sind bewusst nicht dabei."
        )
    ),
    HelpSection(
        "Automatischer Bankabruf über Enable Banking (optional)",
        listOf(
            "Für private Nutzung mit eigenen Konten kostenlos. Die App hat nur Lesezugriff und kann keine Überweisungen auslösen.",
            "Einrichtung unter „Bankverbindung“ → „Einmalig einrichten“: 1. im Control Panel von Enable Banking anmelden, 2. Anwendung mit Environment „Production“ anlegen und die angezeigte Redirect-URL eintragen, 3. „Activate by linking accounts“ wählen und deine Konten verknüpfen, 4. „Links erlauben“ (ab Android 12), 5. die .pem-Datei mit „Schlüsseldatei wählen“ auswählen und „Zugang prüfen und speichern“.",
            "Danach „Bank verbinden“ → „Bankliste laden“, Bank suchen und bei der Bank freigeben. Öffnet sich FinTrack danach nicht von selbst, kopiere die Adresse aus dem Browser in „Adresse aus dem Browser“ und tippe „Freigabe abschließen“.",
            "Je Bankkonto das Konto in der App wählen und „Erste Buchungen prüfen“. Danach ruft FinTrack beim Öffnen und etwa alle 6 Stunden automatisch ab; „Jetzt abrufen“ holt sofort neue Buchungen.",
            "Die Freigabe gilt je nach Bank bis zu 180 Tage. Danach „Freigabe erneuern“."
        )
    ),
    HelpSection(
        "KI-Funktionen mit eigenem Gemini API Key (optional)",
        listOf(
            "Alle Kernfunktionen laufen ohne KI. Für die KI brauchst du einen kostenlosen eigenen Key: „Kostenlosen Key holen (aistudio.google.com)“ → „Create API key“ → Key unter „Einstellungen → KI-Verbindung (Gemini API Key)“ einfügen → „Key speichern“.",
            "Beleg-Scan: Kassenbon fotografieren oder aus der Galerie wählen.",
            "„Vertrag hochladen (PDF / Foto)“ liest Anbieter, Betrag, Fristen, Tarifdaten und einen Auszug mit Leistungen, Preisen und Klauseln aus. Für einen vorhandenen Vertrag öffnest du den Fixposten und tippst auf „Vertrag einlesen (PDF / Foto)“. Das Dokument selbst wird nicht gespeichert.",
            "„Versicherungs- & Tarif-Check“ prüft deine Verträge passend zu deinem Lebenssituations-Profil und nutzt dabei die eingelesenen Vertragsdaten. Mit „Online-Suche über Google“ sucht er aktuelle Preise; das gehört nicht zum Gratis-Kontingent von Gemini. Ohne Suche sind Vergleichspreise geschätzt, das steht dann beim Hinweis. „Monatlich automatisch prüfen“ ist standardmäßig aus; eingeschaltet gehen einmal im Monat Verträge und Profil an Google, und du wirst über günstigere Tarife benachrichtigt.",
            "Ob du KI und Online-Suche nutzen willst, fragt der Einrichtungsassistent. „KI-Funktionen nutzen“ unter Einstellungen → KI-Verbindung blendet alle KI-Knöpfe aus, „Online-Suche über Google“ schaltet nur die Google-Suche ab.",
            "Händlererkennung: „Online erkennen (Google)“ im Buchungsdialog (ohne Online-Suche: „Mit KI erkennen“). Mit dem Schalter „Automatische KI-Händlersuche“ (standardmäßig aus) sucht FinTrack unbekannte Händler zusätzlich selbst: nach einem CSV-Import, beim ersten Bankabruf und für Live-Buchungen (mit Google-Suche). Gelernte Händler-Regeln haben Vorrang.",
            "„Budget- & Sparvorschläge“: KI-Empfehlungen, die du vor der Übernahme frei anpassen kannst."
        )
    ),
    HelpSection(
        "Einstellungen, Sicherheit & Widget",
        listOf(
            "„Kategorien verwalten“: anlegen, sortieren („Meistbenutzt nach oben“), umziehen & löschen. „Händler-Regeln verwalten“: Regeln anlegen und auf bestehende Buchungen anwenden.",
            "„Darstellung, Benachrichtigungen & Optionen“: Farbschema, Budget-Warnungen, Kündigungswecker, Starttag für „Tage übrig“ (nur für den Tage-Zähler, z. B. dein Gehaltstag) und Sparziele.",
            "„App-Sperre (Biometrie / PIN)“ schützt die App beim Öffnen und sperrt nach über 60 Sekunden im Hintergrund erneut. Optional blendet „Widget-Beträge bei App-Sperre ausblenden“ die Beträge im Widget aus.",
            "„Fehler-Protokoll (Logs)“: Einträge kopieren, z. B. für eine Fehlermeldung auf GitHub, oder bereinigen."
        )
    ),
    HelpSection(
        "Backup, Gerätewechsel & Löschen",
        listOf(
            "„Backup & Export“: „Komplettes Backup sichern (JSON)“, „Backup wiederherstellen (JSON)“ und „Buchungen als CSV exportieren“.",
            "Es gibt keine Cloud-Synchronisation. Erstelle deshalb vor jedem Handywechsel ein JSON-Backup.",
            "Das Backup enthält alle Finanzdaten (Konten, Buchungen, Budgets, Fixkosten, Regeln, Sparziele, Profil), aber keine Einstellungen. Gemini Key, Bankzugang (.pem-Datei, Application ID), Live-Erfassung samt Bank-Zuordnungen, App-Sperre und Optionen richtest du auf dem neuen Gerät neu ein.",
            "„Daten bereinigen & löschen“: doppelte Buchungen streichen, nur Buchungen löschen oder alle Finanzdaten löschen (direkt danach rückgängig machbar; Gemini Key, Einstellungen und Bankzugang bleiben). „App komplett zurücksetzen“ entfernt zusätzlich Einstellungen, Gemini Key, Bankzugang und Fehler-Protokoll – wie neu installiert und nicht rückgängig zu machen.",
            "Der Gemini Key ist mit dem Android Keystore verschlüsselt. Bei einer Übertragung von Gerät zu Gerät kann das neue Handy ihn nicht lesen, du gibst ihn dort neu ein."
        )
    ),
    HelpSection(
        "Datenschutz & lokale Datenspeicherung",
        listOf(
            "Offline-First: Alle Daten liegen nur lokal auf deinem Gerät. Es gibt kein Benutzerkonto, keine eigenen Server und kein Tracking.",
            "Google Gemini (nur mit deinem Key): beim Beleg-Scan das Foto, beim Vertrags-Upload das Dokument und dein Profil, beim Tarif-Check Vertragsdaten samt Vertragsauszug und Profil (mit Online-Suche auch für die Suche nach aktuellen Tarifen), bei Budgetvorschlägen eine Zusammenfassung deiner Finanzen. Zur Händlererkennung gehen der Händlername und der Verwendungszweck ohne IBAN, Referenzen und lange Nummern an Google – automatisch nach Importen und für Live-Buchungen (dann der Text der Benachrichtigung) nur, wenn du „Automatische KI-Händlersuche“ einschaltest.",
            "Enable Banking (nur mit deinem Zugang): Umsätze und Kontostand werden über api.enablebanking.com von deiner Bank abgerufen.",
            "Benachrichtigungszugriff: Ausgewertet werden nur Benachrichtigungen der gelisteten Bank-Apps. Alle anderen werden ungelesen verworfen.",
            "Details stehen in der Datenschutzerklärung (PRIVACY.md) im GitHub-Projekt."
        )
    ),
    HelpSection(
        "Haftungsausschluss (Keine Beratung)",
        listOf(
            "FinTrack dient ausschließlich der unverbindlichen privaten Finanzübersicht. Sämtliche Berechnungen, Prognosen sowie KI-gestützten Vertrags-, Tarif-, Budget- und Versicherungseinschätzungen erfolgen ohne Gewähr und können Fehler enthalten. Sie stellen ausdrücklich keine Finanz-, Anlage-, Steuer-, Rechts- oder Versicherungsberatung dar. Prüfe vor Vertragsabschlüssen, Kündigungen oder Tarifwechseln stets alle Originalunterlagen und Tarifbedingungen eigenverantwortlich."
        )
    )
)

@Composable
internal fun HelpAndPrivacySubscreen(modifier: Modifier, onRestartOnboarding: () -> Unit) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("help_privacy_subscreen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            OutlinedButton(
                onClick = onRestartOnboarding,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("help_restart_onboarding")
            ) { Text("Einrichtungs-Assistent erneut starten") }
        }

        helpSections.forEachIndexed { index, section ->
            item {
                FinanceCard {
                    Text("${index + 1}. ${section.title}", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = section.bullets.singleOrNull()
                            ?: section.bullets.joinToString("\n") { "• $it" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
