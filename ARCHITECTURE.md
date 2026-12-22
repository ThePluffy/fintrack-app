# Wie der Code aufgebaut ist

Dieser Wegweiser erklärt, wo was im Code liegt und wie die Teile zusammenspielen. Er ist für Menschen gedacht, die
den Code zum ersten Mal lesen. Was die App kann, steht in der [README](README.md).

Der gesamte App-Code liegt unter `app/src/main/java/com/example/`, die Tests unter `app/src/test/java/com/example/`.
Kommentare im Code sind auf Englisch, Texte in der Oberfläche auf Deutsch.

---

## Das Bild im Ganzen

```
Datenbank (Room)  ──►  FinanceRepository  ──►  FinanzKompassViewModel  ──►  Compose-Oberfläche
   data/db               data/repository          viewmodel/                  ui/
                                                     │   ▲
                                 Berechnungen ◄──────┘   └────── Nutzeraktionen (Klicks, Eingaben)
                                 domain/  (reine Funktionen, ohne Android)
```

1. **Daten** liegen lokal in einer SQLite-Datenbank (Room). `FinanzKompassDao` enthält die SQL-Abfragen,
   `FinanceRepository` ist die einzige Stelle, über die der Rest der App liest und schreibt.
2. **Das ViewModel** (`FinanzKompassViewModel`) beobachtet alle Tabellen als Flows, kombiniert sie und lässt daraus mit
   den Rechenfunktionen aus `domain/` einen einzigen Zustand bauen: `FinanzKompassUiState`. Jede Änderung in der
   Datenbank erzeugt automatisch einen neuen Zustand.
3. **Die Oberfläche** (`ui/`) zeigt nur diesen Zustand an. Klickt man etwas, ruft sie eine Funktion am ViewModel auf
   (z. B. `viewModel.saveTransaction(...)`), das ViewModel schreibt über das Repository in die Datenbank – und der
   Kreis schließt sich.
4. **Rechenlogik** (`domain/`) ist bewusst frei von Android: reine Funktionen, die Listen von Buchungen, Budgets usw.
   bekommen und Ergebnisse zurückgeben. Deshalb lässt sich fast alles mit einfachen Unit-Tests prüfen.

Einstiegspunkt ist `MainActivity`: Sie erzeugt das ViewModel und startet `FinanzKompassApp(viewModel)`, das
Grundgerüst der Oberfläche mit den Tabs.

---

## Die Pakete

| Paket | Was drin ist |
|---|---|
| `data/model` | Die Tabellen der Datenbank (`Entities.kt`): Konten, Kategorien, Budgets, Fixkosten, Buchungen, Händler-Regeln, Sparziele, verliehenes Geld … sowie die erlaubten Werte als Konstanten (`TransactionType`, `BudgetPeriod`, …). |
| `data/db` | `AppDatabase` (Datenbank-Version und Migrationen) und `FinanzKompassDao` (alle SQL-Abfragen). |
| `data/repository` | `FinanceRepository` (Lesen/Schreiben, Transaktionen), `ImportCommitter` (Einstieg für importierte Buchungen, auch ohne Oberfläche: Sperre und Transaktion, Push-Buchungen bestätigen, Umbuchungen erkennen), `NewRowsCommit` (speichert die neuen Zeilen eines Imports als Folge benannter Schritte: Duplikatprüfung, Bargeld-Konto, Abgleich mit manuellen Buchungen, Einfügen, Fixposten, Händler-Regeln, Sparziele; `NewRowsUndo` sammelt den Rückgängig-Schritt), `SavingsGoalSync` (hält Sparziele mit Buchungen synchron) und `DatabaseChange` (hält fest, welche Zeilen ein Rückgängig geändert hat, für „Wiederholen“). |
| `data/prefs` | `UserPreferencesRepository`: Einstellungen und Schalter der App (DataStore). |
| `domain` | Rechen- und Erkennungslogik ohne Android: Übersicht, Budgets, Prognosen (`*Calculations`), CSV-Import (`CsvBankImporter` und `Csv*`), Datums-/Geldhilfen (`DateUtils`, `CurrencyUtils`), Erkennung von Umbuchungen, PayPal-Aufladungen, Bargeld-Einzahlungen und verliehenem Geld (`*Matcher`), Händlernamen (`MerchantName*`), Backup (`BackupSerializer`), Kündigungsfristen (`ContractDeadlines`). |
| `viewmodel` | `FinanzKompassViewModel` und der Zustand der Oberfläche. Hier wird alles zusammengeführt. |
| `ui` | `FinanzKompassApp` (Grundgerüst, Tabs, Navigation), `screens/` (ganze Bildschirme, ein Tab je Datei), `sheets/` (aufklappende Bottom-Sheets zum Bearbeiten), `components/` (wiederverwendete Bausteine), `theme/` (Farben, Schrift). |
| `bank` | Automatischer Bankabruf über Enable Banking (`EnableBankingClient`, `BankSyncManager`, `BankSyncJobService`) und Live-Erfassung aus Push-Benachrichtigungen von Bank-Apps (`BankNotificationParser`, `TradeRepublicNotificationService`, `LiveCaptureBanks`). |
| `ai` | `FinanceAiService`: alle Anfragen an Google Gemini (Beleg-Scan, Vertragsanalyse, Tarif-Check, Händlersuche, Vorschläge). `AiRequestPolicy` regelt Modelle und Ausweichmodelle. |
| `system` | Android-Anbindung: Benachrichtigungen, Budget-Warnungen, Homescreen-Widget, App-Sperre, Fehler-Protokoll, Hintergrund-Jobs. |

---

## Die großen Bereiche im Detail

Die umfangreichsten Teile sind in Dateien nach Themen aufgeteilt. Jede Datei beginnt mit einem kurzen Kommentar,
was sie enthält.

### ViewModel (`viewmodel/`)

`FinanzKompassViewModel.kt` enthält nur den Kern: die beobachteten Daten, den Aufbau von `uiState`, den Start
und die Monatsauswahl. Die Nutzeraktionen liegen in **Feature-Klassen** (`*Actions.kt`), die das ViewModel beim Start
anlegt. Jede bekommt im Konstruktor `ViewModelCore` und die anderen Features, die sie braucht; was nur ein Feature
betrifft, ist dort `private`. Für die Oberfläche bleibt es ein Aufruf wie `viewModel.saveTransaction(...)`: Das
ViewModel reicht jede öffentliche Funktion in einer Zeile an die passende Feature-Klasse weiter.

Abhängigkeiten der Features: `TransactionHelpers`, `TransferActions` ← `TransactionActions` ← `TransactionSaveActions`;
`FixedItemActions` ← `ContractActions`; `AiAssistActions`, `BankStatus` ← `CsvImportActions` ← `BankConnectionActions`.
`DataMaintenanceActions` bekommt die Features, deren Zustand das Zurücksetzen der App leert.

| Datei | Inhalt |
|---|---|
| `UiState.kt` | Alle Zustandsklassen der Oberfläche (`FinanzKompassUiState`, `BankUiState`, …) |
| `ViewModelCore.kt` | Gemeinsamer Zustand (Repository, Einstellungen, gewählter Monat …), IO-Start, Budget-Warnungen |
| `UndoHistory.kt` | „Rückgängig“ und „Wiederholen“ für alle Features: Eine Aktion beschreibt nur ihr Rückgängig (`pushUndo`), Wiederholen ergibt sich aus den dabei geänderten Zeilen. Ändert das Rückgängig auch Einstellungen oder den Bankzugang, braucht es `touchesSettings = true` |
| `BankStatus.kt` | Zustand der Bankverbindung für die Oberfläche und die Sperre gegen gleichzeitige Bank-Aktionen |
| `TransactionSaveActions.kt` | Buchung speichern: `TransactionSaveRequest` → `resolveBooking` → speichern → Folgeänderungen (Teilbuchung, Sparziele, Fixposten, Händler-Regel, Rückzahlungen, Platzhalter) → ein Rückgängig-Schritt (`SaveUndoLog`) |
| `TransactionActions.kt` | Buchung löschen, verstecken, als Rückzahlung markieren, Kategorie ändern |
| `TransactionHelpers.kt` | Hilfen, die beim Ändern von Buchungen mitlaufen (Fixposten, Sparziele, Bargeld-Konto) |
| `TransferActions.kt` | Umbuchungen zwischen eigenen Konten, PayPal-Abbuchungen |
| `IouActions.kt` | Verliehenes Geld markieren und als zurückbekommen abhaken |
| `LentMoneyRepayments.kt` | Verknüpft Eingänge mit dem verliehenen Geld, das sie zurückzahlen (mit Rückgängig) |
| `BudgetActions.kt` | Budgets, Freies Geld umlegen, Monat sparen, Sparziele, Budget-Vorschläge |
| `FixedItemActions.kt` | Fixkosten und Verträge |
| `CategoryActions.kt`, `AccountActions.kt`, `MerchantRuleActions.kt` | Kategorien, Konten, Händler-Regeln |
| `ContractActions.kt` | Versicherungen, Lebenssituation, Tarif-Check, Vertrags-Upload |
| `CsvImportActions.kt` | CSV-Import (Vorschau und Speichern) |
| `AiAssistActions.kt` | KI-Händlererkennung, Beleg-Scan |
| `BalanceTakeoverActions.kt` | „Kontostände übernehmen“ |
| `PlannerActions.kt` | Was-wäre-wenn-Planer |
| `SettingsActions.kt` | Schalter, Backup und Wiederherstellung |
| `DataMaintenanceActions.kt` | Fehler-Protokoll, Duplikate, Daten löschen und zurücksetzen |
| `BankConnectionActions.kt` | Bankverbindung (Enable Banking) |

### Berechnungen (`domain/`)

Die Rechnungen liegen in einfachen **Themen-Objekten**, eins pro Datei, die sich gegenseitig mit Namen aufrufen
(`BudgetCalculations.computeBudgetProgressList(...)`). Wer eine Funktion sucht, findet sie über den Dateinamen. Hilfen,
die nur ein Objekt braucht, sind dort `private`.

- **Geldrechnungen:** `IouAndLinkedCostCalculations` (verliehenes Geld, Kosten zu einer Einnahme; `LinkedCostMaps`) ·
  `BookingImpactCalculations` (wie viel eine Buchung in welchem Monat/Jahr zählt; `RefundShare`) ·
  `FixedItemCalculations` (wann ein Fixposten gilt, welche Platzhalter ersetzt sind) · `AccountBalanceCalculations`
  (Kontostände, Kontostand-Anker; `BookingsSinceAnchor`) · `MonthlyTotalCalculations` (Monatssummen, Netto je
  Kategorie, `annualCategoryNets` für Monat oder Jahr, `annualExpenseCategories` als Liste dahinter) · `BudgetCalculations` (Budgetfortschritt, Umlegungen,
  KI-Budgetvorschläge) · `AnnualPoolCalculations` (Freies Geld des Jahres) · `OverviewCalculations` (Übersicht,
  Balken, Tagesbudget) · `TrendAndForecastCalculations` · `PlannerCalculations`. Die Ergebnis-Klassen stehen in
  `FinanceResults.kt`.
- **CSV-Import:** `CsvBankImporter.parseCsv` ist der Import selbst, eine Folge benannter Schritte; die private Klasse
  `CsvImportRun` hält den Zustand eines Imports (eine Datei → Vorschauzeilen). Sie ruft diese Themen-Objekte auf:
  `CsvFormatDetection` (Trennzeichen, Kopfzeile → `CsvColumns`, welche Bank) · `CsvRowReader` (eine Zeile lesen:
  Datum, Betrag, Texte, übersprungene Zeilen) · `CsvAmountParsing` · `CsvMerchantRuleMatching` ·
  `CsvCashAndManualMatching` · `CsvFixedItemMatching` · `CsvDuplicateDetection` (`DuplicatePair`, `DuplicateScan`) ·
  `CsvLiveCaptureMatching` (Abgleich mit Push-Buchungen) · `CsvPreviewEditing` (Vorschau ändern, in Buchungen umwandeln).
  ViewModel, `ImportCommitter` und `BankNotificationParser` rufen diese Objekte ebenfalls direkt auf.

### Oberfläche (`ui/`)

- **Grundgerüst:** `FinanzKompassApp.kt` (Zustand, Tabs) mit `AppNavigation.kt` (Leisten), `AppDialogs.kt` (welcher
  Dialog wann aufgeht), `AppOverlayScreens.kt` (Sperrbildschirm, Einrichtung, Einstellungen), `AppFileHelpers.kt`.
- **Buchungen-Tab:** `TransactionsScreen.kt` mit `TransactionListControls` (Suche, Filter, Sortierung),
  `TransactionListSections`, `TransactionRowCard` (eine Zeile), `TransactionFilterDialog`, `TransactionListLogic`.
- **Budgets-Tab:** `BudgetsScreen.kt`, die Liste hinter den Jahresausgaben ist `AnnualExpensesScreen.kt`.
- **Einstellungen:** `SettingsScreen.kt` (Hauptliste) mit `SettingsAiCards`, `SettingsPreferencesCard`,
  `SettingsDataSubscreens` (Backup, Löschen), `SettingsRulesAndProfileSubscreens`, `SettingsErrorLogsSubscreen`,
  `SettingsHelpSubscreen`.
- **Bearbeiten-Dialoge (`sheets/`):** eine Datei je Dialog, z. B. `BudgetEditSheet`, `FixedItemEditSheet`,
  `AccountEditSheet`, `CsvImportSheet`, `MarkAsRefundSheet`, `IouSheets`. Der Buchungs-Dialog ist
  `TransactionEditSheet.kt` (Zustand und Speichern) mit `TransactionEditFields` (Eingabefelder),
  `TransactionEditMoreOptions` („Weitere Optionen“) und `TransactionEditDialogs` (Rückfragen).

---

## Wichtige Begriffe im Code

| In der App | Im Code | Bedeutung |
|---|---|---|
| Buchung | `TransactionEntity` | Eine Kontobewegung. `type` ist `EXPENSE`, `INCOME`, `REFUND` (Rückzahlung) oder `TRANSFER` (Umbuchung). |
| Fixkosten / Verträge | `FixedItemEntity` | Regelmäßige Einnahmen und Ausgaben mit Intervall und ggf. Kündigungsfrist. |
| Monats-/Jahresbudget | `BudgetEntity` mit `BudgetPeriod.MONTHLY` / `ANNUAL` | Geplanter Betrag je Kategorie. |
| Freies Geld (Jahrespool) | `AnnualPoolBreakdown`, `freeYearMoneyCents` | Was übers Jahr nach Fixkosten und Budgets übrig bleibt. Buchungen in Sparkategorien (`isSavingsCategory`) sind keine Ausgabe: Sie stehen in `investedSavingsCents`, umlegen lässt sich nur `distributableCents`. |
| Teil umlegen | `BudgetAllocationEntity` | Ein Teil des freien Geldes, der einem Budget zugeschlagen wird. |
| Verliehenes Geld | `IouShareEntity` | Teil einer Ausgabe, den andere zurückzahlen. Er zählt weder als Ausgabe noch beim Zurückkommen als Einnahme. |
| Rückzahlung | `TransactionType.REFUND` | Erstattung, die mit der ursprünglichen Ausgabe verrechnet wird. |
| Kosten verteilen | `ExpenseAllocationMode` | Eine Ausgabe auf das Jahr oder einen Zeitraum verteilen statt im Buchungsmonat zu zählen. |
| Kontostand-Anker | `BalanceAnchorSource` | Ein echter Kontostand (Bank, CSV oder von Hand), von dem aus der Saldo gerechnet wird. |

**Konventionen, die überall gelten:**
- Geldbeträge sind immer **Cent als `Long`** (`amountCents`, `…Cents`), nie Gleitkommazahlen.
- Ein Monat ist ein Text `"JJJJ-MM"` (`yearMonth`), ein Tag eine Zahl `JJJJMMTT` (`dateKey`, z. B. `20261209`).
- Ausgeblendete Buchungen (`isHidden`) zählen weder im Kontostand noch in Budgets und Übersicht. Sie bleiben
  gespeichert, damit spätere Importe sie wiedererkennen und nicht erneut anlegen.

---

## Wo finde ich …?

| Ich will … | Dann schau in … |
|---|---|
| verstehen, wie eine Zahl auf der Übersicht entsteht | `FinanzKompassViewModel` (Aufbau von `uiState`) → `domain/OverviewCalculations`, `BudgetCalculations`, `AnnualPoolCalculations` |
| eine neue Bank für den CSV-Import ergänzen | `domain/CsvImportModels` (`BankCsvFormat`), `CsvFormatDetection` (`detectColumns`, `detectFormat`), `CsvRowReader` (Sonderzeilen), `CsvBankImporter` (`parseCsv`) |
| eine Bank-App für die Live-Erfassung ergänzen | `bank/LiveCaptureBanks`, `bank/BankNotificationParser` (neue Wortlaute in die benannten Schlüsselwort-Listen wie `incomingKeywords`, `outgoingKeywords` oder in `extractCounterparty`) |
| eine neue Spalte in der Datenbank anlegen | `data/model/Entities.kt` + Migration in `data/db/AppDatabase.kt` (Version erhöhen, Schema landet in `app/schemas/`) + `domain/BackupSerializer` (Export in `exportFullJson`, Import im passenden `parse…` je Tabelle, mit Standardwert für ältere Backups) |
| einen Bildschirm ändern | `ui/screens/` (Tabs) bzw. `ui/sheets/` (Bearbeiten-Dialoge) |
| eine Nutzeraktion nachverfolgen | Aufruf in `ui/…` → gleichnamige Funktion im ViewModel → Feature-Klasse in der passenden `viewmodel/…Actions.kt` → `FinanceRepository` |

---

## Bauen und testen

```
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Die Unit-Tests (`app/src/test/`) laufen ohne Gerät; Datenbank-Tests nutzen Robolectric. Die Dateinamen sagen, was
geprüft wird (z. B. `DoubleCountingTest`, `BalanceAnchorTest`, `BankNotificationTest`).
