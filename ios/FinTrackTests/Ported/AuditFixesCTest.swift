import XCTest
@testable import FinTrack

/// Ported 1:1 from app/src/test/java/com/example/AuditFixesCTest.kt - expected values are the Kotlin ones.
final class AuditFixesCTest: XCTestCase {

    lazy var giro = AccountEntity(id: 1, name: "Girokonto", accountType: AccountType.CHECKING)

    lazy var tr = AccountEntity(id: 2, name: "Trade Republic", accountType: AccountType.SAVINGS_DEPOT)

    lazy var paypal = AccountEntity(id: 3, name: "PayPal", accountType: AccountType.WALLET)

    func parse(csv: String, account: AccountEntity? = nil, existing: [TransactionEntity] = [], hashes: Set<String>? = nil, categories: [CategoryEntity] = [], rules: [MerchantRuleEntity] = []) -> CsvParseResult {
        let account = account ?? giro
        let hashes = hashes ?? existing.compactMap { it in it.externalHash }.kToSet()
        return CsvBankImporter.parseCsv(
        csvContent: csv.trimIndent(),
        targetAccount: account,
        allAccounts: [account],
        categories: categories,
        rules: rules,
        existingTransactions: existing,
        existingHashes: hashes
    )
    }

    func tx(id: Int, dateKey: Int, cents: Int, merchant: String, account: AccountEntity? = nil, type: String = TransactionType.EXPENSE, purpose: String? = nil, hash: String?? = nil, categoryId: Int? = nil) -> TransactionEntity {
        let account = account ?? giro
        let purpose = purpose ?? merchant
        let hash = hash ?? "h\(id)"
        return TransactionEntity(
        id: id,
        merchantName: merchant,
        rawPurpose: purpose,
        amountCents: cents,
        type: type,
        yearMonth: DateUtils.formatYearMonthKey(dateKey / 10000, dateKey / 100 % 100),
        dayOfMonth: dateKey % 100,
        dateKey: dateKey,
        accountId: account.id,
        categoryId: categoryId,
        externalHash: hash,
        createdAt: 1_000 * id
    )
    }

    // --- H1: reference columns that are no transaction id ---
    lazy var dkbHeader =
        "Buchungsdatum;Wertstellung;Status;Zahlungspflichtige*r;Zahlungsempfänger*in;Verwendungszweck;Umsatztyp;IBAN;Betrag (€);Gläubiger-ID;Mandatsreferenz;Kundenreferenz"

    func dkbRow(date: String, month: String, end: String = "") -> String {
        "\(date);\(date);Gebucht;Ich;Muster Versicherung AG;Beitrag \(month);Lastschrift;DE89370400440532013000;-45,00;DE98ZZZ09999999999;M-12345;\(end)"
    }

    func test_monthly_debits_with_the_same_mandate_reference_are_no_duplicates() throws {
        let first = parse(csv: [dkbHeader, dkbRow(date: "02.11.26", month: "11/26"), dkbRow(date: "02.12.26", month: "12/26", end: "NOTPROVIDED")].joinToString("\n"))
        XCTAssertEqual(2, first.items.count)
        XCTAssertTrue(first.items.none { it in it.isDuplicate })
        XCTAssertNotEqual(first.items[0].externalHash, first.items[1].externalHash)

        let again = parse(
            csv: [dkbHeader, dkbRow(date: "02.11.26", month: "11/26"), dkbRow(date: "02.12.26", month: "12/26", end: "NOTPROVIDED")].joinToString("\n"),
            hashes: first.items.map { it in it.externalHash }.kToSet()
        )
        XCTAssertTrue( again.items.allSatisfy { it in it.isDuplicate }, "A re-import is still recognised")

        let nextMonth = parse(csv: [dkbHeader, dkbRow(date: "02.01.27", month: "01/27")].joinToString("\n"), hashes: first.items.map { it in it.externalHash }.kToSet())
        XCTAssertFalse(nextMonth.items.kSingle().isDuplicate)
    }

    // --- H2: PayPal rows in a foreign currency ---
    func test_paypal_purchase_in_usd_is_imported_with_the_euro_amount_of_its_conversion() throws {
        let header = "Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Transaktionscode;Zugehöriger Transaktionscode"
        let usd = "05.12.2026;18:00:00;Shop US;Allgemeine Zahlung;Abgeschlossen;USD;-10,00;T4;"
        let result = parse(
            csv: [
                header,
                usd,
                "05.12.2026;18:00:00;;Allgemeine Währungsumrechnung;Abgeschlossen;USD;10,00;T5;T4",
                "05.12.2026;18:00:00;;Allgemeine Währungsumrechnung;Abgeschlossen;EUR;-9,23;T6;T4"
            ].joinToString("\n"),
            account: paypal
        )
        let item = result.items.kSingle()
        XCTAssertEqual(923, item.amountCents)
        XCTAssertEqual(TransactionType.EXPENSE, item.type)
        XCTAssertEqual("Shop US", item.merchantName)

        let withoutConversion = parse(csv: [header, usd].joinToString("\n"), account: paypal)
        XCTAssertTrue( withoutConversion.items.isEmpty, "No euro left the account, so no booking")
    }

    // --- M2: live bookings are only matched from one day before to four days after the push ---
    func test_commit_check_does_not_match_a_bank_row_from_days_before_the_push() throws {
        let live = tx(id: 1, dateKey: 20261210, cents: 320, merchant: "Bäckerei X", hash: "tr_notif_a")
        func match(dateKey: Int) -> TransactionEntity? { CsvDuplicateDetection.findMatchingExistingDuplicate(
            existingTransactions: [live],
            consumedExistingIds: [],
            accountId: giro.id,
            dateKey: dateKey,
            amountCents: 320,
            signedCents: -320,
            candidateMerchant: "Bäckerei X",
            candidatePurpose: "Bäckerei X",
            candidateType: TransactionType.EXPENSE
        )
    }
        XCTAssertNil( match(dateKey: 20261207), "Three days before the push is another purchase")
        XCTAssertEqual(live, match(dateKey: 20261209))
        XCTAssertEqual(live, match(dateKey: 20261211))
    }

    // --- M5: brand names only as whole words ---
    func test_category_guess_needs_whole_brand_words() throws {
        XCTAssertNil(MerchantNameExtractor.guessCategoryName("Thomas Huber", "Geburtstag"))
        XCTAssertNil(MerchantNameExtractor.guessCategoryName("Gruber Elektro", ""))
        XCTAssertNil(MerchantNameExtractor.guessCategoryName("Ergotherapie Praxis", ""))
        XCTAssertNil(MerchantNameExtractor.guessCategoryName("Klimabeitrag", "CO2 Ausgleich"))

        XCTAssertEqual("Mobilität", MerchantNameExtractor.guessCategoryName("Uber", ""))
        XCTAssertEqual("Lebensmittel", MerchantNameExtractor.guessCategoryName("REWE Markt", ""))
        XCTAssertEqual("Essen & Trinken", MerchantNameExtractor.guessCategoryName("Stadtbäckerei Muster", ""))
        XCTAssertEqual("Einkommen", MerchantNameExtractor.guessCategoryName("Arbeitgeber", "LOHN/GEHALT 11/26"))
        XCTAssertEqual("Internet & Mobilfunk", MerchantNameExtractor.guessCategoryName("O2 Germany", ""))
    }

    // --- M6: PayPal sender heuristic is only a fallback ---
    func test_paypal_sender_heuristic_keeps_rule_categories_and_ignores_rows_without_a_name() throws {
        let categories = [CategoryEntity(id: 1, name: "Wohnen"), CategoryEntity(id: 2, name: "Freizeit & Sport")]
        let header = "Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Transaktionscode"
        let withName = parse(
            csv: #"""

                    \#(header)
                    01.11.2026;10:00:00;Max Mustermann;Zahlung erhalten;Abgeschlossen;EUR;300,00;P1
                    01.12.2026;10:00:00;Max Mustermann;Zahlung erhalten;Abgeschlossen;EUR;300,00;P2

        """#,
            account: paypal,
            categories: categories,
            rules: [MerchantRuleEntity(id: 1, pattern: "Max Mustermann", displayNameOverride: "Max Mustermann", categoryId: 1)]
        )
        XCTAssertEqual([1, 1], withName.items.map { it in it.categoryId })

        let withoutName = parse(
            csv: #"""

                    \#(header)
                    01.11.2026;10:00:00;;Zahlung erhalten;Abgeschlossen;EUR;300,00;P3
                    01.12.2026;10:00:00;;Zahlung erhalten;Abgeschlossen;EUR;300,00;P4

        """#,
            account: paypal,
            categories: categories
        )
        XCTAssertEqual([nil, nil], withoutName.items.map { it in it.categoryId })
    }

    // --- M7: rules rename only when the merchant matches; editing keeps the learned display name ---
    func test_rule_found_only_in_the_purpose_sets_the_category_but_keeps_the_merchant_name() throws {
        let rent = tx(id: 1, dateKey: 20261201, cents: 80_000, merchant: "Hausverwaltung Müller", purpose: "Hausverwaltung Müller · Miete Dezember")
        let rule = MerchantRuleEntity(id: 1, pattern: "Miete", displayNameOverride: "Miete", categoryId: 5)
        let updated = CsvPreviewEditing.applyMerchantRuleToTransaction(rent, rule, [:], [:])
        XCTAssertEqual("Hausverwaltung Müller", updated.merchantName)
        XCTAssertEqual(5, updated.categoryId)

        let spotify = tx(id: 2, dateKey: 20261201, cents: 999, merchant: "Spotify AB")
        let spotifyRule = MerchantRuleEntity(id: 2, pattern: "Spotify", displayNameOverride: "Spotify", categoryId: 6)
        XCTAssertEqual("Spotify", CsvPreviewEditing.applyMerchantRuleToTransaction(spotify, spotifyRule, [:], [:]).merchantName)
    }

    func test_editing_a_rule_keeps_a_display_name_that_differs_from_the_pattern() throws {
        let learned = MerchantRuleEntity(id: 1, pattern: "spotify ab", displayNameOverride: "Spotify", categoryId: 6)
        XCTAssertEqual("Spotify", CsvMerchantRuleMatching.ruleDisplayNameOnSave(learned, "spotify ab"))
        XCTAssertEqual("Spotify", CsvMerchantRuleMatching.ruleDisplayNameOnSave(learned, "spotify"))
        XCTAssertEqual("Netflix", CsvMerchantRuleMatching.ruleDisplayNameOnSave(learned, "Netflix"))
        XCTAssertEqual("REWE", CsvMerchantRuleMatching.ruleDisplayNameOnSave(nil, " REWE "))
        let plain = MerchantRuleEntity(id: 2, pattern: "Rewe", displayNameOverride: "Rewe", categoryId: 1)
        XCTAssertEqual("REWE Markt", CsvMerchantRuleMatching.ruleDisplayNameOnSave(plain, "REWE Markt"))
    }

    // --- M9: one date order per file ---
    func test_us_dates_are_read_month_first_for_the_whole_file() throws {
        let us = parse(
            csv: #"""

                    Date,Description,Amount
                    11/24/2026,Shop A,-1.00
                    11/03/2026,Shop B,-2.00

        """#
        )
        XCTAssertEqual(["2026-11", "2026-11"], us.items.map { it in it.yearMonth })
        XCTAssertEqual([24, 3], us.items.map { it in it.dayOfMonth })

        let german = parse(
            csv: #"""

                    Date,Description,Amount
                    03/11/2026,Shop C,-1.00

        """#
        )
        XCTAssertEqual("2026-11", german.items.kSingle().yearMonth)
        XCTAssertEqual(3, german.items.kSingle().dayOfMonth)
    }

    // --- N1: a refund belongs to an earlier purchase ---
    func test_amazon_refund_links_the_latest_purchase_before_it() throws {
        let march = tx(id: 1, dateKey: 20260310, cents: 5_000, merchant: "Amazon")
        let november = tx(id: 2, dateKey: 20261120, cents: 5_000, merchant: "Amazon")
        let result = parse(
            csv: #"""

                    Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                    15.03.2026;15.03.2026;Gutschrift;AMAZON EU S.A R.L.;20,00

        """#,
            existing: [march, november]
        )
        XCTAssertEqual(1, result.items.kSingle().linkedRefundTxId)
    }

    // --- N2: salary from Amazon as employer ---
    func test_salary_from_amazon_stays_income() throws {
        let item = parse(
            csv: #"""

                    Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                    27.11.2026;27.11.2026;Gutschrift;AMAZON DEUTSCHLAND SERVICES GMBH Gehalt 11/26;2.500,00

        """#
        ).items.kSingle()
        XCTAssertEqual(TransactionType.INCOME, item.type)
        XCTAssertFalse(item.isRefundDetected)
        XCTAssertTrue(MerchantNameExtractor.isAutoRefundMerchant("Amazon", "Erstattung Bestellung 123"))
    }

    // --- N3: PayPal net amount ---
    func test_paypal_sale_with_a_fee_is_imported_with_the_net_amount() throws {
        let item = parse(
            csv: #"""

                    Datum;Uhrzeit;Name;Typ;Status;Währung;Brutto;Gebühr;Netto;Transaktionscode
                    05.12.2026;12:00:00;Käufer;Zahlung erhalten;Abgeschlossen;EUR;100,00;-2,49;97,51;S1

        """#,
            account: paypal
        ).items.kSingle()
        XCTAssertEqual(9_751, item.amountCents)
    }

    // --- N4: DD-MM-YYYY ---
    func test_day_month_year_with_dashes_is_a_date() throws {
        XCTAssertEqual(("2026-11", 3), DateUtils.parseDateStringToYearMonthAndDay("03-11-2026"))
        XCTAssertEqual(("2026-11", 3), DateUtils.parseDateStringToYearMonthAndDay("2026-11-03"))
    }

    // --- N5: a single quote inside an unquoted field ---
    func test_quote_inside_a_field_does_not_swallow_the_following_rows() throws {
        let result = parse(
            csv: #"""

                    Buchungstag;Wertstellung;Umsatzart;Buchungstext;Betrag
                    05.12.2026;05.12.2026;Lastschrift;Gasthof "Hirsch;-25,00
                    06.12.2026;06.12.2026;Lastschrift;REWE;-3,10

        """#
        )
        XCTAssertEqual([2_500, 310], result.items.map { it in it.amountCents })
        XCTAssertTrue(result.items.kFirst().rawPurpose.kContains("Gasthof \"Hirsch"))

        let quoted = parse(
            csv: #"""

                    "Buchungstag";"Wertstellung";"Umsatzart";"Buchungstext";"Betrag"
                    "05.12.2026";"05.12.2026";"Lastschrift";"Gasthof ""Hirsch""; Zeile";"-25,00"

        """#
        )
        XCTAssertEqual(2_500, quoted.items.kSingle().amountCents)
        XCTAssertTrue(quoted.items.kSingle().rawPurpose.kContains("Gasthof \"Hirsch\"; Zeile"))
    }

    // --- N6: amount formats ---
    func test_typographic_minus_and_brackets_are_negative_amounts() throws {
        XCTAssertEqual(-1_234, CurrencyUtils.parseEuroInputToCents("−12,34"))
        XCTAssertEqual(-1_234, CurrencyUtils.parseEuroInputToCents("(12,34)"))
        XCTAssertEqual(-1_234, CurrencyUtils.parseEuroInputToCents("(12,34 €)"))
    }

    // --- N9: live booking without a text match goes to the row that names it ---
    lazy var trCsvHeader =
        "\"datetime\",\"date\",\"account_type\",\"category\",\"type\",\"asset_class\",\"name\",\"symbol\",\"shares\",\"price\",\"amount\",\"fee\",\"tax\",\"currency\",\"original_amount\",\"original_currency\",\"fx_rate\",\"description\",\"transaction_id\",\"counterparty_name\",\"counterparty_iban\",\"payment_reference\",\"mcc_code\""

    func trCardRow(date: String, time: String, amount: String, name: String, id: String) -> String {
        "\"\(date)T\(time).000000Z\",\"\(date)\",\"DEFAULT\",\"CASH\",\"CARD_TRANSACTION\",\"\",\"\(name)\",\"\",\"\",\"\",\"\(amount)\",\"\",\"\",\"EUR\",\"\",\"\",\"\",\"\",\"\(id)\",\"\",\"\",\"\",\"5814\""
    }

    func test_a_row_without_common_shop_words_does_not_take_the_push_of_a_later_row() throws {
        let live = tx(id: 1, dateKey: 20261207, cents: 1_299, merchant: "REWE", account: tr, purpose: "REWE · 12,99 € bei REWE ausgegeben · card_transaction", hash: "tr_notif_live1")
        let result = parse(
            csv: [
                trCsvHeader,
                trCardRow(date: "2026-12-08", time: "09:00:00", amount: "-12.990000", name: "Netflix", id: "n1"),
                trCardRow(date: "2026-12-08", time: "10:00:00", amount: "-12.990000", name: "REWE Markt", id: "r1")
            ].joinToString("\n"),
            account: tr,
            existing: [live]
        )
        let netflix = result.items.kSingle { it in it.merchantName.kContains("Netflix") }
        let rewe = result.items.kSingle { it in it.merchantName.kContainsIC("REWE") }
        XCTAssertFalse(netflix.isDuplicate)
        XCTAssertEqual(1, rewe.upgradesLiveTxId)

        // Unchanged: a single waiting push with another shop name is still confirmed
        let single = parse(
            csv: [trCsvHeader, trCardRow(date: "2026-12-08", time: "09:00:00", amount: "-12.990000", name: "Netflix", id: "n1")].joinToString("\n"),
            account: tr,
            existing: [live]
        )
        XCTAssertEqual(1, single.items.kSingle().upgradesLiveTxId)
    }

    // --- N10: transfers get no category ---
    func test_rules_do_not_give_transfers_a_category() throws {
        let transfer = tx(id: 1, dateKey: 20261201, cents: 5_000, merchant: "PayPal", type: TransactionType.TRANSFER)
        let rule = MerchantRuleEntity(id: 1, pattern: "PayPal", displayNameOverride: "PayPal", categoryId: 5)
        XCTAssertNil(CsvPreviewEditing.applyMerchantRuleToTransaction(transfer, rule, [:], [:]).categoryId)
    }

    // --- N11: patterns of one character are never applied ---
    func test_rule_pattern_needs_two_characters() throws {
        XCTAssertFalse(CsvMerchantRuleMatching.isValidRulePattern("A"))
        XCTAssertFalse(CsvMerchantRuleMatching.isValidRulePattern(" A "))
        XCTAssertTrue(CsvMerchantRuleMatching.isValidRulePattern(" AB "))
    }
}
