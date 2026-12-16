# Datenschutzerklärung & Haftungsausschluss – FinTrack

*Stand: Dezember 2026*

## 1. Grundprinzip: Lokale Datenhaltung (Offline-First)

**FinTrack** verarbeitet und speichert deine Finanzdaten grundsätzlich **ausschließlich lokal auf deinem Android-Endgerät** (in einer lokalen SQLite-/Room-Datenbank sowie lokalen Android-Einstellungen):

- Konten, Kontostände, Buchungen und Kategorien
- Monats- und Jahresbudgets sowie Sparziele
- Fixkosten, Verträge, Kündigungsfristen und Tarifnotizen
- Händler-Regeln, Lebenssituations-Angaben und lokale Fehler-Protokolle

Der Herausgeber dieser App betreibt **keine eigenen Backend-Server**, verlangt **keine Registrierung**, erhebt **keine Nutzungsstatistiken / Analytics** und hat zu keinem Zeitpunkt Zugriff auf deine Finanzdaten.

### Benachrichtigungen und Widget bei aktiver App-Sperre
Ist die App-Sperre an, zeigen Budget-, Kündigungs- und Tarif-Benachrichtigungen keine Beträge, und das Widget blendet Beträge standardmäßig aus. Auf einem Sperrbildschirm, der sensible Inhalte ausblendet, erscheint nur „FinTrack – Neue Meldung“.

---

## 2. Optionale Drittanbieter-Verbindungen (auf eigene Veranlassung)

Daten verlassen dein Gerät ausschließlich dann, wenn du selbst eine der beiden optionalen Funktionen einrichtest und nutzt:

### A. Optionale KI-Funktionen über die Google Gemini API (eigener API Key)
Wenn du unter *Einstellungen → KI-Verbindung (Gemini API Key)* deinen eigenen Gemini API Key hinterlegst, sendet dein Gerät die für die jeweilige Anfrage erforderlichen Daten direkt über eine verschlüsselte HTTPS-Verbindung an Google (`generativelanguage.googleapis.com` bzw. `aiplatform.googleapis.com`). Das geschieht, wenn du eine KI-Funktion selbst auslöst, und bei den unten als **automatisch** gekennzeichneten Funktionen auch ohne eigenes Zutun. Ohne hinterlegten Key finden keine KI-Anfragen statt. Mit dem Schalter *KI-Funktionen nutzen* (auch im Einrichtungsassistenten gefragt) schaltest du alle KI-Funktionen ab: Dann werden die KI-Knöpfe ausgeblendet und es geht nichts an Google.

- **Beleg-Scan:** Das aufgenommene bzw. ausgewählte Foto des Kassenbons sowie deine Kategorienamen (temporäre Kamerafotos werden unmittelbar nach dem Scan aus dem App-Cache gelöscht).
- **Vertrags-Upload:** Die ausgewählte PDF- oder Bilddatei des Vertrags, deine Kategorienamen sowie dein lokal hinterlegtes Lebenssituations-Profil. Die Datei speichert FinTrack nicht, nur die ausgelesenen Angaben und einen Auszug (Leistungen, Preise, Klauseln). Namen, Anschriften und Kennnummern soll die KI darin weglassen; IBANs und beschriftete Kunden- und Vertragsnummern entfernt die App zusätzlich selbst. Den Auszug kannst du im Fixposten ansehen, ändern und löschen.
- **Tarif- & Versicherungscheck (manuell sowie automatisch im Hintergrund):** Bezeichnung, Anbieter, Betrag, Intervall, Tarifmerkmale und Vertragsauszug deiner aktiven Verträge sowie dein Lebenssituations-Profil. Solange *Online-Suche über Google* an ist, sucht die KI zu bis zu 8 Verträgen je Prüfung aktuelle Tarife mit der Google-Suche; dafür gehen Bezeichnung, Anbieter, Betrag, Tarifmerkmale und Auszug des Vertrags in einer eigenen Anfrage an Google. Die automatische Prüfung (höchstens alle 30 Tage, nur mit Internetverbindung) ist standardmäßig ausgeschaltet. Du schaltest sie im Einrichtungsassistenten oder unter *Einstellungen → Versicherungs- & Tarif-Check → Monatlich automatisch prüfen* ein, vorher erklärt die App, was gesendet wird.
- **KI-Händlererkennung mit Google-Suche (manuell sowie optional automatisch):** Händlername, Verwendungszweck und Kategorienamen zur Zuordnung unbekannter Buchungen. Aus dem Verwendungszweck entfernt die App vorher IBAN, BIC, SEPA-Referenzen (Mandats-, End-to-End-, Gläubiger-ID) und lange Ziffernfolgen. Die Google-Suche nutzt die KI nur, solange *Einstellungen → KI-Verbindung → Online-Suche über Google* an ist; sonst ordnet sie nur mit ihrem eigenen Wissen zu. Neben „Online erkennen (Google)“ im Buchungsdialog läuft sie – nur wenn du *Einstellungen → KI-Verbindung → Automatische KI-Händlersuche* einschaltest (standardmäßig aus) – automatisch nach einem CSV-Import (bis zu 15 unbekannte Händler, überspringbar), bei der ersten Importvorschau des Bankabrufs und im Hintergrund für live erfasste Buchungen ohne Kategorie. Bei live erfassten Buchungen wird als Verwendungszweck der Text der Bank-Benachrichtigung übertragen. Bereits gelernte Händler-Regeln werden zuerst lokal angewendet.
- **KI-Budget- & Sparvorschläge:** Eine aggregierte Zusammenfassung deiner Einnahmen, Fixkosten, Budgets und Ausgaben je Kategorie.

Dein Gemini API Key wird ausschließlich lokal auf deinem Gerät gespeichert, verschlüsselt mit einem Schlüssel des Android Keystore, der das Gerät nicht verlässt. Es gelten die Datenschutzbestimmungen und Nutzungsbedingungen von Google für die Gemini API / Google AI Studio: https://ai.google.dev/gemini-api/terms

### B. Optionaler automatischer Bankabruf über Enable Banking (eigener Zugang)
Wenn du unter *Einstellungen → Bankverbindung & Live-Übertragung* deinen eigenen persönlichen Zugang zu Enable Banking (`.pem`-Schlüsseldatei und Application ID) einrichtest:

- Dein privater RSA-Schlüssel wird mit einem Schlüssel des Android Keystore verschlüsselt im geschützten lokalen App-Speicher abgelegt (ausgenommen von Android-Backups) und verlässt das Gerät nicht (er wird lediglich lokal genutzt, um kurzlebige JWT-Signaturen für deine Anfragen zu erstellen).
- Dein Gerät kommuniziert direkt per HTTPS mit `api.enablebanking.com` sowie im Browser/Banking-App mit deiner Bank, um die Bankliste, deine Kontolisten, Kontostände und fest gebuchte Umsätze abzurufen (reiner Lesezugriff / Account Information Service). Abrufe erfolgen beim Öffnen der App und im Hintergrund etwa alle 6 Stunden.
- Zur Erfüllung gesetzlicher PSD2-Anforderungen übermittelt die App bei Bankabrufen, solange sie geöffnet ist, die von deiner Bank geforderten technischen Header (User-Agent und ggf. die öffentliche IPv6-Adresse des Geräts).
- Nach der Bank-Freigabe leitet die Bank auf die Redirect-Adresse weiter. Ist das die statische Hinweisseite des Projekts auf GitHub Pages, erreicht die Adresse (mit dem nur kurz gültigen Freigabe-Code) beim Aufruf auch den Server von GitHub Pages; die Seite selbst speichert und sendet nichts.
- Es gelten die Datenschutzbestimmungen von Enable Banking Oy: https://enablebanking.com/privacy-policy/

---

## 3. Geräteberechtigungen

- **Internet & Netzwerkstatus (`INTERNET`, `ACCESS_NETWORK_STATE`):** Nur benötigt, falls du optionale KI-Funktionen oder den optionalen Bankabruf verwendest.
- **Kamera (`CAMERA`, optional):** Nur benötigt, wenn du Kassenbons direkt in der App fotografieren möchtest (alternativ können vorhandene Fotos/PDFs ohne Kameraberechtigung gewählt werden).
- **Biometrie (`USE_BIOMETRIC`, optional):** Nur verwendet, wenn du unter *Einstellungen* die lokale App-Sperre per Fingerabdruck / Geräte-PIN aktivierst.
- **Benachrichtigungen & Gerätestart (`POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, optional):** Für lokale Budget-Warnungen, den Kündigungswecker sowie – sofern von dir aktiviert – geplante Hintergrundprüfungen für Bankumsätze bzw. Vertragstarife.
- **Benachrichtigungszugriff (`BIND_NOTIFICATION_LISTENER_SERVICE`, optional):** Wird ausschließlich dann genutzt, wenn du unter *Einstellungen → Bankverbindung & Live-Übertragung* die **Live-Erfassung per Benachrichtigung** einschaltest und den Zugriff ausdrücklich in den Android-Systemeinstellungen freigibst.
  - Ausgewertet werden nur Benachrichtigungen der in der App gelisteten 33 Banking-Apps (z. B. Trade Republic, Sparkasse, VR Banking, N26, ING, DKB, comdirect, Commerzbank) – und davon nur die Banken, denen du ein Konto zugeordnet hast. Ausnahme Trade Republic: Ist dort kein Konto gewählt, bucht FinTrack auf ein Konto, dessen Name „Trade Republic“ enthält. Benachrichtigungen aller anderen Apps werden ungelesen verworfen. TAN-Apps und Wallets sind bewusst nicht gelistet.
  - **PayPal (nur wenn du dafür ein Konto wählst):** Aus Benachrichtigungen der PayPal-App wird nichts gebucht. Zahlungsmitteilungen mit Euro-Betrag werden samt Text lokal gespeichert (höchstens 100, höchstens 60 Tage), um den Verwendungszweck an die passende Buchung zu schreiben. Geldanforderungen, abgelehnte Zahlungen und Sicherheitsmeldungen werden verworfen. Schaltest du PayPal dort aus oder setzt die Daten zurück, werden die gespeicherten Texte gelöscht.
  - Beim Verbinden des Dienstes werden auch bereits angezeigte Benachrichtigungen dieser Banken einmalig ausgewertet.
  - Gebucht werden Zahlungen, Überweisungen, Zahlungseingänge, Erstattungen, Bargeldabhebungen, Zinsen und Dividenden. Abgelehnte oder vorgemerkte Zahlungen, Sicherheits-, TAN-/Code- und Anmeldemeldungen, reine Kontostands-, Kurs- und Dokumentmeldungen sowie Wertpapier-, Krypto- und Sparplan-Meldungen werden verworfen.
  - Die Auswertung erfolgt lokal. Ist ein Gemini API Key hinterlegt und die automatische KI-Händlersuche eingeschaltet, kann der Benachrichtigungstext einer erfassten Buchung zur Händlererkennung an Google gesendet werden (siehe Abschnitt 2A).
- **Sichtbarkeit installierter Apps (`<queries>` im Manifest):** Die App prüft nur für die gelisteten Banking-Apps, ob sie installiert sind, um sie in der Bankliste zuerst anzuzeigen.

---

## 4. Datensicherung & Löschung

- **Backups:** Unter *Einstellungen → Backup & Export* kannst du jederzeit ein lokales JSON-Backup oder einen CSV-Export am Speicherort deiner Wahl ablegen. Das JSON-Backup enthält deine Finanzdaten, aber keine App-Einstellungen: Weder dein Gemini API Key noch dein Enable-Banking-Zugang (privater Schlüssel, Application ID, Verbindungen) noch die Live-Erfassungs-Einstellungen sind enthalten.
- **Android-Systembackup:** Die Cloud-Sicherung von Android (Google-Backup) schließt Datenbank, Dateien und Einstellungen der App vollständig aus. Bei einer direkten Übertragung von Gerät zu Gerät (ab Android 12) können Finanzdaten und App-Einstellungen auf das neue Gerät übernommen werden. Ein hinterlegter Gemini API Key reist dabei nur verschlüsselt mit und ist auf dem neuen Gerät nicht lesbar (er wird beim ersten Start entfernt und muss neu eingegeben werden); der Enable-Banking-Zugang wird nie übertragen.
- **Löschung:** Unter *Einstellungen → Daten bereinigen & löschen* entfernst du sicher doppelte Buchungen (mögliche Duplikate werden nur nach deiner Rückfrage gelöscht), nur die Buchungen oder alle Finanzdaten (direkt danach rückgängig machbar; Gemini API Key, App-Einstellungen, Enable-Banking-Zugang und Fehler-Protokoll bleiben dabei erhalten). **App komplett zurücksetzen** löscht zusätzlich alle App-Einstellungen, den Gemini API Key, den Enable-Banking-Zugang (bestehende Bankverbindungen werden dabei nach Möglichkeit bei Enable Banking beendet), das Fehler-Protokoll, den App-Cache, die Schlüssel der App im Android Keystore und lokale Firebase-Einstellungen; gelöschte Datenbankinhalte werden dabei auch aus freien Speicherbereichen der Datenbank entfernt – nicht rückgängig zu machen. Einzeln entfernst du diese über *KI-Verbindung → Entfernen*, *Bankverbindung → Zugang löschen* bzw. *Fehler-Protokoll → Log bereinigen*. Den Benachrichtigungszugriff entziehst du in den Android-Einstellungen. Durch Deinstallation der App werden sämtliche lokal gespeicherten Daten vollständig von deinem Gerät entfernt.

---

## 5. Haftungsausschluss (Keine Finanz-, Steuer-, Rechts- oder Versicherungsberatung)

Die Software wird kostenfrei *„wie besehen“ (as-is)* ohne jegliche ausdrückliche oder stillschweigende Gewährleistung bereitgestellt.

Sämtliche in FinTrack angezeigten Auswertungen, Prognosen sowie alle KI-generierten Einschätzungen zu Verträgen, Tarifen, Budgets und Versicherungen dienen ausschließlich der unverbindlichen Information und Orientierung. Künstliche Intelligenz kann Angaben falsch auslesen, veraltete Marktpreise annehmen oder individuelle Vertragsbedingungen übersehen. Die Ausgaben der App stellen **keine Finanz-, Anlage-, Steuer-, Rechts- oder Versicherungsberatung** dar. Vor dem Abschluss, der Änderung oder der Kündigung von Verträgen oder Versicherungen sind stets die Originalunterlagen sowie ggf. zugelassene Fachberater heranzuziehen.

---

## 6. Kontakt / Verantwortlicher

- **Projekt:** FinTrack
- **Kontakt:** [GitHub Issues](https://github.com/ThePluffy/fintrack-app/issues)
