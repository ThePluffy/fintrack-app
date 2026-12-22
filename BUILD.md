# FinTrack selbst bauen

## Voraussetzungen

[Android Studio](https://developer.android.com/studio) oder JDK 17+ mit Android SDK.

## Debug-Version starten

1. Projekt in Android Studio öffnen.
2. Optional: `.env.example` nach `.env` kopieren und `GEMINI_API_KEY=...` eintragen. Release-Builds ignorieren diesen Key.
3. App auf Emulator oder Handy starten:
   ```bash
   ./gradlew installDebug
   ```

## Eigene Einstellungen in `local.properties`

Persönliche Werte gehören nicht ins Repository, sondern in die Datei `local.properties` im Projektordner. Git ignoriert sie.

```properties
# Eigene Paket-ID, z. B. wenn du deine eigene Variante parallel installieren willst
fintrack.applicationId=io.github.thepluffy.fintrack
# Redirect-Adresse für Enable Banking (muss https sein und im Control Panel eingetragen werden)
fintrack.bankRedirectUrl=https://thepluffy.github.io/fintrack-app/bank
```

Ohne Angaben gelten genau diese Werte. Die Redirect-Adresse zeigt auf die statische Seite `docs/bank.html`, veröffentlicht über GitHub Pages. Sie speichert nichts.

Eine `google-services.json` ist nicht nötig. Release-Builds nutzen für die KI immer den in der App hinterlegten Gemini-Key. Nur Debug-Builds können ohne Key auf Firebase AI Logic zurückfallen, wenn sie mit einem App-Check-Debug-Token gestartet werden.

## Signiertes Release bauen

1. Einmalig einen eigenen Schlüssel erzeugen. Bewahre ihn gut auf, denn Updates brauchen dieselbe Signatur. Lade ihn nie auf GitHub hoch.
   ```bash
   keytool -genkeypair -v -keystore my-upload-key.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
   ```
2. Passwörter setzen und bauen (PowerShell):
   ```powershell
   $env:STORE_PASSWORD="DEIN_KEYSTORE_PASSWORT"
   $env:KEY_PASSWORD="DEIN_KEY_PASSWORT"
   .\gradlew.bat assembleRelease
   ```
3. Die fertige Datei liegt unter `app/build/outputs/apk/release/app-release.apk`. Zum Veröffentlichen auf GitHub unter **Releases → Draft a new release** ein Tag wie `v1.0.0` anlegen und die Datei anhängen.
