package com.example.viewmodel

import com.example.data.model.FixedItemEntity
import com.example.data.model.PlannerScenarioEntity
import com.example.domain.DateUtils
import com.example.domain.FixedItemCalculations
import com.example.domain.PlannerCalculations
import com.example.domain.PlannerItem
import com.example.domain.PlannerProjection
import com.example.domain.PlannerResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What-if planner sandbox of [FinanzKompassViewModel]: planner items, horizon, the computed projection and the saved
 * scenarios, one of which the plan can be compared with instead of the real data.
 */
class PlannerActions(
    private val core: ViewModelCore,
    private val uiState: StateFlow<FinanzKompassUiState>
) {
    private val repository = core.repository

    private val _plannerItems = MutableStateFlow<List<PlannerItem>>(emptyList())
    val plannerItems: StateFlow<List<PlannerItem>> = _plannerItems.asStateFlow()

    private val _baselinePlannerItems = MutableStateFlow<List<PlannerItem>>(emptyList())

    private val _plannerHorizonMonths = MutableStateFlow(12)
    val plannerHorizonMonths: StateFlow<Int> = _plannerHorizonMonths.asStateFlow()

    private val _plannerResult = MutableStateFlow(PlannerCalculations.computePlannerResult(emptyList()))
    val plannerResult: StateFlow<PlannerResult> = _plannerResult.asStateFlow()

    private val _plannerProjection = MutableStateFlow(
        PlannerCalculations.computePlannerProjection(DateUtils.currentYearMonth(), 0L, emptyList())
    )
    val plannerProjection: StateFlow<PlannerProjection> = _plannerProjection.asStateFlow()

    val scenarios: StateFlow<List<PlannerScenarioEntity>> =
        repository.plannerScenarios.stateIn(core.scope, SharingStarted.Eagerly, emptyList())

    /** Saved scenario the plan was loaded from or saved as; "Änderungen speichern" writes to it. */
    private val _activeScenarioId = MutableStateFlow<Long?>(null)
    val activeScenarioId: StateFlow<Long?> = _activeScenarioId.asStateFlow()

    /** Saved scenario the plan is compared with, null for the real data. */
    private val _compareScenario = MutableStateFlow<PlannerScenarioEntity?>(null)
    val compareScenario: StateFlow<PlannerScenarioEntity?> = _compareScenario.asStateFlow()

    init {
        // A data reset, a backup restore or an undo replaces the saved scenarios underneath the planner: it must
        // neither compare with nor save to one that is gone, and compares with the stored version of the other
        core.scope.launch {
            var listedBefore = emptySet<Long>()
            scenarios.collect { list ->
                val byId = list.associateBy { it.id }
                // Only one that was listed and is gone now: a scenario just saved may not be listed yet
                val active = _activeScenarioId.value
                if (active != null && active in listedBefore && active !in byId) _activeScenarioId.value = null
                listedBefore = byId.keys
                val compared = _compareScenario.value ?: return@collect
                val stored = byId[compared.id]
                if (stored != compared) {
                    _compareScenario.value = stored
                    recomputePlannerOutputs()
                }
            }
        }
    }

    // --- What-If Planner Sandbox ---

    fun initializePlannerFromCurrentData() {
        val state = uiState.value
        val items = mutableListOf<PlannerItem>()
        // The plan starts today: Fixposten active now or starting later (they count from their start month on);
        // ended ones are left out
        val activeYm = DateUtils.currentYearMonth()
        fun relevant(f: FixedItemEntity): Boolean =
            FixedItemCalculations.isFixedItemActiveInMonth(f, activeYm) ||
                (f.isActive && f.startYearMonth.isNotBlank() && f.startYearMonth > activeYm)
        state.fixedIncomeItems.filter { relevant(it) }.forEach { f ->
            items.add(
                PlannerItem(
                    id = "inc_${f.id}",
                    title = f.title,
                    amountCents = f.monthlyEquivalentCents(),
                    divisor = 1,
                    isIncome = true,
                    startYearMonth = f.startYearMonth,
                    endYearMonth = FixedItemCalculations.effectiveEndYearMonth(f).orEmpty()
                )
            )
        }
        state.fixedExpenseItems.filter { relevant(it) }.forEach { f ->
            items.add(
                PlannerItem(
                    id = "fix_${f.id}",
                    title = f.title,
                    amountCents = f.monthlyEquivalentCents(),
                    divisor = 1,
                    isIncome = false,
                    startYearMonth = f.startYearMonth,
                    endYearMonth = FixedItemCalculations.effectiveEndYearMonth(f).orEmpty()
                )
            )
        }
        // Budgets cover recurring monthly variable spending only (use baseLimitCents so one-off allocations don't skew permanent simulation)
        state.monthlyBudgets.forEach { bp ->
            if (bp.baseLimitCents > 0L) {
                items.add(PlannerItem(id = "bud_${bp.budget.id}", title = bp.budget.name, amountCents = bp.baseLimitCents, divisor = 1, isBudget = true))
            }
        }
        _baselinePlannerItems.value = items
        _activeScenarioId.value = null
        updatePlannerItems(items)
    }

    fun setPlannerHorizonMonths(months: Int) {
        _plannerHorizonMonths.value = months.coerceIn(1, 60)
        recomputePlannerOutputs()
    }

    fun addPlannerItem(title: String, amountCents: Long, divisor: Int, isIncome: Boolean, isBudget: Boolean) {
        val newItem = PlannerItem(
            id = "custom_${System.currentTimeMillis()}",
            title = title.trim(),
            amountCents = amountCents.coerceAtLeast(1L),
            divisor = divisor.coerceIn(1, 12),
            isIncome = isIncome,
            isBudget = isBudget,
            isEnabled = true
        )
        updatePlannerItems(_plannerItems.value + newItem)
    }

    fun updatePlannerItem(updated: PlannerItem) {
        updatePlannerItems(_plannerItems.value.map { if (it.id == updated.id) updated else it })
    }

    fun removePlannerItem(id: String) {
        updatePlannerItems(_plannerItems.value.filterNot { it.id == id })
    }

    // --- Scenarios ---

    /** Saves the plan as a new scenario, which becomes the active one. */
    fun saveScenario(name: String) {
        val trimmed = name.trim().ifBlank { return }
        val items = _plannerItems.value
        val horizon = _plannerHorizonMonths.value
        core.launchIo {
            val id = repository.upsertPlannerScenario(
                PlannerScenarioEntity(name = trimmed, itemsJson = PlannerCalculations.itemsToJson(items), horizonMonths = horizon)
            )
            _activeScenarioId.value = id
            core.emitMessage("Szenario „$trimmed“ gespeichert")
        }
    }

    /** Writes the plan into the active scenario. */
    fun saveActiveScenario() {
        val active = scenarios.value.firstOrNull { it.id == _activeScenarioId.value } ?: return
        val updated = active.copy(
            itemsJson = PlannerCalculations.itemsToJson(_plannerItems.value),
            horizonMonths = _plannerHorizonMonths.value,
            updatedAt = System.currentTimeMillis()
        )
        core.launchIo {
            repository.upsertPlannerScenario(updated)
            if (_compareScenario.value?.id == updated.id) {
                _compareScenario.value = updated
                recomputePlannerOutputs()
            }
            core.emitMessage("Szenario „${updated.name}“ aktualisiert")
        }
    }

    /** Replaces the plan with a saved scenario. */
    fun loadScenario(id: Long) {
        val scenario = scenarios.value.firstOrNull { it.id == id } ?: return
        _activeScenarioId.value = scenario.id
        _plannerHorizonMonths.value = scenario.horizonMonths.coerceIn(1, 60)
        // Comparing a plan with itself shows nothing
        if (_compareScenario.value?.id == scenario.id) _compareScenario.value = null
        updatePlannerItems(PlannerCalculations.itemsFromJson(scenario.itemsJson))
    }

    fun renameScenario(id: Long, name: String) {
        val trimmed = name.trim().ifBlank { return }
        val scenario = scenarios.value.firstOrNull { it.id == id } ?: return
        val renamed = scenario.copy(name = trimmed)
        core.launchIo {
            repository.upsertPlannerScenario(renamed)
            if (_compareScenario.value?.id == id) _compareScenario.value = renamed
        }
    }

    /** Deletes a saved scenario; the snackbar can bring it back. */
    fun deleteScenario(id: Long) {
        val scenario = scenarios.value.firstOrNull { it.id == id } ?: return
        if (_activeScenarioId.value == id) _activeScenarioId.value = null
        if (_compareScenario.value?.id == id) {
            _compareScenario.value = null
            recomputePlannerOutputs()
        }
        core.launchIo {
            repository.deletePlannerScenario(id)
            core.pushUndo("Szenario „${scenario.name}“ gelöscht") { repository.upsertPlannerScenario(scenario) }
        }
    }

    /** Compares the plan with a saved scenario, or with the real data for null. */
    fun setCompareScenario(id: Long?) {
        _compareScenario.value = id?.let { wanted -> scenarios.value.firstOrNull { it.id == wanted } }
        recomputePlannerOutputs()
    }

    /** Forgets the plan (app reset); the horizon stays. Saved scenarios go with the database. */
    fun reset() {
        _plannerItems.value = emptyList()
        _baselinePlannerItems.value = emptyList()
        _activeScenarioId.value = null
        _compareScenario.value = null
        _plannerResult.value = PlannerCalculations.computePlannerResult(emptyList())
        _plannerProjection.value =
            PlannerCalculations.computePlannerProjection(DateUtils.currentYearMonth(), 0L, emptyList())
    }

    private fun updatePlannerItems(list: List<PlannerItem>) {
        _plannerItems.value = list
        recomputePlannerOutputs()
    }

    private fun recomputePlannerOutputs() {
        val simulated = _plannerItems.value
        val baseline = _compareScenario.value?.let { PlannerCalculations.itemsFromJson(it.itemsJson) }
            ?: _baselinePlannerItems.value
        _plannerResult.value = PlannerCalculations.computePlannerResult(simulated, DateUtils.currentYearMonth())
        // Today's wealth is the start: the projection begins in the current month, not in the month shown
        _plannerProjection.value = PlannerCalculations.computePlannerProjection(
            startYearMonth = DateUtils.currentYearMonth(),
            startingWealthCents = uiState.value.totalWealthCents,
            simulatedItems = simulated,
            baselineItems = baseline,
            horizonMonths = _plannerHorizonMonths.value
        )
    }
}
