# FinTrack for iPhone

Open FinTrack.xcodeproj in Xcode and run the FinTrack scheme on an iPhone simulator. The deployment target is iOS 17. The generated project is included. XcodeGen is only needed to regenerate it after changing project.yml or adding source files. Run the tests with Command-U.

To deploy to an iPhone, select your Apple development team in Signing & Capabilities, change de.thepluffy.fintrack to a unique identifier if needed, select the connected iPhone and run. The unsigned device build needs signing before installation.

## First use

Choose Konto anlegen and enter an opening balance. Add monthly income and bills under Fixkosten, set category limits under Budgets, and record individual payments under Buchungen. Swipe a booking to delete it. The undo button reverses the latest supported change. Prognose displays account balances and the forecast for the month after the selected month.

Use the folder button for bank CSV import, CSV export and full JSON export. Exported files contain unencrypted financial data. Store them privately. This build has no JSON restore screen.

## Scope

This German-language SwiftUI port uses a local SQLite database. It covers the core offline workflows. It lacks full Android feature parity, including bank sync, AI scans, notification capture, biometric lock, widgets, advanced split and reimbursement screens, and the scenario planner. Recurring entries are generated for the current month when the app becomes active. Months skipped while the app was closed are not backfilled automatically.

Based on ThePluffy/fintrack-app at 963e6ec and the local Swift port. See the repository LICENSE. The compass icon follows the Lucide compass design used in the Android resources.
