package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.AccountEntity
import com.example.data.model.AccountType
import com.example.data.model.BudgetAllocationEntity
import com.example.data.model.BudgetEntity
import com.example.data.model.BudgetPeriod
import com.example.data.model.CategoryEntity
import com.example.data.model.FixedItemEntity
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.InsurancePriority
import com.example.data.model.InsuranceStatus
import com.example.data.model.IouShareEntity
import com.example.data.model.MerchantRuleEntity
import com.example.data.model.MonthSettingEntity
import com.example.data.model.MonthlySavingsEntity
import com.example.data.model.PlannerScenarioEntity
import com.example.data.model.SavingsGoalEntity
import com.example.data.model.TariffAlertEntity
import com.example.data.model.TransactionEntity
import com.example.data.model.UserLifeProfileEntity
import com.example.domain.CashDepositMatcher
import com.example.domain.DateUtils

@Database(
    entities = [
        AccountEntity::class,
        CategoryEntity::class,
        BudgetEntity::class,
        BudgetAllocationEntity::class,
        FixedItemEntity::class,
        TransactionEntity::class,
        MerchantRuleEntity::class,
        MonthlySavingsEntity::class,
        SavingsGoalEntity::class,
        InsuranceCheckEntity::class,
        UserLifeProfileEntity::class,
        TariffAlertEntity::class,
        IouShareEntity::class,
        MonthSettingEntity::class,
        PlannerScenarioEntity::class
    ],
    version = 18,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): FinanzKompassDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE categories ADD COLUMN budgetPeriod TEXT NOT NULL DEFAULT 'MONTHLY'"
                )
                db.execSQL(
                    "UPDATE categories SET budgetPeriod = 'ANNUAL' WHERE id IN (SELECT categoryId FROM budgets WHERE period = 'ANNUAL')"
                )
                db.execSQL(
                    "UPDATE categories SET budgetPeriod = 'ANNUAL' WHERE LOWER(name) IN ('urlaub', 'zinsen')"
                )
                db.execSQL(
                    "UPDATE transactions SET incomeAllocationScope = 'ANNUAL' WHERE type = 'INCOME' AND fixedItemId IS NULL AND categoryId IN (SELECT id FROM categories WHERE budgetPeriod = 'ANNUAL')"
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE transactions ADD COLUMN refundTargetYearMonth TEXT DEFAULT NULL"
                )
                db.execSQL(
                    "ALTER TABLE merchant_rules ADD COLUMN linkedFixedItemId INTEGER DEFAULT NULL"
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE categories ADD COLUMN sortOrder INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    """
                    UPDATE categories
                    SET sortOrder = (
                        SELECT COUNT(*)
                        FROM categories c2
                        WHERE c2.isIncome = categories.isIncome
                          AND (
                              LOWER(c2.name) < LOWER(categories.name)
                              OR (LOWER(c2.name) = LOWER(categories.name) AND c2.id < categories.id)
                          )
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE fixed_items ADD COLUMN startYearMonth TEXT NOT NULL DEFAULT ''"
                )
                // Existing Fixposten start with their earliest linked booking (real or auto), otherwise this month –
                // so browsing older months no longer creates retroactive placeholder bookings.
                db.execSQL(
                    """
                    UPDATE fixed_items
                    SET startYearMonth = COALESCE(
                        (SELECT MIN(t.yearMonth) FROM transactions t WHERE t.fixedItemId = fixed_items.id),
                        ?
                    )
                    """.trimIndent(),
                    arrayOf<Any>(DateUtils.currentYearMonth())
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transactions_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `merchantName` TEXT NOT NULL,
                        `rawPurpose` TEXT NOT NULL,
                        `amountCents` INTEGER NOT NULL,
                        `type` TEXT NOT NULL,
                        `yearMonth` TEXT NOT NULL,
                        `dayOfMonth` INTEGER NOT NULL,
                        `dateKey` INTEGER NOT NULL,
                        `accountId` INTEGER NOT NULL,
                        `categoryId` INTEGER,
                        `fixedItemId` INTEGER,
                        `allocationMode` TEXT NOT NULL,
                        `spreadStartYearMonth` TEXT NOT NULL,
                        `spreadMonthsCount` INTEGER NOT NULL,
                        `incomeAllocationScope` TEXT NOT NULL,
                        `externalHash` TEXT,
                        `linkedRefundTxId` INTEGER,
                        `refundTargetYearMonth` TEXT,
                        `isAutoGeneratedFixed` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `transactions_new` (
                        `id`, `merchantName`, `rawPurpose`, `amountCents`, `type`, `yearMonth`,
                        `dayOfMonth`, `dateKey`, `accountId`, `categoryId`, `fixedItemId`,
                        `allocationMode`, `spreadStartYearMonth`, `spreadMonthsCount`,
                        `incomeAllocationScope`, `externalHash`, `linkedRefundTxId`,
                        `refundTargetYearMonth`, `isAutoGeneratedFixed`, `createdAt`
                    )
                    SELECT
                        `id`, `merchantName`, `rawPurpose`, `amountCents`, `type`, `yearMonth`,
                        `dayOfMonth`, `dateKey`, `accountId`, `categoryId`, `fixedItemId`,
                        `allocationMode`, `spreadStartYearMonth`, `spreadMonthsCount`,
                        `incomeAllocationScope`, `externalHash`, `linkedRefundTxId`,
                        `refundTargetYearMonth`, `isAutoGeneratedFixed`, `createdAt`
                    FROM `transactions`
                    WHERE `type` != 'INTERNAL_TRANSFER'
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `transactions`")
                db.execSQL("ALTER TABLE `transactions_new` RENAME TO `transactions`")
                db.execSQL(
                    """
                    UPDATE `transactions`
                    SET `linkedRefundTxId` = NULL
                    WHERE `linkedRefundTxId` IS NOT NULL
                      AND `linkedRefundTxId` NOT IN (SELECT `id` FROM `transactions`)
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `merchant_rules_new` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `pattern` TEXT NOT NULL,
                        `displayNameOverride` TEXT NOT NULL,
                        `categoryId` INTEGER NOT NULL,
                        `linkedFixedItemId` INTEGER,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `merchant_rules_new` (
                        `id`, `pattern`, `displayNameOverride`, `categoryId`, `linkedFixedItemId`, `createdAt`
                    )
                    SELECT
                        `id`, `pattern`, `displayNameOverride`, `categoryId`, `linkedFixedItemId`, `createdAt`
                    FROM `merchant_rules`
                    WHERE `isInternalTransferRule` = 0
                    """.trimIndent()
                )
                db.execSQL("DROP TABLE `merchant_rules`")
                db.execSQL("ALTER TABLE `merchant_rules_new` RENAME TO `merchant_rules`")
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `transactions` ADD COLUMN `isHidden` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `transactions` ADD COLUMN `isCategoryManual` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `transferAccountId` INTEGER")
                db.execSQL(
                    "ALTER TABLE `transactions` ADD COLUMN `isTransferReviewed` INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `fixed_items` ADD COLUMN `tariffDetails` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `fixed_items` ADD COLUMN `switchDisadvantages` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `fixed_items` ADD COLUMN `bestTariffConfirmedAt` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `savingsGoalId` INTEGER")
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `fixed_items` ADD COLUMN `isCancelled` INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `iou_shares` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `expenseTransactionId` INTEGER NOT NULL,
                        `personName` TEXT NOT NULL,
                        `amountCents` INTEGER NOT NULL,
                        `isSettled` INTEGER NOT NULL,
                        `settledByTransactionId` INTEGER,
                        `settledAt` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iou_shares_expenseTransactionId` ON `iou_shares` (`expenseTransactionId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iou_shares_settledByTransactionId` ON `iou_shares` (`settledByTransactionId`)"
                )
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `balanceAnchorCents` INTEGER")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `balanceAnchorDateKey` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `balanceAnchorMillis` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `balanceAnchorSource` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `fixed_items` ADD COLUMN `cancellationNoticeMonths` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `splitParentTxId` INTEGER")
            }
        }

        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `transactions` ADD COLUMN `costOfIncomeTxId` INTEGER")
            }
        }

        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `fixed_items` ADD COLUMN `contractExtract` TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `month_settings` (`yearMonth` TEXT NOT NULL, `carryDeficit` INTEGER NOT NULL, PRIMARY KEY(`yearMonth`))")
                db.execSQL("CREATE TABLE IF NOT EXISTS `planner_scenarios` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `itemsJson` TEXT NOT NULL, `horizonMonths` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)")
            }
        }

        val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `fundingAccountId` INTEGER")
                db.execSQL("ALTER TABLE `accounts` ADD COLUMN `openFundingCents` INTEGER NOT NULL DEFAULT 0")
            }
        }

        val ALL_MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18
        )

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                // NOTE: deliberately NO fallbackToDestructiveMigration – a missing migration must never
                // silently wipe the user's financial data. Every schema change needs a Migration here.
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "finanzkompass.db"
                ).addMigrations(*ALL_MIGRATIONS)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        suspend fun seedDefaultsIfEmpty(dao: FinanzKompassDao) {
            // Runs on every app start: single defaults must not come back after the user deleted or renamed them
            // No bank accounts, budgets or goals are created: every user sets up their own (setup wizard on first
            // start). Only "Bargeld" and neutral templates follow.
            val existingCategories = dao.getCategoriesOnce()
            if (existingCategories.isEmpty()) {
                // Only in an empty database: a deleted cash account must not come back, a restored backup gets none
                if (dao.getAccountsOnce().isEmpty() && dao.getAllTransactionsOnce().isEmpty()) {
                    dao.upsertAccount(CashDepositMatcher.newDefaultCashAccount())
                }
                val defaultCategories = listOf(
                    CategoryEntity(name = "Lebensmittel", iconKey = "shopping_cart", colorHex = "#10B981", isIncome = false, isDefault = true, sortOrder = 0),
                    CategoryEntity(name = "Wohnen", iconKey = "home", colorHex = "#857AF5", isIncome = false, isDefault = true, sortOrder = 1),
                    CategoryEntity(name = "Shopping", iconKey = "shopping_bag", colorHex = "#EC4899", isIncome = false, isDefault = true, sortOrder = 2),
                    CategoryEntity(name = "Essen & Trinken", iconKey = "restaurant", colorHex = "#F59E0B", isIncome = false, isDefault = true, sortOrder = 3),
                    CategoryEntity(name = "Mobilität", iconKey = "directions_car", colorHex = "#3B82F6", isIncome = false, isDefault = true, sortOrder = 4),
                    CategoryEntity(name = "Versicherungen", iconKey = "shield", colorHex = "#6366F1", isIncome = false, isDefault = true, sortOrder = 5),
                    CategoryEntity(name = "Internet & Mobilfunk", iconKey = "wifi", colorHex = "#06B6D4", isIncome = false, isDefault = true, sortOrder = 6),
                    CategoryEntity(name = "Abos & Streaming", iconKey = "subscriptions", colorHex = "#A855F7", isIncome = false, isDefault = true, sortOrder = 7),
                    CategoryEntity(name = "Elektronik", iconKey = "devices", colorHex = "#0EA5E9", isIncome = false, isDefault = true, sortOrder = 8),
                    CategoryEntity(name = "Urlaub", iconKey = "flight", colorHex = "#14B8A6", isIncome = false, isDefault = true, budgetPeriod = BudgetPeriod.ANNUAL, sortOrder = 9),
                    CategoryEntity(name = "Freizeit & Sport", iconKey = "fitness_center", colorHex = "#F97316", isIncome = false, isDefault = true, sortOrder = 10),
                    CategoryEntity(name = "Drogerie", iconKey = "spa", colorHex = "#84CC16", isIncome = false, isDefault = true, sortOrder = 11),
                    CategoryEntity(name = "Gesundheit", iconKey = "local_hospital", colorHex = "#EF4444", isIncome = false, isDefault = true, sortOrder = 12),
                    CategoryEntity(name = "Sonstiges", iconKey = "category", colorHex = "#64748B", isIncome = false, isDefault = true, sortOrder = 13),
                    CategoryEntity(name = "Einkommen", iconKey = "payments", colorHex = "#059669", isIncome = true, isDefault = true, sortOrder = 0),
                    CategoryEntity(name = "Zinsen", iconKey = "trending_up", colorHex = "#10B981", isIncome = true, isDefault = true, budgetPeriod = BudgetPeriod.ANNUAL, sortOrder = 1),
                    CategoryEntity(name = "Förderung & Stipendium", iconKey = "school", colorHex = "#00A89D", isIncome = true, isDefault = true, sortOrder = 2),
                    CategoryEntity(name = "Nebeneinkommen", iconKey = "work", colorHex = "#34D3C5", isIncome = true, isDefault = true, sortOrder = 3)
                )
                defaultCategories.forEach { dao.upsertCategory(it) }
            }

            if (dao.getInsuranceChecksOnce().isEmpty()) {
                val defaultInsurances = listOf(
                    InsuranceCheckEntity(
                        insuranceType = "Privathaftpflicht",
                        description = "Schützt vor hohen Schadensersatzforderungen im Alltag.",
                        recommendedPriority = InsurancePriority.ESSENTIAL,
                        status = InsuranceStatus.UNCHECKED
                    ),
                    InsuranceCheckEntity(
                        insuranceType = "Krankenversicherung",
                        description = "Gesetzliche oder private Absicherung – Zusatzbeitrag prüfen.",
                        recommendedPriority = InsurancePriority.ESSENTIAL,
                        status = InsuranceStatus.UNCHECKED
                    ),
                    InsuranceCheckEntity(
                        insuranceType = "Berufsunfähigkeit",
                        description = "Sichert dein Einkommen bei längerer Krankheit ab.",
                        recommendedPriority = InsurancePriority.RECOMMENDED,
                        status = InsuranceStatus.UNCHECKED
                    ),
                    InsuranceCheckEntity(
                        insuranceType = "Hausratversicherung",
                        description = "Schützt Möbel & Elektronik in deiner Wohnung.",
                        recommendedPriority = InsurancePriority.RECOMMENDED,
                        status = InsuranceStatus.UNCHECKED
                    ),
                    InsuranceCheckEntity(
                        insuranceType = "KFZ-Versicherung",
                        description = "Pflicht bei eigenem Auto – jährlicher Tarifvergleich lohnt sich.",
                        recommendedPriority = InsurancePriority.OPTIONAL,
                        status = InsuranceStatus.UNCHECKED
                    ),
                    InsuranceCheckEntity(
                        insuranceType = "Auslandsreisekrankenversicherung",
                        description = "Günstiger Schutz für Urlaube außerhalb Deutschlands.",
                        recommendedPriority = InsurancePriority.RECOMMENDED,
                        status = InsuranceStatus.UNCHECKED
                    )
                )
                defaultInsurances.forEach { dao.upsertInsuranceCheck(it) }
            }

            if (dao.getLifeProfileOnce() == null) {
                dao.upsertLifeProfile(UserLifeProfileEntity(id = 1))
            }
        }
    }
}
