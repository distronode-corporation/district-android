// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.overview

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.distronode.districtai.core.data.OverviewRepository
import com.distronode.districtai.core.data.SetupRepository
import com.distronode.districtai.core.data.WorkspaceRepository
import com.distronode.districtai.core.data.WorkspaceState
import com.distronode.districtai.R
import com.distronode.districtai.core.model.WorkspaceEntry
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.ui.UiText
import com.distronode.districtai.ui.toFailureText
import com.distronode.districtai.widget.HomeWidgetPublisher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Drives the overview screen: resolve the active workspace, then load its overview.
 *
 * ⛔ TWO REQUESTS, IN ORDER, AND THE ORDER IS LOAD-BEARING. The overview MUST be asked for a
 * specific `workspaceId`, and only the workspace list can say which ids are legal. Firing them in
 * parallel would mean either guessing an id or omitting it — and omitting it makes the SERVER
 * choose, falling back to index 0 of its own membership listing, which cannot know what the user
 * selected in this app because that selection is local state rather than a cookie. The result
 * would be a screen labelled with one workspace's name showing another workspace's numbers, with
 * no error anywhere.
 */
class OverviewViewModel(
    private val workspaceRepository: WorkspaceRepository,
    private val overviewRepository: OverviewRepository,
    /**
     * ⚠️ OPTIONAL, AND NULL MEANS "NEVER SHOW THE SETUP CARD". The card is an extra read that must
     * not be able to affect the rest of the screen, so a screen built without it is still whole.
     */
    private val setupRepository: SetupRepository? = null,
    /**
     * The home-screen widget's writer. ⚠️ NULL MEANS NO WIDGET, as for [setupRepository]: the
     * screen is whole without it.
     */
    private val widget: HomeWidgetPublisher? = null,
) : ViewModel() {

    private val _state = MutableStateFlow<OverviewUiState>(OverviewUiState.Loading)
    val state: StateFlow<OverviewUiState> = _state.asStateFlow()

    /**
     * The read in flight, if any.
     *
     * ⛔ CANCELLED BY EVERY NEW [load], because the last response to ARRIVE is not the last one
     * ASKED FOR. A cold-start load for workspace A that is still waiting on its overview when the
     * user switches to B would otherwise land after B's and paint A's figures while the stored
     * selection says B, so the switch looks ignored. Cancelling also covers a refresh racing a
     * switch: only the newest question is ever answered on screen.
     */
    private var loadJob: Job? = null

    /** Names saved while [loadJob] runs, by workspace: what it brings can be from before them. */
    private val renamed = mutableMapOf<String, String>()

    init {
        load()
    }

    /**
     * @param refreshing keep existing content visible while re-reading, so a pull-to-refresh does
     *   not flash the screen back to a spinner.
     */
    fun load(refreshing: Boolean = false) {
        loadJob?.cancel()
        renamed.clear()
        val existing = _state.value
        _state.value = if (refreshing && existing is OverviewUiState.Content) {
            existing.copy(refreshing = true)
        } else {
            OverviewUiState.Loading
        }

        // ⛔ CAPTURED BEFORE THE REQUEST: a sign-out while it is in flight advances it, and the
        // widget then refuses this answer. See HomeWidgetPublisher.
        val widgetRead = widget?.workspaceRead()
        loadJob = viewModelScope.launch {
            when (val workspaces = workspaceRepository.load()) {
                is ApiResult.Success -> loadOverview(workspaces.value, widgetRead)
                is ApiResult.Failure -> _state.value = workspaces.toUiState()
            }
            publishToWidget(_state.value)
        }
    }

    /** Switch workspace, persist the choice, and re-read. */
    fun selectWorkspace(workspaceId: String) {
        workspaceRepository.select(workspaceId)
        load()
    }

    /**
     * The members screen renamed a workspace: its name here changes with it, and so does the widget's.
     *
     * ⛔ NO READ. One that failed would take the overview, and everything opened from it, off the
     * screen for a change that was saved. [name] is the service's own echo.
     */
    fun workspaceRenamed(workspaceId: String, name: String) {
        renamed[workspaceId] = name
        val current = _state.value as? OverviewUiState.Content ?: return
        _state.value = current.copy(
            workspaces = current.workspaces.map { it.withSavedName() },
            active = current.active.withSavedName(),
        )
        if (current.active.id == workspaceId) widget?.workspaceRead()?.show(workspaceId, name)
    }

    private fun WorkspaceEntry.withSavedName() = renamed[id]?.let { copy(name = it) } ?: this

    private suspend fun loadOverview(workspaces: WorkspaceState, widgetRead: HomeWidgetPublisher.WorkspaceRead?) {
        // The three "nothing to show" states, kept apart. See OverviewUiState.
        val active = workspaces.active
        if (active == null) {
            _state.value = when {
                workspaces.isBillingBlocked -> OverviewUiState.BillingBlocked(workspaces.inactiveCount)
                // ⛔ Checked BEFORE NoWorkspaces. An incomplete answer must never be reported as
                // an empty account.
                workspaces.isPartial -> OverviewUiState.Unavailable(
                    message = MESSAGE_REGIONS_DEGRADED,
                    degradedRegions = workspaces.degradedRegions,
                )
                else -> OverviewUiState.NoWorkspaces
            }
            return
        }

        // ⚠️ THE NAME FROM THE LIST, BEFORE THE OVERVIEW IS ASKED: a switch whose overview then fails
        // must not leave the previous workspace's name and counts on the home screen.
        widgetRead?.show(active.id, active.withSavedName().name)

        // ⚠️ A refresh of the SAME workspace keeps the card it already knew about, so a
        // pull-to-refresh does not blink it out while the setup read is in flight.
        val previous = _state.value as? OverviewUiState.Content
        val keepSetupCard = previous?.active?.id == active.id && previous.showFinishSetup

        _state.value = when (val overview = overviewRepository.load(active.id)) {
            is ApiResult.Success -> OverviewUiState.Content(
                overview = overview.value,
                workspaces = workspaces.workspaces.map { it.withSavedName() },
                active = active.withSavedName(),
                degradedRegions = workspaces.degradedRegions,
                showFinishSetup = keepSetupCard,
            )
            is ApiResult.Failure -> overview.toUiState()
        }

        // Renamed since the name was shown above.
        renamed[active.id]?.let { widgetRead?.show(active.id, it) }
        if (_state.value is OverviewUiState.Content) refreshSetupCard(active.id)
    }

    /**
     * What the widget learns from a finished load.
     *
     * ⚠️ A DEGRADED OR FAILED READ KEEPS WHAT IT SHOWS ([OverviewUiState.Unavailable], the only other
     * state a finished load can leave); only an answer that there is nothing to show (signed out, no
     * workspace, all unpaid) clears it.
     */
    private fun publishToWidget(state: OverviewUiState) {
        val widget = widget ?: return
        when (state) {
            is OverviewUiState.Content ->
                widget.recordCalls(state.active.id, state.overview.metrics.callsThisWeek)
            is OverviewUiState.SignedOut, is OverviewUiState.BillingBlocked, OverviewUiState.NoWorkspaces ->
                widget.clear()
            else -> Unit
        }
    }

    /**
     * ⛔ AFTER THE OVERVIEW HAS RENDERED, NEVER BEFORE IT AND NEVER IN ITS WAY. The setup read is
     * owner-only, so for most users it is a 403, and it must neither delay the screen nor turn it
     * into an error; [SetupRepository.needsWebSetup] answers false for every failure.
     *
     * ⚠️ APPLIED ONLY IF THE SAME WORKSPACE IS STILL SHOWING. A switch while this was in flight
     * would otherwise put one workspace's setup card on another workspace's overview.
     */
    private fun refreshSetupCard(workspaceId: String) {
        val repository = setupRepository ?: return
        viewModelScope.launch {
            val show = repository.needsWebSetup(workspaceId)
            val current = _state.value
            if (current is OverviewUiState.Content && current.active.id == workspaceId) {
                _state.value = current.copy(showFinishSetup = show)
            }
        }
    }

    /**
     * Map a transport/API failure to a screen state.
     *
     * ⚠️ The WORDING and the sign-out reasoning live in [toFailureText], shared with every other
     * screen so the "never render a failure as an absence of data" rule has one home. What is
     * decided HERE is only what this particular screen does with it — notably that a 404 means
     * "this account has no workspace", which is specific to a workspace-scoped read.
     */
    private fun ApiResult.Failure.toUiState(): OverviewUiState {
        // ⚠️ Handled before the shared mapping: the auth guard answers 404 (not 403) for an account
        // with no workspace at all, and that is a legitimate state with its own screen rather than
        // a failure to report.
        if (this is ApiResult.NotFound) return OverviewUiState.NoWorkspaces

        val text = toFailureText()
        return text.signedOutCause
            ?.let { OverviewUiState.SignedOut(it) }
            ?: OverviewUiState.Unavailable(text.message, text.degradedRegions)
    }

    companion object {
        /**
         * ⚠️ A resource reference, not a literal. A ViewModel has no `Context`, which is exactly why
         * this sentence used to be the app's only untranslatable copy on its most important failure
         * path. See [UiText].
         */
        private val MESSAGE_REGIONS_DEGRADED = UiText.Resource(R.string.overview_workspaces_degraded)

        /**
         * ⚠️ A factory rather than constructor injection because ViewModelProvider must own the
         * instantiation — that is what ties the instance to the ViewModelStore and lets it survive
         * a configuration change. Constructing one directly and holding it in the activity would
         * rebuild it on every rotation, restarting both requests.
         */
        fun factory(
            workspaceRepository: WorkspaceRepository,
            overviewRepository: OverviewRepository,
            // ⚠️ No default: the activity, the one caller, always hands its container's repository.
            setupRepository: SetupRepository?,
            widget: HomeWidgetPublisher?,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { OverviewViewModel(workspaceRepository, overviewRepository, setupRepository, widget) }
        }
    }
}
