# FinTrack

**FinTrack** ist eine datenschutzfreundliche Offline-First-Finanz-App für Android (ab Android 7.0 / API 24). Alle Konten, Buchungen, Budgets, Fixkosten und Regeln liegen lokal auf deinem Smartphone – ohne Registrierung, ohne Cloud-Zwang und ohne Abo.

Optionale Zusatzfunktionen wie **KI-Beleg-Scan, Vertrags-PDF-Analyse & Tarif-Check** (über einen kostenlosen eigenen Google Gemini API Key) sowie **automatischer Bankabruf** (über einen kostenlosen privaten Enable-Banking-Zugang) nutzen deine eigenen Zugangsdaten, sodass niemals fremde Server dazwischengeschaltet sind.

---

## Funktionen im Überblick

- **Übersicht, Tagesbudget & Homescreen-Widget:** Monatsübersicht nach Abzug aller Fixkosten und Budgets inklusive `≈ X €/Tag frei`, Prüfkarten für unklare Umbuchungen und mögliche doppelte Buchungen, Homescreen-Widget und App-Shortcuts.
- **Monats- & Jahresbudgets, Freies Geld & Sparziele:** Getrennte Steuerung laufender Ausgaben (z. B. Lebensmittel) und jährlicher Rücklagen (z. B. Urlaub), Jahrespool „Freies Geld“ zum Umlegen oder Sparen, Übernahme eines Minus in den nächsten Monat (pro Monat abschaltbar), Sparziele und Budget-Warnungen.
- **Fixkosten, Vertragsverwaltung & Kündigungswecker:** Monatliche, vierteljährliche, halbjährliche und jährliche Verträge mit Kündigungsfristen in Tagen oder Monaten, automatischer Verlängerung ungekündigter Verträge, Laufzeitende, anteiliger Monatsumrechnung und Erinnerung 7/14/30 Tage sowie 3 Tage vor Kündigungsschluss („Ist gekündigt“ / „Behalten / Verlängert“).
- **Verliehenes Geld („Wer schuldet mir noch Geld?“):** Eine Ausgabe ganz oder teilweise als verliehen markieren, auf Wunsch mit Namen. Der Betrag zählt nicht als eigene Ausgabe, Rückzahlungen werden damit verknüpft und zählen nicht als Einnahme. Eine Liste zeigt, wie viel noch offen ist und bei wem.
- **Buchungen im Detail:** Rückzahlungen mit der Original-Ausgabe verrechnen, Bargeld-Konto (Abheben, Einzahlen, Bargeld beim Einkauf), Buchungen aufteilen, Kosten und Nachzahlungen auf mehrere Monate verteilen, Ausgaben als Kosten einer Einnahme abziehen, gelernte Kategorien und Händler-Regeln.
- **Umbuchungen & PayPal:** Überweisungen zwischen eigenen Konten sowie Abbuchungen und Gutschriften von PayPal werden automatisch als Umbuchung erkannt und zählen nicht doppelt.
- **Live-Erfassung per Benachrichtigung (Optional):** Push-Benachrichtigungen von 33 Bank-Apps (u. a. Sparkasse, VR Banking, N26, ING, DKB, comdirect, Commerzbank, Trade Republic) werden lokal ausgewertet und sofort gebucht; spätere CSV- oder Bankimporte erkennen diese Buchungen und führen sie zusammen.
- **CSV-Import:** Commerzbank, PayPal, Trade Republic und allgemeine CSV-Dateien, mit Duplikatschutz. Vorgemerkte und unlesbare Zeilen werden übersprungen und im Import-Dialog gezählt. Sicher doppelte Buchungen (dieselbe Bankzeile) werden gestrichen; bei nur gleich aussehenden Buchungen (gleicher Tag, Händler, Betrag) fragt die Übersicht unter „Mögliche doppelte Buchungen“ nach.
- **Automatischer Bankabruf (Optional):** Direkter Lesezugriff auf unterstützte Bankkonten über [Enable Banking](https://enablebanking.com/) (für private Nutzung mit eigenen Konten kostenlos), inklusive Kontostand-Abgleich.
- **KI-Assistent mit eigenem API Key (Optional):**
  - Kassenbons per Kamera oder Foto scannen
  - Versicherungs- & Vertragsdokumente (PDF/Foto) automatisch auslesen
  - Individueller Versicherungs- & Tarif-Check passend zur Lebenssituation (auf Wunsch monatlich automatisch)
  - KI-Händlererkennung & anpassbare Budget- und Sparvorschläge
- **Vermögen, Prognose & Was-wäre-wenn-Planer:** Konten mit echtem Kontostand als Anker, Trends, Jahresübersicht und risikofreie Simulation neuer Einnahmen, Verträge oder Budgets über bis zu 24 Monate, mit speicherbaren Szenarien zum Vergleichen.
- **Sicherheit & Portabilität:** Optionale Biometrie-/PIN-Sperre (auch für Widget-Beträge), vollständiges lokales JSON-Backup und CSV-Export.

---

## Installation (für Nutzer)

1. Lade auf der **Releases**-Seite dieses Projekts die aktuelle `.apk`-Datei herunter.
2. Öffne die heruntergeladene Datei auf deinem Android-Smartphone (erlaube bei Bedarf einmalig die Installation aus deinem Browser / Dateimanager).
3. **Tipp für automatische Updates:** Füge die GitHub-Repository-URL in [Obtainium](https://github.com/ImranR98/Obtainium) hinzu, um neue Versionen direkt auf dem Handy zu beziehen.

---

## Kurzanleitung & Erste Schritte

*(Eine ausführlichere Anleitung zu allen Tabs findest du jederzeit direkt in der App unter **Einstellungen → Hilfe, Anleitung & Datenschutz**.)*

### 1. Konten, Fixkosten & Buchungen anlegen
FinTrack startet komplett leer – ohne vorgegebene Konten oder Beispieldaten. Beim ersten Start führt dich ein kurzer **Einrichtungs-Assistent** durch Konten sowie Einkommen & Miete (jederzeit überspringbar und unter **Einstellungen → Hilfe, Anleitung & Datenschutz** erneut startbar).

1. **Konten einrichten:** Lege im Assistenten oder später im Tab **Prognose** unter **Vermögen & Konten** (+) deine Konten (Girokonto, Depot / Tagesgeld, Wallet / PayPal, Bargeld) mit dem aktuellen Kontostand an. Über **Kontostände übernehmen** gleichst du die Salden später jederzeit mit dem echten Kontostand ab.
2. **Fixkosten eintragen:** Hinterlege im Tab **Fixkosten** regelmäßige Einnahmen (Gehalt) und Ausgaben (Miete, Strom, Versicherungen, Abos) – manuell oder per Vertrags-Upload. Für Verträge mit Kündigungsfrist erinnert dich der **Kündigungswecker** rechtzeitig.
3. **Buchungen erfassen:** Buchungen kommen auf fünf Wegen in die App – von Hand (**Neue Buchung**), per **Beleg-Scan**, per **CSV-Import**, per automatischem **Bankabruf** oder per **Live-Erfassung** aus den Benachrichtigungen deiner Bank-App. Bereits importierte oder versteckte Buchungen werden bei späteren Importen automatisch übersprungen.
4. **Budgets festlegen:** Im Tab **Budgets** steuerst du laufende Ausgaben (Monatsbudgets) und größere Posten (Jahresbudgets). Was übrig bleibt, landet im Jahrespool **Freies Geld**.

### 2. Die Tabs im Überblick
- **Übersicht:** verfügbarer Betrag und `≈ X / Tag frei`, Kündigungswecker, verliehenes Geld, Monatsverteilung, Prüfkarten für Umbuchungen und mögliche doppelte Buchungen sowie Vertrags- & Sparhinweise.
- **Budgets:** Monats- und Jahresbudgets, **Freies Geld** mit **Teil umlegen**, **Monat sparen** und **Jahresausgaben ansehen**, Sparziele (in den Einstellungen einschaltbar).
- **Fixkosten:** feste Einnahmen, **Ausgaben & Verträge** mit Kündigungsfrist, Laufzeit und individuellen Tarifdaten.
- **Buchungen:** Filter (u. a. **Ungeprüft**), Suche, ausstehende Fixposten und das ⋮-Menü mit **Bekomme ich zurück (verliehen)**, **Als Rückzahlung markieren**, **Kategorie ändern** und **Bearbeiten**. Verstecken und Löschen stehen ganz unten im Bearbeiten-Dialog, der CSV-Import unter + → **CSV importieren**.
- **Prognose:** Konten und Gesamtvermögen, Trends, Jahresübersicht, Versicherungscheck & Lebenssituation sowie der **Was-wäre-wenn-Planer** (Verlauf über 3–24 Monate). Pläne kannst du speichern und unter **Vergleichen mit** gegenüberstellen.

### 3. Umbuchungen, PayPal, verliehenes Geld & Rückzahlungen
- **Eigene Umbuchungen:** Überweisungen zwischen deinen in der App angelegten Konten werden zusammengeführt und zählen nicht als Ausgabe. Liegt erst eine Seite vor (z. B. der Eingang auf dem Girokonto, aber noch kein CSV vom Broker), ergänzt FinTrack die andere, sobald dein Name schon von einer früheren Umbuchung zwischen den beiden Konten bekannt ist.
- **PayPal-Abgleich:** Importierst du Girokonto und PayPal, wird jede Abbuchung von PayPal und jede Gutschrift von PayPal auf einem deiner Konten (außer Bargeld) ohne Nachfrage zur Umbuchung. Der Einkauf zählt nur im PayPal-Konto. Soll eine davon doch als Ausgabe oder Einnahme zählen, änderst du die Buchung. Wählst du im PayPal-Konto unter **PayPal bucht ab von** dein Bankkonto, geht PayPal nicht mehr ins Minus: Beim Bankkonto steht, was noch abgebucht wird. Aufgelöste PayPal-Reservierungen werden automatisch versteckt. Sonderfälle klärst du auf der **Übersicht** unter **Versteckte Umbuchungen prüfen**.
- **Verliehenes Geld:** Über **Bekomme ich zurück (verliehen)** trägst du ein, wie viel einer Ausgabe du zurückbekommst. Kommt das Geld, markierst du den Eingang als Rückzahlung und wählst das verliehene Geld aus. Ein Rest bleibt offen. Barzahlungen markierst du auf der Übersicht mit **Zurückbekommen**.
- **Rückzahlungen:** Retouren und Erstattungen markierst du über das ⋮-Menü einer Buchung mit **Als Rückzahlung markieren** und verrechnest sie mit der ursprünglichen Ausgabe.
- **Bargeld:** **Geld abheben (→ Bargeld)** und **Bargeld → Konto** buchen auf ein Bargeld-Konto, das bei Bedarf automatisch angelegt wird. Mit **Teil einer Buchung ändern / aufteilen** trennst du z. B. beim Einkauf abgehobenes Bargeld ab.

### 4. Live-Erfassung per Benachrichtigung (optional)
Unter **Einstellungen → Bankverbindung & Live-Übertragung** kann FinTrack die Push-Benachrichtigungen von 33 Bank-Apps lokal auswerten und Zahlungen sofort buchen:
1. **Live-Erfassung** einschalten und **Benachrichtigungszugriff in Android freigeben** (ist FinTrack ab Android 13 ausgegraut, vorher unter *Apps → FinTrack → ⋮* **Eingeschränkte Einstellungen zulassen**).
2. Für jede Bank, deren Benachrichtigungen gebucht werden sollen, ein Konto wählen. Banken ohne gewähltes Konto bleiben aus. Ausnahme Trade Republic: Ohne gewähltes Konto wird ein Konto genommen, dessen Name „Trade Republic“ enthält.
3. Gebucht werden Kartenzahlungen, Überweisungen, Zahlungseingänge, Erstattungen, Bargeldabhebungen, Zinsen und Dividenden; abgelehnte oder vorgemerkte Zahlungen, TAN- und Sicherheitsmeldungen, Kontostandsmeldungen, Wertpapierkäufe und Sparpläne werden ignoriert.
4. Bei **Trade Republic** werden eigene Ein- und Auszahlungen sofort als Umbuchung zum (optional wählbaren) **Referenz-Girokonto** gebucht.

Kommt dieselbe Buchung später per CSV-Import oder Bankabruf, erkennt FinTrack sie (Bankdatum 1 Tag vor bis 4 Tage nach der Benachrichtigung) und führt beide zusammen. TAN-Apps und Wallets sind bewusst nicht dabei.

**PayPal:** Der Bankabruf liefert zu PayPal-Zahlungen oft nur den Namen. Wählst du in der Liste bei **PayPal** dein PayPal-Konto, ergänzt FinTrack den Verwendungszweck aus den Benachrichtigungen der PayPal-App, sobald dieselbe Zahlung (Betrag, Richtung, Name, Datum) per Bankabruf oder CSV kommt. Aus der Benachrichtigung selbst wird nichts gebucht, damit nichts doppelt zählt.

### 5. Optionale KI-Funktionen kostenlos aktivieren
Damit für niemanden laufende Serverkosten entstehen, nutzt FinTrack das **Bring-Your-Own-Key-Prinzip**:
1. Öffne [aistudio.google.com/apikey](https://aistudio.google.com/apikey) und melde dich mit deinem Google-Konto an.
2. Erstelle über **Create API key** einen kostenlosen Gemini API Key.
3. Öffne in FinTrack **Einstellungen → KI-Verbindung (Gemini API Key)**, füge den Schlüssel ein und tippe auf **Key speichern**.

Den Key kannst du auch direkt im Einrichtungsassistenten eintragen; dort fragt FinTrack auch, ob du KI-Funktionen und die Online-Suche über Google nutzen willst. Danach stehen Beleg-Scan, Vertrags-Upload, **Versicherungs- & Tarif-Check** (**Monatlich automatisch prüfen** ist standardmäßig aus), **Online erkennen (Google)** und **Budget- & Sparvorschläge** zur Verfügung. Der Key wird mit dem Android Keystore verschlüsselt gespeichert. Mit **KI-Funktionen nutzen** schaltest du alles ab, mit **Online-Suche über Google** nur die Google-Suche. Mit dem Schalter **Automatische KI-Händlersuche** (standardmäßig aus) sucht FinTrack unbekannte Händler nach CSV-Importen, beim ersten Bankabruf und für Live-Buchungen selbst per KI mit Google-Suche; dabei gehen der Händlername und der Verwendungszweck ohne IBAN, Referenzen und lange Nummern an Google.

### 6. Optionalen Bankabruf (Enable Banking) einrichten
Für den automatischen Abruf von Bankbuchungen folge der Schritt-für-Schritt-Anleitung unter **Einstellungen → Bankverbindung & Live-Übertragung → Einmalig einrichten**:
1. Kostenlos im [Enable Banking Control Panel](https://enablebanking.com/cp/applications) anmelden.
2. Neue Anwendung (`Environment: Production`) anlegen, die in der App angezeigte Redirect-URL eintragen und die `.pem`-Schlüsseldatei herunterladen.
3. Bei der Anwendung *Activate by linking accounts* wählen und deine eigenen Konten verknüpfen.
4. Ab Android 12 in der App **Links erlauben**, damit die Bank nach der Freigabe zu FinTrack zurückspringt.
5. Mit **Schlüsseldatei wählen** die `.pem`-Datei auswählen (die Application ID wird aus dem Dateinamen übernommen) und **Zugang prüfen und speichern**.

Danach **Bank verbinden** → **Bankliste laden**, Bank suchen und freigeben. Öffnet sich FinTrack nicht von selbst, kopierst du die Adresse aus dem Browser in das Feld **Adresse aus dem Browser** und tippst **Freigabe abschließen**. Pro Bankkonto wählst du das Konto in der App und tippst **Erste Buchungen prüfen**. Anschließend ruft FinTrack beim Öffnen und etwa alle 6 Stunden automatisch ab (**Jetzt abrufen** für sofort). Die Freigabe gilt je nach Bank bis zu 180 Tage und wird mit **Freigabe erneuern** verlängert.

*Hinweis:* Banken ohne Enable-Banking-Unterstützung (z. B. Trade Republic) pflegst du per Live-Erfassung und/oder CSV-Import.

### 7. Lokales Backup vor einem Handywechsel
Da alle Daten ausschließlich auf deinem Smartphone liegen, erstelle regelmäßig – und unbedingt vor einem Gerätewechsel – unter **Einstellungen → Backup & Export** ein **Komplettes Backup (JSON)**. Das Backup enthält alle Finanzdaten, aber **keine Einstellungen**: Gemini API Key, `.pem`-Bankschlüssel und Application ID, Live-Erfassung samt Bank-Zuordnungen, App-Sperre und Optionen richtest du auf dem neuen Gerät neu ein (auch den Benachrichtigungszugriff).

Bei einer direkten Übertragung von Gerät zu Gerät (ab Android 12) kann das neue Handy den verschlüsselten Gemini Key nicht lesen; du gibst ihn dort neu ein.

**Daten bereinigen & löschen** streicht sicher doppelte Buchungen (mögliche Duplikate entscheidest du auf der Übersicht), löscht nur die Buchungen oder setzt alle Finanzdaten zurück (direkt danach rückgängig machbar; Gemini Key, Einstellungen und Bankzugang bleiben). **App komplett zurücksetzen** entfernt zusätzlich alle Einstellungen, den Gemini Key, den Enable-Banking-Zugang und das Fehler-Protokoll – wie neu installiert und nicht rückgängig zu machen.

**Problem gefunden?** Unter **Einstellungen → Fehler melden** öffnest du eine vorbereitete Fehlermeldung auf GitHub.

---

## Datenschutz & Rechtlicher Hinweis

- **Datenschutz:** Alle Finanzdaten bleiben standardmäßig lokal auf deinem Gerät. Details zu optionalen Schnittstellen (Google Gemini API & Enable Banking) findest du in [PRIVACY.md](PRIVACY.md).
- **Keine Beratung:** FinTrack dient ausschließlich der unverbindlichen privaten Finanzübersicht. Alle Berechnungen, Prognosen sowie KI-gestützten Vertrags-, Tarif-, Budget- und Versicherungseinschätzungen erfolgen ohne Gewähr und stellen **keine Finanz-, Anlage-, Steuer-, Rechts- oder Versicherungsberatung** dar. Prüfe vor Vertragsabschlüssen, Kündigungen oder Tarifwechseln stets alle Originalunterlagen und Tarifbedingungen selbst.

---

## Eigene Version bauen & kostenlos veröffentlichen (Entwickler)

### Voraussetzungen
- [Android Studio](https://developer.android.com/studio) oder JDK 17+ mit Android SDK

### Lokal im Debug-Modus starten
1. Projekt in Android Studio öffnen.
2. Optional für lokale Debug-Tests `.env.example` nach `.env` kopieren und `GEMINI_API_KEY=...` eintragen *(wird in Release-Builds automatisch ignoriert und niemals in Release-APKs eingebettet)*.
3. App auf Emulator oder physischem Gerät starten (`./gradlew installDebug`).

### Optionale lokale Build-Einstellungen (`local.properties`)
Persönliche Werte gehören nicht ins Repository, sondern in die (nicht versionierte) Datei `local.properties` im Projektordner:

```properties
# Eigene Paket-ID, z. B. wenn du deine eigene Variante parallel installieren willst
fintrack.applicationId=io.github.thepluffy.fintrack
# Redirect-Adresse für Enable Banking (muss https sein und im Control Panel eingetragen werden)
fintrack.bankRedirectUrl=https://thepluffy.github.io/fintrack-app/bank
```

Ohne Angaben gelten die oben gezeigten Standardwerte. Die Standard-Redirect-Adresse zeigt auf eine statische Hinweisseite (`docs/bank.html`, über GitHub Pages aus dem Ordner `docs` veröffentlicht): Öffnet sich nach der Bank-Freigabe nicht direkt FinTrack, kopierst du die Adresse aus dem Browser und fügst sie in der App unter **Bankverbindung** ein. Es läuft kein Server, die Seite speichert nichts.

Eine `google-services.json` ist **nicht** nötig: Release-Builds nutzen für KI-Funktionen immer den in der App hinterlegten eigenen Gemini API Key. Nur Debug-Builds können ohne Key auf Firebase AI Logic mit App-Check-Debug-Token zurückfallen (wenn sie mit einem solchen Token gestartet werden).

### Signiertes Release-APK für GitHub Releases bauen (0 € Kosten)

1. **Einmalig eigenen Upload-/Release-Keystore erzeugen** *(wird durch `.gitignore` geschützt – niemals auf GitHub hochladen, aber gut aufbewahren, damit spätere App-Updates dieselbe Signatur haben!)*:
   ```bash
   keytool -genkeypair -v -keystore my-upload-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
   ```
2. **Umgebungsvariablen setzen und Release-APK bauen** (PowerShell-Beispiel unter Windows):
   ```powershell
   $env:STORE_PASSWORD="DEIN_KEYSTORE_PASSWORT"
   $env:KEY_PASSWORD="DEIN_KEY_PASSWORT"
   .\gradlew.bat assembleRelease
   ```
3. **Kostenlos veröffentlichen:**
   - Die signierte Datei liegt anschließend unter `app/build/outputs/apk/release/app-release.apk`.
   - Erstelle auf GitHub unter **Releases → Draft a new release** ein neues Tag (z. B. `v1.0.0`), hänge `app-release.apk` (gern umbenannt in `FinTrack-v1.0.0.apk`) an und veröffentliche das Release.

---

## Lizenz

FinTrack ist freie Software unter der [GNU General Public License v3.0](LICENSE). Du darfst die App nutzen, verändern und weitergeben – abgeleitete Versionen müssen ebenfalls unter der GPL-3.0 veröffentlicht werden.
