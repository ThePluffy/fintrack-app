# Datenschutzerklärung & Haftungsausschluss – FinTrack

*Stand: November 2026*

## 1. Grundprinzip: Lokale Datenhaltung (Offline-First)

**FinTrack** verarbeitet und speichert deine Finanzdaten grundsätzlich **ausschließlich lokal auf deinem Android-Endgerät** (in einer lokalen SQLite-/Room-Datenbank sowie lokalen Android-Einstellungen):

- Konten, Kontostände, Buchungen und Kategorien
- Monats- und Jahresbudgets sowie Sparziele
- Fixkosten, Verträge, Kündigungsfristen und Tarifnotizen
- Händler-Regeln, Lebenssituations-Angaben und lokale Fehler-Protokolle

Der Herausgeber dieser App betreibt **keine eigenen Backend-Server**, verlangt **keine Registrierung**, erhebt **keine Nutzungsstatistiken / Analytics** und hat zu keinem Zeitpunkt Zugriff auf deine Finanzdaten.

---

## 2. Optionale Drittanbieter-Verbindungen (auf eigene Veranlassung)

Daten verlassen dein Gerät ausschließlich dann, wenn du selbst eine der beiden optionalen Funktionen einrichtest und nutzt:

### A. Optionale KI-Funktionen über die Google Gemini API (eigener API Key)
Wenn du unter *Einstellungen → KI-Verbindung* deinen eigenen Gemini API Key hinterlegst und aktiv eine KI-Funktion auslöst, sendet dein Gerät die für diese Anfrage erforderlichen Daten direkt über eine verschlüsselte HTTPS-Verbindung an Google (`generativelanguage.googleapis.com` bzw. `aiplatform.googleapis.com`):

- **Beleg-Scan:** Das aufgenommene bzw. ausgewählte Foto des Kassenbons sowie deine Kategorienamen (temporäre Kamerafotos werden unmittelbar nach dem Scan aus dem App-Cache gelöscht).
- **Vertrags-Upload:** Die ausgewählte PDF- oder Bilddatei des Vertrags, deine Kategorienamen sowie dein lokal hinterlegtes Lebenssituations-Profil.
- **Tarif- & Versicherungscheck (manuell oder optional monatlich im Hintergrund):** Bezeichnung, Anbieter, Betrag, Intervall und Tarifmerkmale deiner aktiven Verträge sowie dein Lebenssituations-Profil.
- **KI-Händlererkennung (inkl. optionaler Google-Suche):** Händlername, Verwendungszweck und Kategorienamen zur Zuordnung unbekannter Buchungen.
- **KI-Budgetvorschläge:** Eine aggregierte Zusammenfassung deiner Einnahmen, Fixkosten, Budgets und Ausgaben je Kategorie.

Dein Gemini API Key wird ausschließlich lokal auf deinem Gerät gespeichert. Es gelten die Datenschutzbestimmungen und Nutzungsbedingungen von Google für die Gemini API / Google AI Studio: https://ai.google.dev/gemini-api/terms

### B. Optionaler automatischer Bankabruf über Enable Banking (eigener Zugang)
Wenn du unter *Einstellungen → Bankverbindung* deinen eigenen persönlichen Zugang zu Enable Banking (`.pem`-Schlüsseldatei und Application ID) einrichtest:

- Dein privater RSA-Schlüssel wird im geschützten lokalen App-Speicher auf deinem Gerät abgelegt und verlässt das Gerät nicht (er wird lediglich lokal genutzt, um kurzlebige JWT-Signaturen für deine Anfragen zu erstellen).
- Dein Gerät kommuniziert direkt per HTTPS mit `api.enablebanking.com` sowie im Browser/Banking-App mit deiner Bank, um Kontolisten und fest gebuchte Umsätze abzurufen (reiner Lesezugriff / Account Information Service).
- Zur Erfüllung gesetzlicher PSD2-Anforderungen übermittelt die App bei Bankabrufen die von deiner Bank geforderten technischen Header (z. B. IP-Adresse / User-Agent).
- Es gelten die Datenschutzbestimmungen von Enable Banking Oy: https://enablebanking.com/privacy-policy/

---

## 3. Geräteberechtigungen

- **Internet & Netzwerkstatus (`INTERNET`, `ACCESS_NETWORK_STATE`):** Nur benötigt, falls du optionale KI-Funktionen oder den optionalen Bankabruf verwendest.
- **Kamera (`CAMERA`, optional):** Nur benötigt, wenn du Kassenbons direkt in der App fotografieren möchtest (alternativ können vorhandene Fotos/PDFs ohne Kameraberechtigung gewählt werden).
- **Biometrie (`USE_BIOMETRIC`, optional):** Nur verwendet, wenn du unter *Einstellungen* die lokale App-Sperre per Fingerabdruck / Geräte-PIN aktivierst.
- **Benachrichtigungen & Gerätestart (`POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, optional):** Für lokale Budget-Warnungen, den Kündigungswecker sowie – sofern von dir aktiviert – geplante Hintergrundprüfungen für Bankumsätze bzw. Vertragstarife.
- **Benachrichtigungszugriff (`BIND_NOTIFICATION_LISTENER_SERVICE`, optional):** Wird ausschließlich dann genutzt, wenn du unter *Einstellungen → Bankverbindung & Live-Übertragung* die **Trade Republic Live-Übertragung** ausdrücklich in den Android-Systemeinstellungen freigibst. Der Dienst wertet ausschließlich Benachrichtigungen des Pakets `de.traderepublic.app` (Zahlungen, Überweisungen, Zinsen, Dividenden) lokal auf dem Gerät aus; Benachrichtigungen aller anderen Apps sowie Wertpapier-/Sparplan-Meldungen werden sofort verworfen.

---

## 4. Datensicherung & Löschung

- **Backups:** Unter *Einstellungen → Backup & Export* kannst du jederzeit ein lokales JSON-Backup oder einen CSV-Export am Speicherort deiner Wahl ablegen. Aus Sicherheitsgründen sind weder dein Gemini API Key noch dein privater Enable-Banking-Schlüssel im JSON-Backup enthalten. Android Auto-Backup klammert sensible Zugangsdaten entsprechend den Backup-Regeln der App aus.
- **Löschung:** Unter *Einstellungen → Daten bereinigen & löschen* (oder durch Deinstallation der App) kannst du sämtliche lokal gespeicherten Daten jederzeit vollständig von deinem Gerät entfernen.

---

## 5. Haftungsausschluss (Keine Finanz-, Steuer-, Rechts- oder Versicherungsberatung)

Die Software wird kostenfrei *„wie besehen“ (as-is)* ohne jegliche ausdrückliche oder stillschweigende Gewährleistung bereitgestellt.

Sämtliche in FinTrack angezeigten Auswertungen, Prognosen sowie alle KI-generierten Einschätzungen zu Verträgen, Tarifen, Budgets und Versicherungen dienen ausschließlich der unverbindlichen Information und Orientierung. Künstliche Intelligenz kann Angaben falsch auslesen, veraltete Marktpreise annehmen oder individuelle Vertragsbedingungen übersehen. Die Ausgaben der App stellen **keine Finanz-, Anlage-, Steuer-, Rechts- oder Versicherungsberatung** dar. Vor dem Abschluss, der Änderung oder der Kündigung von Verträgen oder Versicherungen sind stets die Originalunterlagen sowie ggf. zugelassene Fachberater heranzuziehen.

---

## 6. Kontakt / Verantwortlicher

- **Projekt:** FinTrack
- **Kontakt:** [GitHub Issues](https://github.com/ThePluffy/fintrack-app/issues)
