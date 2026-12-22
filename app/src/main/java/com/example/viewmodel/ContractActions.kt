package com.example.viewmodel

import com.example.ai.AiLifeQuestion
import com.example.ai.UploadedContractAnalysis
import com.example.data.model.FixedItemEntity
import com.example.data.model.FixedItemType
import com.example.data.model.InsuranceCheckEntity
import com.example.data.model.InsuranceStatus
import com.example.data.model.TariffAlertEntity
import com.example.data.model.UserLifeProfileEntity
import com.example.domain.CashDepositMatcher
import com.example.domain.CsvFixedItemMatching
import com.example.domain.CurrencyUtils
import com.example.domain.DateUtils
import com.example.domain.IndividualTariff
import com.example.system.NotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlinx.coroutines.flow.StateFlow

/**
 * This Fixposten with the data of its contract document, to be checked by the user before saving. Title, day, category,
 * account and start stay; what the document doesn't mention keeps its stored value.
 */
internal fun FixedItemEntity.withContractData(analysis: UploadedContractAnalysis): FixedItemEntity = copy(
    amountCents = if (analysis.amountCents > 0L) analysis.amountCents else amountCents,
    interval = if (analysis.amountCents > 0L) analysis.interval else interval,
    isContract = true,
    providerName = analysis.providerName.trim().ifBlank { providerName },
    cancellationNoticeMonths = when {
        analysis.cancellationNoticeMonths > 0 -> analysis.cancellationNoticeMonths
        analysis.cancellationNoticeDays >= 0 -> 0
        else -> cancellationNoticeMonths
    },
    cancellationNoticeDays = if (analysis.cancellationNoticeMonths <= 0 && analysis.cancellationNoticeDays >= 0) {
        analysis.cancellationNoticeDays
    } else {
        cancellationNoticeDays
    },
    contractEndDate = analysis.contractEndDate.trim().ifBlank { contractEndDate },
    tariffDetails = IndividualTariff.mergeDetails(tariffDetails, analysis.individualDetails),
    switchDisadvantages = IndividualTariff.mergeDetails(switchDisadvantages, analysis.switchDisadvantages),
    contractExtract = analysis.contractExtract.ifBlank { contractExtract }
)

/**
 * Insurance checks, life profile and tariff alerts, the AI contract upload and the contract / insurance check
 * of [FinanzKompassViewModel].
 */
class ContractActions(
    private val core: ViewModelCore,
    private val transactionHelpers: TransactionHelpers,
    private val fixedItemActions: FixedItemActions,
    private val uiState: StateFlow<FinanzKompassUiState>
) {
    private val repository = core.repository
    private val preferences = core.preferences
    private val aiService = core.aiService

    private var contractCheckJob: Job? = null

    fun linkInsuranceToFixedItem(insurance: InsuranceCheckEntity, fixedItemId: Long) {
        core.launchIo {
            val prev = insurance
            repository.upsertInsuranceCheck(
                insurance.copy(
                    linkedFixedItemId = fixedItemId,
                    status = InsuranceStatus.COVERED
                )
            )
            core.pushUndo("„${insurance.insuranceType}“ mit Fixposten gekoppelt") {
                repository.upsertInsuranceCheck(prev)
            }
        }
    }

    fun adoptInsuranceAsFixedItem(insurance: InsuranceCheckEntity, amountCents: Long, interval: String, provider: String) {
        core.launchIo {
            val insCategory = repository.getCategoriesOnce().firstOrNull { it.name.contains("Versicherung", true) }
            val defaultAcc = CashDepositMatcher.firstNonCashAccount(repository.getAccountsOnce())
            val fixed = FixedItemEntity(
                title = insurance.insuranceType,
                type = FixedItemType.EXPENSE,
                amountCents = amountCents.coerceAtLeast(100L),
                interval = interval,
                dayOfMonth = 1,
                categoryId = insCategory?.id,
                accountId = defaultAcc?.id,
                isContract = true,
                providerName = provider.trim(),
                startYearMonth = DateUtils.currentYearMonth()
            )
            val fixedId = repository.upsertFixedItem(fixed)
            val prev = insurance
            repository.upsertInsuranceCheck(
                insurance.copy(
                    linkedFixedItemId = fixedId,
                    status = InsuranceStatus.COVERED
                )
            )
            val newlyLinked = fixedItemActions.linkExistingBookings(fixed.copy(id = fixedId))
            repository.ensureAutoFixedTransactionsForMonth(uiState.value.selectedYearMonth)
            core.pushUndo("„${insurance.insuranceType}“ als Fixposten übernommen${fixedItemActions.linkedSuffix(newlyLinked.size)}") {
                repository.upsertInsuranceCheck(prev)
                newlyLinked.forEach { repository.upsertTransaction(it) }
                repository.deleteFixedItemWithAutoPlaceholders(fixed.copy(id = fixedId))
            }
        }
    }

    fun updateInsuranceStatus(insurance: InsuranceCheckEntity, newStatus: String) {
        core.launchIo {
            val prev = insurance
            repository.upsertInsuranceCheck(insurance.copy(status = newStatus))
            core.pushUndo("Status für „${insurance.insuranceType}“ geändert") {
                repository.upsertInsuranceCheck(prev)
            }
        }
    }

    fun saveLifeProfile(profile: UserLifeProfileEntity) {
        core.launchIo {
            repository.upsertLifeProfile(profile.copy(id = 1))
            core.emitMessage("Lebenssituations-Profil gespeichert")
        }
    }

    fun dismissTariffAlert(alertId: Long) {
        core.launchIo {
            repository.dismissTariffAlert(alertId)
        }
    }

    // --- Contract Upload & Tariff / Life-Situation Insurance Check ---

    fun analyzeUploadedContract(fileBytes: ByteArray, mimeType: String, fileName: String, targetFixedItemId: Long?) {
        core.scope.launch {
            core.aiState.value = core.aiState.value.copy(
                isAnalyzingContract = true,
                contractUploadError = null,
                uploadedContractAnalysis = null,
                contractUploadTargetId = targetFixedItemId
            )
            // The screen with the Fixposten shows no progress of its own
            if (targetFixedItemId != null) core.emitMessage("Vertrag wird gelesen, das kann ein paar Minuten dauern.")
            val categories = withContext(Dispatchers.IO) { repository.getCategoriesOnce() }
            val profile = withContext(Dispatchers.IO) { repository.getLifeProfileOnce() }
            val result = withContext(Dispatchers.IO) {
                aiService.analyzeUploadedContract(
                    fileBytes = fileBytes,
                    mimeType = mimeType,
                    fileName = fileName,
                    availableCategories = categories.filter { !it.isIncome }.map { it.name },
                    lifeProfile = profile
                )
            }
            result.onSuccess { analysis ->
                core.aiState.value = core.aiState.value.copy(
                    isAnalyzingContract = false,
                    uploadedContractAnalysis = analysis
                )
            }.onFailure { err ->
                core.aiState.value = core.aiState.value.copy(
                    isAnalyzingContract = false,
                    contractUploadError = err.localizedMessage ?: "Vertrag konnte nicht ausgewertet werden."
                )
                core.emitMessage(err.localizedMessage ?: "Vertrag konnte nicht ausgewertet werden.")
            }
        }
    }

    fun clearUploadedContractAnalysis() {
        core.aiState.value = core.aiState.value.copy(
            uploadedContractAnalysis = null,
            contractUploadError = null,
            contractUploadTargetId = null
        )
    }

    fun saveUploadedContractAsFixedItem(
        analysis: UploadedContractAnalysis,
        title: String,
        type: String,
        amountCents: Long,
        interval: String,
        dayOfMonth: Int,
        categoryId: Long?,
        accountId: Long?,
        isContract: Boolean,
        providerName: String,
        cancellationNoticeDays: Int,
        cancellationNoticeMonths: Int,
        contractEndDate: String,
        startYearMonthInput: String,
        tariffDetails: String,
        switchDisadvantages: String,
        isBestTariff: Boolean,
        contractExtract: String
    ) {
        core.launchIo {
            val entity = FixedItemEntity(
                startYearMonth = if (startYearMonthInput.isBlank()) "" else {
                    DateUtils.parseFlexibleYearMonth(startYearMonthInput) ?: DateUtils.currentYearMonth()
                },
                title = title.trim(),
                type = type,
                amountCents = amountCents.coerceAtLeast(1L),
                interval = interval,
                dayOfMonth = dayOfMonth.coerceIn(1, 31),
                categoryId = categoryId,
                accountId = accountId,
                isContract = isContract,
                providerName = providerName.trim(),
                cancellationNoticeDays = cancellationNoticeDays.coerceAtLeast(0),
                cancellationNoticeMonths = cancellationNoticeMonths.coerceIn(0, 36),
                contractEndDate = contractEndDate.trim(),
                isCancelled = false,
                isActive = true,
                tariffDetails = tariffDetails.trim(),
                switchDisadvantages = switchDisadvantages.trim(),
                bestTariffConfirmedAt = if (isBestTariff) System.currentTimeMillis() else 0L,
                contractExtract = contractExtract.trim()
            )
            // The same contract again (e.g. to add its individual data) must not become a second Fixposten
            val sameContract = repository.getFixedItemsOnce().firstOrNull {
                it.isActive && it.isContract && it.type == entity.type && entity.providerName.isNotBlank() &&
                    it.providerName.equals(entity.providerName, ignoreCase = true) &&
                    IndividualTariff.kindOf(it) == IndividualTariff.kindOf(entity) &&
                    it.interval == entity.interval && CsvFixedItemMatching.isPlausibleFixedAmount(it, entity.amountCents)
            }
            if (sameContract != null) {
                updateContractFromUpload(sameContract, entity)
                return@launchIo
            }
            val savedId = repository.upsertFixedItem(entity)
            val newlyLinked = fixedItemActions.linkExistingBookings(entity.copy(id = savedId))
            repository.ensureAutoFixedTransactionsForMonth(uiState.value.selectedYearMonth)

            val now = System.currentTimeMillis()
            // The document itself is no comparison with other individual offers: only simple tariffs get a hint
            val mayHintCheaper = analysis.hasCheaperOption && analysis.estimatedMonthlySavingsCents > 0L && !isBestTariff &&
                !IndividualTariff.kindOf(entity).needsDetails && !IndividualTariff.hasNonTransferableBenefits(entity)
            var insuranceSnapshotForUndo: InsuranceCheckEntity? = null
            var createdAlertIdForUndo: Long? = null
            // If uploaded document was an insurance contract, automatically link & update InsuranceCheck!
            if (analysis.isInsurance) {
                val insList = repository.getInsuranceChecksOnce()
                val matchedIns = insList.firstOrNull { ins ->
                    (analysis.insuranceType.isNotBlank() &&
                        (ins.insuranceType.contains(analysis.insuranceType, ignoreCase = true) ||
                            analysis.insuranceType.contains(ins.insuranceType, ignoreCase = true))) ||
                        title.contains(ins.insuranceType, ignoreCase = true)
                }
                if (matchedIns != null) {
                    insuranceSnapshotForUndo = matchedIns
                    repository.upsertInsuranceCheck(
                        matchedIns.copy(
                            linkedFixedItemId = savedId,
                            status = InsuranceStatus.COVERED,
                            aiAssessment = if (mayHintCheaper) analysis.assessmentSummary else "",
                            aiSavingsHintCents = if (mayHintCheaper) analysis.estimatedMonthlySavingsCents else 0L,
                            lastCheckedAt = now
                        )
                    )
                }
            }

            if (mayHintCheaper) {
                createdAlertIdForUndo = repository.upsertTariffAlert(
                    TariffAlertEntity(
                        fixedItemId = savedId,
                        title = "Günstigerer Tarif: ${entity.title}",
                        // Reading the document involves no online search
                        summary = "${analysis.assessmentSummary.trim()} ${IndividualTariff.ESTIMATED_PRICE_NOTE}".trim(),
                        estimatedMonthlySavingsCents = analysis.estimatedMonthlySavingsCents,
                        createdAt = now
                    )
                )
            }

            preferences.setLastInsuranceCheckMillis(now)
            clearUploadedContractAnalysis()
            core.pushUndo("Vertrag „${entity.title}“ aus Dokument übernommen${fixedItemActions.linkedSuffix(newlyLinked.size)}") {
                newlyLinked.forEach { repository.upsertTransaction(it) }
                repository.deleteFixedItemWithAutoPlaceholders(entity.copy(id = savedId))
                insuranceSnapshotForUndo?.let { repository.upsertInsuranceCheck(it) }
                createdAlertIdForUndo?.let { repository.dismissTariffAlert(it) }
            }
        }
    }

    private suspend fun updateContractFromUpload(existing: FixedItemEntity, uploaded: FixedItemEntity) {
        val updated = uploaded.copy(
            id = existing.id,
            title = existing.title,
            dayOfMonth = existing.dayOfMonth,
            categoryId = existing.categoryId ?: uploaded.categoryId,
            accountId = existing.accountId ?: uploaded.accountId,
            startYearMonth = existing.startYearMonth,
            tariffDetails = uploaded.tariffDetails.ifBlank { existing.tariffDetails },
            switchDisadvantages = uploaded.switchDisadvantages.ifBlank { existing.switchDisadvantages },
            contractExtract = uploaded.contractExtract.ifBlank { existing.contractExtract },
            bestTariffConfirmedAt = maxOf(existing.bestTariffConfirmedAt, uploaded.bestTariffConfirmedAt)
        )
        repository.upsertFixedItem(updated)
        val placeholders = transactionHelpers.syncAutoPlaceholders(updated)
        if (IndividualTariff.isConfirmedBest(updated)) fixedItemActions.clearTariffHints(updated)
        clearUploadedContractAnalysis()
        core.pushUndo("Vertrag „${existing.title}“ mit den Daten aus dem Dokument aktualisiert") {
            repository.upsertFixedItem(existing)
            placeholders.forEach { repository.upsertTransaction(it) }
        }
    }

    /** Stops a running contract check without touching the dialog state (app reset). */
    fun cancelContractCheckJob() {
        contractCheckJob?.cancel()
    }

    fun cancelContractCheck() {
        contractCheckJob?.cancel()
        contractCheckJob = null
        core.aiState.value = core.aiState.value.copy(
            isCheckingContracts = false,
            contractCheckSummary = "Prüfung abgebrochen."
        )
    }

    fun runContractAndInsuranceCheck() {
        contractCheckJob?.cancel()
        contractCheckJob = core.scope.launch {
            core.aiState.value = core.aiState.value.copy(
                isCheckingContracts = true,
                contractCheckError = null,
                contractCheckSummary = null
            )
            val fixed = withContext(Dispatchers.IO) { repository.getFixedItemsOnce() }
            val currentYm = DateUtils.currentYearMonth()
            val activeContracts = fixed.filter { IndividualTariff.isCheckable(it, currentYm) }
            val contractQuestions = activeContracts.flatMap { IndividualTariff.openQuestions(it) }
                .map { AiLifeQuestion(it.key, it.question, it.placeholder) }

            // Abort immediately if there are no contracts / fixed expenses to check!
            if (activeContracts.isEmpty()) {
                core.aiState.value = core.aiState.value.copy(
                    isCheckingContracts = false,
                    contractCheckSummary = null
                )
                core.emitMessage("Keine Verträge oder Fixkosten zum Prüfen vorhanden.")
                return@launch
            }

            val insurances = withContext(Dispatchers.IO) { repository.getInsuranceChecksOnce() }
            val profile = withContext(Dispatchers.IO) { repository.getLifeProfileOnce() }

            val result = withContext(Dispatchers.IO) {
                aiService.checkContractsAndInsurances(fixed, insurances, profile)
            }

            result.onSuccess { check ->
                val cheaper = IndividualTariff.acceptedFindings(check.tariffFindings, fixed)
                val aiQuestions = check.missingQuestions.filter { q -> IndividualTariff.contractIdOf(q.key).let { id -> id == null || contractQuestions.none { IndividualTariff.contractIdOf(it.key) == id } } }
                val questions = contractQuestions + aiQuestions
                // Hints of earlier checks that don't hold for the individual tariff
                withContext(Dispatchers.IO) {
                    val acceptedIds = cheaper.map { it.item.id }.toSet()
                    activeContracts.filter { it.id !in acceptedIds }.forEach { repository.dismissTariffAlertsOf(it.id) }
                }
                val actionableInsurance = check.insuranceAssessments.filter {
                    !it.fitsLifeSituation || it.estimatedMonthlySavingsCents > 0L || it.status == InsuranceStatus.REVIEW_NEEDED
                }
                val now = System.currentTimeMillis()
                withContext(Dispatchers.IO) {
                    preferences.setLastInsuranceCheckMillis(now)
                }

                // Abort cleanly without leaving any AI hint box when nothing actionable was found!
                if (cheaper.isEmpty() && actionableInsurance.isEmpty() && questions.isEmpty()) {
                    withContext(Dispatchers.IO) {
                        insurances.filter { it.aiAssessment.isNotBlank() && it.status == InsuranceStatus.COVERED && it.aiSavingsHintCents <= 0L }
                            .forEach { repository.upsertInsuranceCheck(it.copy(aiAssessment = "")) }
                    }
                    core.aiState.value = core.aiState.value.copy(
                        isCheckingContracts = false,
                        contractCheckSummary = null,
                        missingLifeQuestions = emptyList()
                    )
                    core.emitMessage("Prüfung beendet: Alles optimal, kein Handlungsbedarf.")
                    return@launch
                }

                withContext(Dispatchers.IO) {
                    check.insuranceAssessments.forEach { assess ->
                        val matched = insurances.firstOrNull {
                            it.insuranceType.equals(assess.insuranceType, ignoreCase = true) ||
                                it.insuranceType.contains(assess.insuranceType, ignoreCase = true)
                        }
                        if (matched != null) {
                            val linked = fixed.firstOrNull { it.id == matched.linkedFixedItemId }
                            val isKept = linked != null && IndividualTariff.isConfirmedBest(linked)
                            val accepted = cheaper.firstOrNull { it.item.id == linked?.id }
                            val effectiveStatus = if (isKept) InsuranceStatus.COVERED else assess.status
                            val effectiveSavings = if (linked == null) assess.estimatedMonthlySavingsCents else accepted?.monthlySavingsCents ?: 0L
                            val hasActionableNote = !isKept && (
                                effectiveStatus == InsuranceStatus.REVIEW_NEEDED ||
                                    !assess.fitsLifeSituation ||
                                    effectiveSavings > 0L
                                )
                            repository.upsertInsuranceCheck(
                                matched.copy(
                                    status = effectiveStatus,
                                    aiAssessment = if (hasActionableNote) assess.assessment else "",
                                    aiSavingsHintCents = effectiveSavings,
                                    lastCheckedAt = now
                                )
                            )
                        }
                    }

                    cheaper.forEach { finding ->
                        repository.upsertActiveTariffAlert(
                            TariffAlertEntity(
                                fixedItemId = finding.item.id,
                                title = "Günstigerer Tarif: ${finding.item.title}",
                                summary = finding.summary,
                                estimatedMonthlySavingsCents = finding.monthlySavingsCents,
                                createdAt = now
                            )
                        )
                    }
                    val notifySettings = preferences.getSettingsOnce()
                    if (cheaper.isNotEmpty() && notifySettings.tariffCheckEnabled) {
                        val totalSave = cheaper.sumOf { it.monthlySavingsCents }
                        NotificationHelper.showTariffSavingsNotification(
                            context = core.app,
                            title = "Günstigere Vertragstarife gefunden",
                            message = if (notifySettings.appLockEnabled) "Details siehst du in FinTrack."
                            else "Geschätztes Sparpotenzial: ca. ${CurrencyUtils.formatEuro(totalSave)}/Monat."
                        )
                    }
                }
                val actionableSummary = if (cheaper.isNotEmpty() || actionableInsurance.isNotEmpty()) {
                    check.overallSummary.trim().takeIf { it.isNotBlank() }
                } else {
                    null
                }
                core.aiState.value = core.aiState.value.copy(
                    isCheckingContracts = false,
                    contractCheckSummary = actionableSummary,
                    missingLifeQuestions = questions
                )
            }.onFailure { err ->
                core.aiState.value = core.aiState.value.copy(
                    isCheckingContracts = false,
                    contractCheckError = err.localizedMessage ?: "Tarif- & Versicherungscheck fehlgeschlagen."
                )
            }
        }
    }

    fun submitLifeFollowUpAnswers(answers: Map<String, String>) {
        core.launchIo {
            val current = repository.getLifeProfileOnce()
            val merged = runCatching { JSONObject(current.extraAnswersJson) }.getOrDefault(JSONObject())
            val questionByKey = core.aiState.value.missingLifeQuestions.associateBy { it.key }
            val contracts = repository.getFixedItemsOnce().associateBy { it.id }.toMutableMap()
            answers.filterValues { it.isNotBlank() }.forEach { (k, v) ->
                val contract = IndividualTariff.contractIdOf(k)?.let { contracts[it] }
                if (contract != null) {
                    val updated = IndividualTariff.withAnswer(contract, questionByKey[k]?.question ?: k, v)
                    contracts[contract.id] = updated
                    repository.upsertFixedItem(updated)
                } else {
                    merged.put(k, v.trim())
                }
            }
            repository.upsertLifeProfile(current.copy(extraAnswersJson = merged.toString()))
            core.aiState.value = core.aiState.value.copy(missingLifeQuestions = emptyList())
            runContractAndInsuranceCheck()
        }
    }
}
