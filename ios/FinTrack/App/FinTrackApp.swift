import SwiftUI

@main struct FinTrackApp: App {
    @State private var model: AppModel?
    @State private var failure: String?
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            Group {
                if let model {
                    Home(model: model)
                        .environment(\.locale, Locale(identifier: "de_DE"))
                        .tint(Color(red: 0.45, green: 0.39, blue: 0.92))
                        .onChange(of: phase) { _, value in
                            if value == .active { model.updateRecurring() }
                        }
                } else if let failure {
                    ContentUnavailableView("Datenbank nicht verfügbar", systemImage: "externaldrive.badge.exclamationmark", description: Text(failure))
                } else {
                    ProgressView().task {
                        do {
                            let folder = try FileManager.default.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
                            model = try AppModel(path: folder.appending(path: "FinTrack.sqlite").path)
                            model?.updateRecurring()
                        } catch { failure = error.localizedDescription }
                    }
                }
            }
        }
    }
}

extension AppModel {
    func updateRecurring() {
        perform { _ = repository.ensureAutoFixedTransactionsForMonth(DateUtils.currentYearMonth()) }
    }
}
