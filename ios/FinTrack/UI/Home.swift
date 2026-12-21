import SwiftUI
import Charts

func euros(_ cents: Int) -> String {
    (Decimal(cents) / 100).formatted(.currency(code: "EUR").locale(Locale(identifier: "de_DE")))
}

enum Page: String, CaseIterable, Identifiable {
    case overview = "Übersicht", budgets = "Budgets", fixed = "Fixkosten", entries = "Buchungen", forecast = "Prognose"
    var id: String { rawValue }
    var symbol: String {
        switch self {
        case .overview: "square.grid.2x2.fill"
        case .budgets: "chart.pie.fill"
        case .fixed: "calendar"
        case .entries: "list.bullet.rectangle"
        case .forecast: "chart.line.uptrend.xyaxis"
        }
    }
}

struct Home: View {
    @Bindable var model: AppModel
    @State private var editor: Page?
    @State private var files = false
    @State private var search = ""
    var s: FinTrackUiState { model.state }
    var db: FinanceRepository { model.repository }

    var body: some View {
        TabView {
            ForEach(Page.allCases) { page in
                NavigationStack {
                    List {
                        if page != .fixed && page != .forecast {
                            Picker("Monat", selection: $model.month) {
                                ForEach(s.availableYearMonths.reversed(), id: \.self) { month in
                                    Text(DateUtils.formatMonthYearGerman(month)).tag(month)
                                }
                            }
                        }
                        switch page {
                        case .overview: overview
                        case .budgets: budgets
                        case .fixed: recurring
                        case .entries:
                            TextField("Buchungen suchen", text: $search)
                            entries(s.transactionsForMonth.filter { search.isEmpty || $0.merchantName.localizedCaseInsensitiveContains(search) })
                        case .forecast: forecast
                        }
                    }
                    .navigationTitle(page == .overview ? "FinTrack" : page.rawValue)
                    .toolbar {
                        ToolbarItem(placement: .topBarLeading) {
                            Button("Daten", systemImage: "folder") { files = true }
                        }
                        if let undo = model.undoSteps.last {
                            ToolbarItem {
                                Button("Rückgängig", systemImage: "arrow.uturn.backward") {
                                    model.perform { model.undoSteps.removeAll(); undo.revert() }
                                }.accessibilityHint(undo.label)
                            }
                        }
                        ToolbarItem {
                            Button("Hinzufügen", systemImage: "plus") {
                                editor = page == .overview ? .entries : page
                            }
                        }
                    }
                }.tabItem { Label(page.rawValue, systemImage: page.symbol) }
            }
        }
        .sheet(item: $editor) { Editor(model: model, page: $0) }
        .sheet(isPresented: $files) { FilesView(model: model) }
        .alert("FinTrack", isPresented: Binding(get: { model.message != nil }, set: { if !$0 { model.message = nil } })) {
            Button("OK") { model.message = nil }
        } message: { Text(model.message ?? "") }
    }

    var overview: some View {
        let o = s.overview
        return Group {
            VStack(alignment: .leading, spacing: 10) {
                Label("Verfügbar", systemImage: "wallet.bifold").font(.headline)
                Text(euros(o.availableCents)).font(.largeTitle.bold()).minimumScaleFactor(0.5).lineLimit(1)
                Text("≈ \(euros(o.dailyAvailableCents)) pro Tag · \(o.remainingDays) Tage").font(.subheadline)
            }.foregroundStyle(.white).padding(.vertical, 12)
                .listRowBackground(LinearGradient(colors: [Color(red: 0.13, green: 0.12, blue: 0.29), .indigo], startPoint: .topLeading, endPoint: .bottomTrailing))
            Section {
                LabeledContent("Einnahmen", value: euros(o.totalMonthlyIncomeCents))
                LabeledContent("Fixkosten", value: euros(o.fixedExpensesCents))
                LabeledContent("Variable Ausgaben", value: euros(o.variableExpensesCents))
            }
            if s.accounts.isEmpty {
                Section("Erste Schritte") {
                    Button("Konto anlegen", systemImage: "building.columns") { editor = .forecast }
                    Text("Lege zuerst dein Konto und den Anfangssaldo fest. Danach kannst du Einnahmen und Ausgaben erfassen.").foregroundStyle(.secondary)
                }
            } else {
                Button("Neue Buchung", systemImage: "plus.circle.fill") { editor = .entries }
                entries(Array(s.transactionsForMonth.prefix(5)))
            }
        }
    }

    func entries(_ rows: [TransactionEntity]) -> some View {
        Section("Buchungen") {
            if rows.isEmpty { Text("Keine Buchungen").foregroundStyle(.secondary) }
            ForEach(rows) { t in
                HStack {
                    VStack(alignment: .leading) {
                        Text(t.merchantName)
                        Text([DateUtils.formatDateGerman(t.dateKey), s.account(t.accountId)?.name, s.category(t.categoryId)?.name].compactMap { $0 }.joined(separator: " · ")).font(.caption).foregroundStyle(.secondary)
                    }
                    Spacer()
                    Text((t.type == "TRANSFER" ? "⇄ " : "") + euros(t.type == "EXPENSE" ? -t.amountCents : t.amountCents))
                        .foregroundStyle(t.type == "INCOME" || t.type == "REFUND" ? Color.green : .primary)
                }.swipeActions {
                    Button("Löschen", role: .destructive) { model.deleteTransaction(t) }
                }
            }
        }
    }

    var budgets: some View {
        Group {
            if db.budgets.isEmpty { Button("Erstes Budget anlegen") { editor = .budgets } }
            ForEach([BudgetPeriod.MONTHLY, BudgetPeriod.ANNUAL], id: \.self) { period in
                Section(period == BudgetPeriod.MONTHLY ? "Monatsbudgets" : "Jahresbudgets") {
                    ForEach(period == BudgetPeriod.MONTHLY ? s.monthlyBudgets : s.annualBudgets, id: \.budget.id) { p in
                        VStack(alignment: .leading, spacing: 8) {
                            Text(p.budget.name).bold()
                            ProgressView(value: min(1, max(0, p.progressRatio))).tint(p.overdrawnCents > 0 ? .red : .indigo)
                            Text("\(euros(p.netSpentCents)) von \(euros(p.effectiveLimitCents))").font(.caption)
                        }.swipeActions {
                            Button("Löschen", role: .destructive) {
                                model.perform { db.deleteBudget(p.budget); model.undoSteps = [] }
                            }
                        }
                    }
                }
            }
        }
    }

    var recurring: some View {
        Group {
            if s.fixedItems.isEmpty { Button("Fixposten hinzufügen") { editor = .fixed } }
            ForEach(["INCOME", "EXPENSE"], id: \.self) { kind in
                Section(kind == "INCOME" ? "Einnahmen" : "Ausgaben") {
                    ForEach(s.fixedItems.filter { $0.type == kind }) { item in
                        LabeledContent(item.title, value: euros(item.amountCents))
                            .swipeActions {
                                Button("Löschen", role: .destructive) {
                                    model.perform { db.deleteFixedItemWithAutoPlaceholders(item); model.undoSteps = [] }
                                }
                            }
                    }
                }
            }
        }
    }

    var forecast: some View {
        let f = s.nextMonthForecast
        return Group {
            Section("Konten") {
                ForEach(s.accounts, id: \.account.id) { a in
                    LabeledContent(a.account.name, value: euros(a.balanceCents))
                }
                LabeledContent("Gesamtvermögen", value: euros(s.totalWealthCents)).bold()
                Button("Konto hinzufügen") { editor = .forecast }
            }
            Section("Prognose · " + DateUtils.formatMonthYearGerman(f.nextYearMonth)) {
                LabeledContent("Einnahmen", value: euros(f.expectedIncomeCents))
                LabeledContent("Fixkosten", value: euros(f.expectedFixedExpensesCents))
                LabeledContent("Budgets", value: euros(f.expectedBudgetsCents))
                LabeledContent("Frei", value: euros(f.expectedFreeCents)).bold()
            }
            Section("Monatssaldo in €") {
                Chart(s.trends, id: \.yearMonth) { point in
                    BarMark(x: .value("Monat", point.label), y: .value("Saldo", Double(point.incomeCents - point.expenseCents) / 100))
                        .foregroundStyle(point.incomeCents >= point.expenseCents ? Color.teal : .red)
                }.frame(height: 180)
            }
        }
    }
}
