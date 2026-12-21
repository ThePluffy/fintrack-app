import SwiftUI

struct Editor: View {
    let model: AppModel
    let page: Page
    @Environment(\.dismiss) var dismiss
    @State private var name = ""
    @State private var amount = ""
    @State private var kind = "EXPENSE"
    @State private var accountType = AccountType.CHECKING
    @State private var account = 0
    @State private var target = 0
    @State private var category = 0
    @State private var day = DateUtils.currentDayOfMonth()
    @State private var date = Date()
    @State private var period = BudgetPeriod.MONTHLY
    var db: FinanceRepository { model.repository }
    var needsAccount: Bool { page == .entries || page == .fixed }
    var creatingAccount: Bool { page == .forecast || (needsAccount && db.accounts.isEmpty) }
    var categories: [CategoryEntity] {
        db.categories.filter { c in
            c.isIncome == (kind == "INCOME") && (page != .budgets ||
                (c.budgetPeriod == period && !db.budgets.contains { $0.categoryId == c.id }))
        }
    }
    static func parseCents(_ text: String) -> Int? {
        let input = text.trimmed.replacing(",", ".")
        guard input.wholeMatch(of: #/-?[0-9]{1,10}(\.[0-9]{1,2})?/#) != nil,
              let value = Decimal(string: input, locale: Locale(identifier: "en_US_POSIX")) else { return nil }
        return NSDecimalNumber(decimal: value * 100).intValue
    }
    var valid: Bool {
        guard let cents = Self.parseCents(amount), creatingAccount || cents > 0 else { return false }
        if creatingAccount { return !name.trimmed.isEmpty && !db.accounts.contains { $0.name.equalsIgnoreCase(name.trimmed) } }
        if page == .budgets { return categories.contains { $0.id == category } }
        return account != 0 && (kind == "TRANSFER" ? target != 0 && target != account : !name.trimmed.isEmpty)
    }
    var title: String {
        if creatingAccount { return "Neues Konto" }
        return page == .budgets ? "Neues Budget" : page == .fixed ? "Monatlicher Fixposten" : "Neue Buchung"
    }
    var body: some View {
        NavigationStack {
            Form {
                if creatingAccount {
                    Section(needsAccount ? "Zuerst ein Konto anlegen" : "Konto") {
                        TextField("Kontoname", text: $name)
                        Picker("Kontoart", selection: $accountType) {
                            ForEach(["CHECKING", "SAVINGS_DEPOT", "CASH", "WALLET"], id: \.self) { Text(AccountType.labelGerman($0)).tag($0) }
                        }
                    }
                } else if page == .budgets {
                    Picker("Zeitraum", selection: $period) {
                        Text("Monat").tag("MONTHLY")
                        Text("Jahr").tag("ANNUAL")
                    }.pickerStyle(.segmented).onChange(of: period) { category = 0 }
                } else {
                    Picker("Art", selection: $kind) {
                        Text("Ausgabe").tag("EXPENSE")
                        Text("Einnahme").tag("INCOME")
                        if page == .entries && db.accounts.count > 1 { Text("Umbuchung").tag("TRANSFER") }
                    }.pickerStyle(.segmented).onChange(of: kind) { category = 0 }
                    if kind != "TRANSFER" { TextField("Bezeichnung", text: $name) }
                    Picker("Konto", selection: $account) {
                        ForEach(db.accounts) { Text($0.name).tag($0.id) }
                    }.onChange(of: account) { if target == account { target = 0 } }
                    if kind == "TRANSFER" {
                        Picker("Zielkonto", selection: $target) {
                            Text("Auswählen").tag(0)
                            ForEach(db.accounts.filter { $0.id != account }) { Text($0.name).tag($0.id) }
                        }
                    }
                    if page == .entries {
                        DatePicker("Datum", selection: $date, displayedComponents: .date)
                    } else {
                        Stepper("Monatlich am \(day).", value: $day, in: 1...31)
                    }
                }
                Section(creatingAccount ? "Anfangssaldo in €" : "Betrag in €") {
                    TextField("0,00", text: $amount).keyboardType(creatingAccount ? .numbersAndPunctuation : .decimalPad)
                    if !creatingAccount && kind != "TRANSFER" {
                        Picker("Kategorie", selection: $category) {
                            Text(page == .budgets ? "Auswählen" : "Keine").tag(0)
                            ForEach(categories) { Text($0.name).tag($0.id) }
                        }
                    }
                }
            }
            .navigationTitle(title).navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Abbrechen") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("Speichern", action: save).disabled(!valid) }
            }
            .onAppear { account = db.accounts.first?.id ?? 0 }
        }
    }

    func save() {
        guard valid, let cents = Self.parseCents(amount) else { return }
        let cat = category == 0 ? nil : category
        if creatingAccount {
            model.perform {
                db.upsertAccount(.init(name: name.trimmed, accountType: accountType, initialBalanceCents: cents))
                model.undoSteps = []
            }
        } else if page == .entries {
            let parts = Calendar(identifier: .gregorian).dateComponents([.year, .month, .day], from: date)
            let ym = DateUtils.formatYearMonthKey(parts.year!, parts.month!)
            model.saveTransaction(.init(merchantInput: name.trimmed, amountCents: cents, type: kind, yearMonth: ym,
                dayOfMonth: parts.day!, accountId: account, categoryId: cat, transferAccountId: kind == "TRANSFER" ? target : nil))
            model.month = ym
        } else {
            model.perform {
                if let c = categories.first(where: { $0.id == category }), page == .budgets {
                    db.upsertBudget(.init(name: c.name, categoryId: category, limitCents: cents, period: period))
                } else if page == .fixed {
                    db.upsertFixedItem(.init(title: name.trimmed, type: kind, amountCents: cents, dayOfMonth: day,
                        categoryId: cat, accountId: account, startYearMonth: DateUtils.currentYearMonth()))
                    _ = db.ensureAutoFixedTransactionsForMonth(DateUtils.currentYearMonth())
                }
                model.undoSteps = []
            }
        }
        dismiss()
    }
}
