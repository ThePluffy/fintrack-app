import SwiftUI
import UniformTypeIdentifiers

struct ExportFile: FileDocument {
    static var readableContentTypes: [UTType] { [.json, .commaSeparatedText] }
    let data: Data
    init(_ text: String) { data = Data(text.utf8) }
    init(configuration: ReadConfiguration) throws { data = configuration.file.regularFileContents ?? Data() }
    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper { FileWrapper(regularFileWithContents: data) }
}

struct FilesView: View {
    let model: AppModel
    @Environment(\.dismiss) var dismiss
    @State private var exporting = false
    @State private var importing = false
    @State private var file = ExportFile("")
    @State private var format = UTType.json
    @State private var account = 0
    @State private var rows = [ImportPreviewItem]()
    @State private var status = ""
    var db: FinanceRepository { model.repository }
    var body: some View {
        NavigationStack {
            List {
                Section("Export · unverschlüsselt") {
                    Button("JSON-Backup speichern") {
                        format = .json
                        file = ExportFile(BackupSerializer.exportFullJson(db.fullSnapshot()))
                        exporting = true
                    }
                    Button("Buchungen als CSV speichern") {
                        format = .commaSeparatedText
                        file = ExportFile(BackupSerializer.exportTransactionsCsv(db.transactions, db.accounts, db.categories))
                        exporting = true
                    }
                }
                Section("Bankumsätze importieren") {
                    if db.accounts.isEmpty { Text("Lege zuerst ein Konto an.") }
                    else {
                        Picker("Konto", selection: $account) {
                            ForEach(db.accounts) { Text($0.name).tag($0.id) }
                        }.onChange(of: account) { rows = []; status = "" }
                        Button("CSV auswählen") { importing = true }
                    }
                    if !status.isEmpty { Text(status).font(.footnote) }
                }
                if !rows.isEmpty {
                    Button("Auswahl importieren", action: commit).disabled(!rows.contains(where: \.isSelectedForImport))
                    ForEach($rows) { $row in
                        Toggle(isOn: $row.isSelectedForImport) {
                            Text(row.merchantName)
                            Text("\(DateUtils.formatDateGerman(row.dateKey)) · \(euros(row.type == "EXPENSE" ? -row.amountCents : row.amountCents))")
                        }
                    }
                }
            }
            .navigationTitle("Daten")
            .toolbar { Button("Fertig") { dismiss() } }
            .onAppear { account = db.accounts.first?.id ?? 0 }
            .fileExporter(isPresented: $exporting, document: file, contentType: format, defaultFilename: "FinTrack") {
                if case .failure(let error) = $0 { status = error.localizedDescription }
            }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.commaSeparatedText, .plainText]) { result in
                do { try load(result.get()) } catch { status = error.localizedDescription }
            }
        }
    }

    func load(_ url: URL) throws {
        guard let a = db.accounts.first(where: { $0.id == account }) else { return }
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        rows = []
        let data = try Data(contentsOf: url)
        let text = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
        let result = CsvBankImporter.parseCsv(csvContent: text, targetAccount: a, allAccounts: db.accounts, categories: db.categories,
            rules: db.merchantRules, existingTransactions: db.transactions, existingHashes: db.allExternalHashes, fixedItems: db.fixedItems)
        rows = result.items.filter { !$0.isDuplicate }
        status = result.errorMessage ?? "\(rows.count) Buchungen · \(result.skippedDuplicatesCount) Duplikate · \(result.unreadableRowsCount) unlesbar · \(result.pendingRowsCount) vorgemerkt"
    }

    func commit() {
        do {
            let result = try model.committer.commit(rows.filter(\.isSelectedForImport), rememberCategoriesAsRules: false)
            model.pushUndo(result.label, result.revert)
            model.month = result.latestYearMonth ?? DateUtils.currentYearMonth()
            model.message = result.label
            dismiss()
        } catch { status = error.localizedDescription }
    }
}
