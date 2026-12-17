import XCTest
@testable import FinTrack

// Hand-ported tests of the backup format: the Kotlin originals build their files with org.json.

extension BackupRoundtripTest {
    func test_older_backups_without_start_month_derive_it_from_the_earliest_linked_booking() throws {
        let json = JSONObject(BackupSerializer.exportFullJson(payload()))
        json.getJSONArray("fixedItems").getJSONObject(0).remove("startYearMonth")
        json.remove("tariffAlerts")
        let restored = try BackupSerializer.parseFullJson(json.toString())
        XCTAssertEqual("2025-11", restored.fixedItems.kSingle().startYearMonth)
        XCTAssertEqual([TariffAlertEntity](), restored.tariffAlerts)

        // Without any linked booking the current month is used
        json.put("transactions", JSONArray())
        let restoredNoTx = try BackupSerializer.parseFullJson(json.toString())
        XCTAssertEqual(DateUtils.currentYearMonth(), restoredNoTx.fixedItems.kSingle().startYearMonth)
    }

    func test_legacy_backups_drop_internal_transfer_bookings_and_rules_while_keeping_regular_data() throws {
        let json = JSONObject(BackupSerializer.exportFullJson(payload()))
        json.getJSONArray("transactions").put(
            JSONObject().put("id", 99).put("merchantName", "Umbuchung").put("rawPurpose", "Umbuchung").put("amountCents", 20_000)
                .put("type", "INTERNAL_TRANSFER").put("yearMonth", "2025-11").put("dayOfMonth", 2).put("dateKey", 20251102)
                .put("accountId", 1).put("counterAccountId", 2))
        json.put("rules", JSONArray()
            .put(JSONObject().put("id", 1).put("pattern", "PayPal").put("displayNameOverride", "PayPal").put("categoryId", 0).put("isInternalTransferRule", true))
            .put(JSONObject().put("id", 2).put("pattern", "REWE").put("displayNameOverride", "REWE").put("categoryId", 10).put("isInternalTransferRule", false)))

        let restored = try BackupSerializer.parseFullJson(json.toString())
        XCTAssertEqual(1, restored.transactions.count)
        XCTAssertEqual("Vermieter", restored.transactions.kSingle().merchantName)
        XCTAssertEqual(1, restored.rules.count)
        XCTAssertEqual("REWE", restored.rules.kSingle().pattern)
    }

    private func roundtrip(_ other: TransactionEntity, without key: String) throws -> (json: String, now: [TransactionEntity], legacy: [TransactionEntity]) {
        let json = BackupSerializer.exportFullJson(payload().copy { $0.transactions = [tx, other] })
        let legacy = JSONObject(json)
        legacy.getJSONArray("transactions").getJSONObject(1).remove(key)
        return (json, try BackupSerializer.parseFullJson(json).transactions, try BackupSerializer.parseFullJson(legacy.toString()).transactions)
    }

    func test_hidden_flag_survives_json_backup_roundtrip_while_csv_export_omits_hidden_transactions() throws {
        let hiddenTx = tx.copy { $0.id = 10; $0.merchantName = "Versteckte Buchung"; $0.isHidden = true }
        let r = try roundtrip(hiddenTx, without: "isHidden")
        XCTAssertEqual(2, r.now.count)
        XCTAssertFalse(r.now.kFirst { $0.id == 9 }.isHidden)
        XCTAssertTrue(r.now.kFirst { $0.id == 10 }.isHidden)
        // Backwards compatibility: older JSON without "isHidden" defaults to false
        XCTAssertFalse(r.legacy.kFirst { $0.id == 10 }.isHidden)

        // CSV export skips hidden bookings
        let csv = BackupSerializer.exportTransactionsCsv([tx, hiddenTx], [account], [])
        let lines = csv.kRemovePrefix("\u{FEFF}").kLines().filter { $0.kIsNotBlank() }
        XCTAssertEqual(2, lines.count)
        XCTAssertTrue(lines[1].contains("Vermieter"))
        XCTAssertFalse(csv.contains("Versteckte Buchung"))
    }

    func test_isCategoryManual_flag_survives_json_backup_roundtrip_with_backwards_compatible_default() throws {
        let r = try roundtrip(tx.copy { $0.id = 11; $0.merchantName = "Amazon Geschenk"; $0.isCategoryManual = true }, without: "isCategoryManual")
        XCTAssertFalse(r.now.kFirst { $0.id == 9 }.isCategoryManual)
        XCTAssertTrue(r.now.kFirst { $0.id == 11 }.isCategoryManual)
        XCTAssertFalse(r.legacy.kFirst { $0.id == 11 }.isCategoryManual)
    }

    func test_savingsGoalId_survives_json_backup_roundtrip_with_backwards_compatible_default() throws {
        let goalIncome = tx.copy { $0.id = 12; $0.merchantName = "Bonus"; $0.type = TransactionType.INCOME; $0.fixedItemId = nil; $0.savingsGoalId = 7 }
        let r = try roundtrip(goalIncome, without: "savingsGoalId")
        XCTAssertNil(r.now.kFirst { $0.id == 9 }.savingsGoalId)
        XCTAssertEqual(7, r.now.kFirst { $0.id == 12 }.savingsGoalId)
        XCTAssertNil(r.legacy.kFirst { $0.id == 12 }.savingsGoalId)
    }
}

extension FullBackupPayload {
    func copy(_ change: (inout FullBackupPayload) -> Void) -> FullBackupPayload { var c = self; change(&c); return c }
}

extension BackupParseCharacterizationTest {
    func test_missing_fields_of_older_backups_get_their_defaults() throws {
        func one(_ o: JSONObject) -> JSONArray { JSONArray().put(o) }
        let json = JSONObject()
            .put("version", 1)
            .put("accounts", JSONArray().put(JSONObject().put("id", 1).put("name", "A")).put(JSONObject().put("id", 2).put("name", "B")))
            .put("categories", JSONArray().put(JSONObject().put("id", 10).put("name", "Essen")).put(JSONObject().put("id", 11).put("name", "Urlaub")))
            .put("budgets", one(JSONObject().put("id", 20).put("name", "Essen")))
            .put("allocations", one(JSONObject()))
            .put("fixedItems", one(JSONObject().put("id", 40).put("title", "Miete")))
            .put("transactions", one(JSONObject().put("id", 50).put("merchantName", "X").put("yearMonth", "2026-03")))
            .put("rules", one(JSONObject().put("pattern", "x")))
            .put("monthlySavings", one(JSONObject().put("yearMonth", "2026-03")))
            .put("savingsGoals", one(JSONObject().put("name", "G")))
            .put("insuranceChecks", one(JSONObject().put("insuranceType", "HAFTPFLICHT")))
            .put("lifeProfile", JSONObject())
            .put("tariffAlerts", one(JSONObject()))
            .put("iouShares", one(JSONObject()))
        let before = Int(Date().timeIntervalSince1970 * 1000)
        let parsed = try BackupSerializer.parseFullJson(json.toString())
        let after = Int(Date().timeIntervalSince1970 * 1000) + 1
        func assertNow(_ value: Int) { XCTAssertTrue((before...after).contains(value), "\(value) not in [\(before), \(after)]") }

        XCTAssertEqual([AccountEntity(id: 1, name: "A", sortOrder: 0), AccountEntity(id: 2, name: "B", sortOrder: 1)], parsed.accounts)
        XCTAssertEqual([
            CategoryEntity(id: 10, name: "Essen", budgetPeriod: BudgetPeriod.MONTHLY, sortOrder: 0),
            CategoryEntity(id: 11, name: "Urlaub", budgetPeriod: BudgetPeriod.ANNUAL, sortOrder: 1),
        ], parsed.categories)
        XCTAssertEqual([BudgetEntity(id: 20, name: "Essen", categoryId: 0, limitCents: 0)], parsed.budgets)
        let allocation = parsed.allocations.kSingle()
        assertNow(allocation.createdAt)
        XCTAssertEqual(BudgetAllocationEntity(id: 0, year: DateUtils.currentYear(), budgetId: 0, amountCents: 0, createdAt: allocation.createdAt), allocation)
        // No startYearMonth: earliest linked booking, otherwise the current month
        XCTAssertEqual([FixedItemEntity(id: 40, title: "Miete", amountCents: 0, startYearMonth: DateUtils.currentYearMonth())], parsed.fixedItems)
        let tx = parsed.transactions.kSingle()
        assertNow(tx.createdAt)
        XCTAssertEqual(TransactionEntity(id: 50, merchantName: "X", amountCents: 0, yearMonth: "2026-03", dateKey: 0, accountId: 0, createdAt: tx.createdAt), tx)
        let rule = parsed.rules.kSingle()
        assertNow(rule.createdAt)
        XCTAssertEqual(MerchantRuleEntity(id: 0, pattern: "x", categoryId: 0, createdAt: rule.createdAt), rule)
        let saving = parsed.monthlySavings.kSingle()
        assertNow(saving.confirmedAt)
        XCTAssertEqual(MonthlySavingsEntity(yearMonth: "2026-03", savedCents: 0, confirmedAt: saving.confirmedAt), saving)
        XCTAssertEqual([SavingsGoalEntity(id: 0, name: "G", targetCents: 0)], parsed.savingsGoals)
        XCTAssertEqual([InsuranceCheckEntity(id: 0, insuranceType: "HAFTPFLICHT", description: "")], parsed.insuranceChecks)
        XCTAssertEqual(UserLifeProfileEntity(), parsed.lifeProfile)
        let alert = parsed.tariffAlerts.kSingle()
        assertNow(alert.createdAt)
        XCTAssertEqual(TariffAlertEntity(id: 0, title: "", summary: "", createdAt: alert.createdAt), alert)
        let share = parsed.iouShares.kSingle()
        assertNow(share.createdAt)
        XCTAssertEqual(IouShareEntity(id: 0, expenseTransactionId: 0, personName: "", amountCents: 0, createdAt: share.createdAt), share)
    }

    func test_explicit_json_nulls_and_blank_refund_month() throws {
        let n = JSONObject.NULL
        let tx = JSONObject()
            .put("id", 50).put("merchantName", "X").put("yearMonth", "2026-03")
            .put("categoryId", n).put("fixedItemId", n).put("externalHash", n)
            .put("linkedRefundTxId", n).put("refundTargetYearMonth", "")
            .put("transferAccountId", n).put("savingsGoalId", n)
            .put("splitParentTxId", n).put("costOfIncomeTxId", n).put("createdAt", 3)
        let tx2 = JSONObject()
            .put("id", 51).put("merchantName", "Y").put("yearMonth", "2026-03").put("refundTargetYearMonth", n)
            .put("externalHash", "").put("createdAt", 4)
        let profile = JSONObject().put("hasCar", n).put("hasPets", true).put("livingAreaSqm", n).put("annualCarKm", 9000)
        let parsed = try BackupSerializer.parseFullJson(
            JSONObject().put("version", 1).put("transactions", JSONArray().put(tx).put(tx2)).put("lifeProfile", profile).toString())
        XCTAssertEqual([
            TransactionEntity(id: 50, merchantName: "X", amountCents: 0, yearMonth: "2026-03", dateKey: 0, accountId: 0, createdAt: 3),
            TransactionEntity(id: 51, merchantName: "Y", amountCents: 0, yearMonth: "2026-03", dateKey: 0, accountId: 0, externalHash: "", createdAt: 4),
        ], parsed.transactions)
        XCTAssertEqual(UserLifeProfileEntity(hasPets: true, annualCarKm: 9000), parsed.lifeProfile)
    }

    func test_category_budget_period_comes_from_the_field_an_annual_budget_or_the_name() throws {
        func category(_ id: Int, _ name: String, _ period: Any?) -> JSONObject {
            let o = JSONObject().put("id", id).put("name", name)
            return period == nil ? o : o.put("budgetPeriod", period)
        }
        let json = JSONObject()
            .put("version", 1)
            .put("budgets", JSONArray().put(JSONObject().put("id", 1).put("name", "B").put("categoryId", 13).put("period", BudgetPeriod.ANNUAL)))
            .put("categories", JSONArray()
                .put(category(10, "Urlaub", BudgetPeriod.MONTHLY))
                .put(category(11, "Essen", BudgetPeriod.ANNUAL))
                .put(category(12, "Essen", "WEEKLY"))
                .put(category(13, "Reisen", nil))
                .put(category(14, " Zinsen ", JSONObject.NULL))
                .put(category(15, "Urlaub", ""))
                .put(category(16, "Sonstiges", nil)))
        let categories = try BackupSerializer.parseFullJson(json.toString()).categories
        XCTAssertEqual([10, 11, 12, 13, 14, 15, 16], categories.map(\.id))
        XCTAssertEqual([
            BudgetPeriod.MONTHLY, BudgetPeriod.ANNUAL, BudgetPeriod.MONTHLY, BudgetPeriod.ANNUAL, BudgetPeriod.ANNUAL,
            BudgetPeriod.ANNUAL, BudgetPeriod.MONTHLY,
        ], categories.map(\.budgetPeriod))
    }

    func test_fixed_item_start_month_comes_from_the_earliest_kept_booking() throws {
        func tx(_ id: Int, _ yearMonth: String, _ fixedId: Int?, type: String = TransactionType.EXPENSE) -> JSONObject {
            let o = JSONObject().put("id", id).put("merchantName", "M").put("yearMonth", yearMonth).put("type", type).put("createdAt", 1)
            return fixedId == nil ? o : o.put("fixedItemId", fixedId)
        }
        let json = JSONObject()
            .put("version", 1)
            .put("fixedItems", JSONArray()
                .put(JSONObject().put("id", 40).put("title", "A"))
                .put(JSONObject().put("id", 41).put("title", "B").put("startYearMonth", "2026-01"))
                .put(JSONObject().put("id", 42).put("title", "C").put("startYearMonth", "")))
            .put("transactions", JSONArray()
                .put(tx(1, "2025-06", 40))
                .put(tx(2, "2025-03", 40, type: "INTERNAL_TRANSFER"))
                .put(tx(3, "2025-04", 40))
                .put(tx(4, "2024-01", 41))
                .put(tx(5, "2024-01", 42))
                .put(tx(6, "2024-01", nil)))
        let parsed = try BackupSerializer.parseFullJson(json.toString())
        XCTAssertEqual(["2025-04", "2026-01", ""], parsed.fixedItems.map(\.startYearMonth))
        XCTAssertEqual([1, 3, 4, 5, 6], parsed.transactions.map(\.id))
    }

    func test_legacy_internal_transfer_rules_are_dropped() throws {
        let json = JSONObject().put("version", 1).put("rules", JSONArray()
            .put(JSONObject().put("id", 1).put("pattern", "a").put("isInternalTransferRule", true))
            .put(JSONObject().put("id", 2).put("pattern", "b").put("isInternalTransferRule", false).put("createdAt", 2)))
        XCTAssertEqual([MerchantRuleEntity(id: 2, pattern: "b", categoryId: 0, createdAt: 2)], try BackupSerializer.parseFullJson(json.toString()).rules)
    }

    func test_refused_and_broken_files() throws {
        func messageOf(_ json: String, line: UInt = #line) -> String? {
            do { _ = try BackupSerializer.parseFullJson(json) } catch { return (error as? BackupFormatException)?.message }
            XCTFail("not refused: \(json)", line: line)
            return nil
        }
        XCTAssertEqual("Die Datei ist kein FinTrack-Backup (Versionsangabe fehlt).", messageOf(#"{"accounts":[]}"#))
        XCTAssertEqual("Die Datei ist kein FinTrack-Backup (Versionsangabe fehlt).", messageOf(#"{"version":null}"#))
        XCTAssertEqual("Die Datei ist kein FinTrack-Backup (unbekannte Version).", messageOf(#"{"version":0}"#))
        XCTAssertEqual("Die Datei ist kein FinTrack-Backup (unbekannte Version).", messageOf(#"{"version":"x"}"#))
        XCTAssertEqual(
            "Das Backup stammt aus einer neueren FinTrack-Version (Format 2). Bitte aktualisiere die App und versuche es erneut.",
            messageOf(#"{"version":2}"#))
        XCTAssertEqual("Das Backup ist beschädigt (Eintrag ohne Inhalt).", messageOf(#"{"version":1,"budgets":[5]}"#))
        let noId = "Das Backup ist unvollständig: Einträge ohne ID können nicht sicher wiederhergestellt werden."
        XCTAssertEqual(noId, messageOf(#"{"version":1,"transactions":[{"merchantName":"x","yearMonth":"2026-01"}]}"#))
        XCTAssertEqual(noId, messageOf(#"{"version":1,"accounts":[{"id":0,"name":"x"}]}"#))

        // Required texts missing. Kotlin expects org.json's JSONException here; iOS has no such type, so any error counts.
        for broken in [
            #"{"version":1,"accounts":[{"id":1}]}"#, #"{"version":1,"rules":[{"id":1}]}"#, #"{"version":1,"rules":[3]}"#,
            #"{"version":1,"accounts":[{"id":1,"name":"a","balanceAnchorCents":null}]}"#, "not json",
        ] {
            XCTAssertThrowsError(try BackupSerializer.parseFullJson(broken), broken)
        }
        // A section of the wrong kind counts as missing
        XCTAssertNil(try BackupSerializer.parseFullJson(#"{"version":1,"lifeProfile":[]}"#).lifeProfile)
        XCTAssertEqual([AccountEntity](), try BackupSerializer.parseFullJson(#"{"version":1,"accounts":{}}"#).accounts)
    }
}

extension DoubleCountingTest {
    func test_transfer_survives_the_backup_and_old_backups_load() throws {
        let transfer = debit.copy { $0.type = TransactionType.TRANSFER; $0.transferAccountId = 3; $0.isTransferReviewed = true }
        let json = BackupSerializer.exportFullJson(FullBackupPayload(
            accounts: accounts, categories: [study], budgets: [], allocations: [], fixedItems: [], transactions: [transfer], rules: [],
            monthlySavings: [], savingsGoals: [], insuranceChecks: [], lifeProfile: nil))
        let restored = try BackupSerializer.parseFullJson(json).transactions.kSingle()
        XCTAssertEqual(TransactionType.TRANSFER, restored.type)
        XCTAssertEqual(3, restored.transferAccountId)
        XCTAssertTrue(restored.isTransferReviewed)

        let old = JSONObject(json), oldTx = old.getJSONArray("transactions").getJSONObject(0)
        oldTx.remove("transferAccountId")
        oldTx.remove("isTransferReviewed")
        let legacy = try BackupSerializer.parseFullJson(old.toString()).transactions.kSingle()
        XCTAssertNil(legacy.transferAccountId)
        XCTAssertFalse(legacy.isTransferReviewed)
    }
}

extension IouAndDeadlinesTest {
    /// Backup half of "migration 11 to 12 and backup roundtrip preserve iouShares and isCancelled"; iOS has no Room migration.
    func test_backup_roundtrip_preserves_iouShares_and_isCancelled() throws {
        let fixedCancelled = FixedItemEntity(id: 3, title: "Abo", amountCents: 999, isContract: true, startYearMonth: "2026-01", isCancelled: true)
        let expTx = TransactionEntity(id: 8, merchantName: "Kino", amountCents: 2_400, type: TransactionType.EXPENSE, yearMonth: "2026-11", dayOfMonth: 5, dateKey: 20261105, accountId: 1)
        let share = IouShareEntity(id: 2, expenseTransactionId: 8, personName: "Anna", amountCents: 1_200, isSettled: false, settledAt: 0, createdAt: 5000)
        let exported = BackupSerializer.exportFullJson(FullBackupPayload(
            accounts: [AccountEntity(id: 1, name: "Giro")], categories: [], budgets: [], allocations: [], fixedItems: [fixedCancelled],
            transactions: [expTx], rules: [], monthlySavings: [], savingsGoals: [], insuranceChecks: [], lifeProfile: nil, tariffAlerts: [], iouShares: [share]))
        let restored = try BackupSerializer.parseFullJson(exported)
        XCTAssertTrue(restored.fixedItems.kSingle().isCancelled)
        XCTAssertEqual([share], restored.iouShares)

        let legacyObj = JSONObject(exported)
        legacyObj.remove("iouShares")
        legacyObj.getJSONArray("fixedItems").getJSONObject(0).remove("isCancelled")
        let restoredLegacy = try BackupSerializer.parseFullJson(legacyObj.toString())
        XCTAssertFalse(restoredLegacy.fixedItems.kSingle().isCancelled)
        XCTAssertTrue(restoredLegacy.iouShares.isEmpty)
    }
}

extension AuditSuggestionsTest {
    func test_backup_of_a_newer_version_or_without_ids_is_refused() throws {
        let payload = try BackupSerializer.parseFullJson(#"{"version":1,"accounts":[{"id":1,"name":"Giro"}],"categories":[],"transactions":[]}"#)
        XCTAssertEqual("Giro", payload.accounts.kSingle().name)

        func refused(_ json: String) -> String {
            do { _ = try BackupSerializer.parseFullJson(json) } catch { return (error as? BackupFormatException)?.message ?? "other error" }
            return "not refused"
        }
        XCTAssertTrue(refused(#"{"version":99,"accounts":[]}"#).contains("neueren"))
        XCTAssertTrue(refused(#"{"accounts":[{"id":1,"name":"Giro"}]}"#).contains("kein FinTrack-Backup"))
        XCTAssertTrue(refused(#"{"version":1,"accounts":[{"name":"Giro"}]}"#).contains("ohne ID"))
    }
}

extension FinanceEngineUnitTest {
    /// iOS uses a Date for the picker instead of UTC milliseconds.
    func test_date_utils_utc_picker_millis_round_trips_calendar_dates_without_timezone_shift() {
        for (ym, day) in [("2026-01", 1), ("2024-02", 29), ("2026-03", 29), ("2026-10", 25), ("2026-12", 31)] {
            let out = DateUtils.yearMonthAndDay(ofPickerDate: DateUtils.pickerDate(ym, day))
            XCTAssertEqual(ym, out.yearMonth, "YearMonth mismatch for \(ym)-\(day)")
            XCTAssertEqual(day, out.day, "Day mismatch for \(ym)-\(day)")
        }
    }
}

extension AuditFixesDTest {
    func millisOf(year: Int, month: Int, day: Int) -> Int {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = DateUtils.berlinTimeZone
        return Int(c.date(from: DateComponents(year: year, month: month, day: day, hour: 12))!.timeIntervalSince1970) * 1000
    }
}
