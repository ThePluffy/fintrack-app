# FinTrack

**FinTrack** ist eine datenschutzfreundliche Offline-First-Finanz-App für Android (ab Android 7.0 / API 24). Alle Konten, Buchungen, Budgets, Fixkosten und Regeln liegen lokal auf deinem Smartphone – ohne Registrierung, ohne Cloud-Zwang und ohne Abo.

Optionale Zusatzfunktionen wie **KI-Beleg-Scan, Vertrags-PDF-Analyse & Tarif-Check** (über einen kostenlosen eigenen Google Gemini API Key) sowie **automatischer Bankabruf** (über einen kostenlosen privaten Enable-Banking-Zugang) nutzen deine eigenen Zugangsdaten, sodass niemals fremde Server dazwischengeschaltet sind.

---

## Funktionen im Überblick

- **Übersicht, Tagesbudget & Homescreen-Widget:** Monatsübersicht nach Abzug aller Fixkosten und Budgets inklusive `≈ X €/Tag frei`, kompaktem Homescreen-Widget und App-Shortcuts.
- **Monats- & Jahresbudgets + Sparziele:** Getrennte Steuerung laufender Ausgaben (z. B. Lebensmittel) und jährlicher Rücklagen (z. B. Urlaub), inklusive automatischer Kategorie-Neuanlage beim Erstellen neuer Budgets und Budget-Warnungen.
- **Fixkosten, Vertragsverwaltung & Kündigungswecker:** Monatliche, vierteljährliche, halbjährliche und jährliche Verträge mit Kündigungsfristen, Laufzeitende, anteiliger Monatsumrechnung und automatischer Erinnerung vor Kündigungsschluss („Ist gekündigt“ / „Behalten“).
- **Auslagen-Tracker („Wer schuldet mir noch Geld?“):** Gemeinsame Ausgaben auf mehrere Personen aufteilen (`:2`, `:3`, `:4`) – der reale Kontostand stimmt auf den Cent, während dein Budget nur deinen Eigenanteil zählt und eingehende Rückzahlungen neutral verknüpft werden.
- **Trade Republic Live-Übertragung & CSV-Import:** Optionale lokale Live-Erfassung von Trade-Republic-Benachrichtigungen (Zahlungen, Überweisungen, Zinsen & Dividenden; eigene Ein-/Auszahlungen sofort als Umbuchung) sowie CSV-Import mit ±4-Tage-Valuta-Duplikatschutz.
- **Automatischer Bankabruf (Optional):** Direkter Lesezugriff auf unterstützte Bankkonten über [Enable Banking](https://enablebanking.com/) (für private Nutzung mit eigenen Konten kostenlos).
- **KI-Assistent mit eigenem API Key (Optional):**
  - Kassenbons per Kamera oder Foto scannen
  - Versicherungs- & Vertragsdokumente (PDF/Foto) automatisch auslesen
  - Individueller Versicherungs- & Tarif-Check passend zur Lebenssituation
  - KI-Händlererkennung & anpassbare Budgetvorschläge
- **Was-wäre-wenn-Planer & Prognose:** Vermögensentwicklung, Jahresverlauf und risikofreie Simulation neuer Einnahmen, Verträge oder Budgets.
- **Sicherheit & Portabilität:** Optionale Biometrie-/PIN-Sperre, vollständiges lokales JSON-Backup und CSV-Export.

---

## Installation (für Nutzer)

1. Lade auf der **Releases**-Seite dieses Projekts die aktuelle `.apk`-Datei herunter.
2. Öffne die heruntergeladene Datei auf deinem Android-Smartphone (erlaube bei Bedarf einmalig die Installation aus deinem Browser / Dateimanager).
3. **Tipp für automatische Updates:** Füge die GitHub-Repository-URL in [Obtainium](https://github.com/ImranR98/Obtainium) hinzu, um neue Versionen direkt auf dem Handy zu beziehen.

---

## Kurzanleitung & Erste Schritte

*(Diese Anleitung findest du jederzeit auch direkt in der App unter **Einstellungen → Hilfe, Anleitung & Datenschutz**.)*

### 1. Konten, Fixkosten & Buchungen anlegen
FinTrack startet komplett leer – ohne vorgegebene Konten oder Beispieldaten. Beim ersten Start führt dich ein kurzer **Einrichtungs-Assistent** durch die ersten Schritte (jederzeit überspringbar und unter **Einstellungen → Hilfe, Anleitung & Datenschutz** erneut startbar).

1. **Konten einrichten:** Lege im Assistenten oder später im Tab **Prognose** unter **Vermögen & Konten** deine Konten (z. B. Girokonto, Tagesgeld, PayPal, Bargeld) mit dem aktuellen Kontostand an.
2. **Fixkosten eintragen:** Hinterlege unter **Fixkosten** regelmäßige Einnahmen (Gehalt) und Ausgaben (Miete, Strom, Versicherungen, Abos) – manuell oder per Vertrags-Upload.
3. **Buchungen importieren:** Nutze unter **Übersicht** oder **Buchungen** den **CSV-Import**, die manuelle Eingabe oder den Beleg-Scan. Bereits importierte oder versteckte Buchungen werden bei späteren CSV-Importen automatisch übersprungen.

### 2. Umbuchungen, PayPal & Rückerstattungen
- **Eigene Umbuchungen:** Überweisungen zwischen deinen in der App angelegten Konten werden zusammengeführt und zählen nicht als Ausgabe.
- **PayPal-Abgleich:** Wenn du sowohl dein Girokonto als auch dein PayPal-Konto importierst, fragt FinTrack auf der **Übersicht** bei nicht eindeutig zugeordneten PayPal-Lastschriften nach, ob der Einkauf schon im PayPal-Konto erfasst ist (**Umbuchung**) oder direkt als **Ausgabe** zählen soll.
- **Rückerstattungen:** Retouren kannst du über das Drei-Punkte-Menü einer Buchung als **Rückerstattung** markieren und einer Ausgabe zuordnen.

### 3. Optionale KI-Funktionen kostenlos aktivieren
Damit für niemanden laufende Serverkosten entstehen, nutzt FinTrack das **Bring-Your-Own-Key-Prinzip**:
1. Öffne [aistudio.google.com/apikey](https://aistudio.google.com/apikey) und melde dich mit deinem Google-Konto an.
2. Erstelle über **Create API key** einen kostenlosen Gemini API Key.
3. Öffne in FinTrack **Einstellungen → KI-Verbindung (Gemini API Key)**, füge den Schlüssel ein und tippe auf **Key speichern**.

### 4. Optionalen Bankabruf (Enable Banking) einrichten
Für den automatischen Abruf von Bankbuchungen folge der Schritt-für-Schritt-Anleitung unter **Einstellungen → Bankverbindung**:
1. Kostenlos im [Enable Banking Control Panel](https://enablebanking.com/cp/applications) anmelden.
2. Neue Anwendung (`Environment: Production`) anlegen, die in der App angezeigte Redirect-URL eintragen und die `.pem`-Schlüsseldatei herunterladen.
3. Unter *Activate by linking accounts* deine eigenen Konten verknüpfen und anschließend `.pem`-Datei sowie Application ID in FinTrack auswählen.
4. *Hinweis:* Banken ohne Enable-Banking-Unterstützung (z. B. Trade Republic) werden weiterhin bequem per CSV-Import gepflegt.

### 5. Lokales Backup vor einem Handywechsel
Da alle Daten ausschließlich auf deinem Smartphone liegen, erstelle regelmäßig – und unbedingt vor einem Gerätewechsel – unter **Einstellungen → Backup & Export** ein **Komplettes Backup (JSON)**. Aus Sicherheitsgründen werden dein Gemini API Key und dein privater `.pem`-Bankschlüssel **nicht** im Backup gespeichert und müssen auf einem neuen Gerät neu hinterlegt werden.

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

Eine `google-services.json` ist **nicht** nötig: KI-Funktionen nutzen immer deinen eigenen Gemini API Key.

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
