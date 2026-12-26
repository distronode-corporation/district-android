// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.workflows

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.distronode.districtai.core.data.WorkflowsRepository
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.model.allowsMutation
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.ui.toFailureText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The automation monitor's state machine.
 *
 * ⛔ THE TOGGLE IS **OPTIMISTIC WITH A REVERT**, AND THE CHOICE IS FORCED BY THE RESPONSE SHAPE.
 * `PATCH /api/district/workflows` answers a bare `{success:true}` and echoes nothing about the row
 * it wrote, so there are exactly three designs available: optimistic-with-revert, pessimistic with
 * a spinner on the switch, or a full list re-read after every tap. The third is a second request
 * (two queries server-side, one of them a `distinct` rollup) to learn one boolean this client
 * already knows, and it moves every OTHER row on screen while somebody is looking at one switch.
 * The second leaves the switch visibly stuck under the operator's finger for a whole round trip,
 * which on a phone reads as a control that did not work — and the most common reason to open this
 * screen is to turn something off in a hurry. So the flip is immediate and a failure puts it back,
 * with the server's own sentence beside it.
 *
 * ⚠️ THE REVERT IS SAFE PRECISELY BECAUSE THE WRITE IS IDEMPOTENT AND HAS NO SIDE EFFECT OF ITS
 * OWN. Setting `active` twice writes the same row. What it GATES spends money — the actions a
 * workflow runs — but the PATCH itself sends nothing and bills nothing, which is why an optimistic
 * flip here is not the same trade as an optimistic anything on `messages/send` or `calls/dial`.
 *
 * ⚠️ AND THE REVERTED VALUE IS THE ONE THIS CLIENT LAST READ FROM THE SERVER, not `!attempted`.
 * They are the same for a single tap and they are not for a refused tap on a row someone else
 * changed — reverting to the negation would then invent a third value nobody wrote.
 *
 * ⛔ A VIEWER CANNOT REACH [setActive] AT ALL, AND THE GUARD IS HERE AS WELL AS IN THE SCREEN. The
 * route excludes `viewer` server-side, so the switch is drawn disabled — but a ViewModel that
 * would issue the request if asked is one refactor away from a control that 403s, and the
 * optimistic flip would show the workflow as changed for the second before the refusal landed.
 * [canToggle] is read by both.
 *
 * ⛔ THE CAMPAIGN PAUSE IS **NOT** OPTIMISTIC, AND THE DIFFERENCE FROM THE SWITCH ABOVE IS THE
 * RESPONSE SHAPE RATHER THAN A CHANGE OF MIND. `PATCH workspace/campaign-status` answers in the
 * GET's shape, derived from the object it merged, so the post-write truth arrives with the reply
 * and [confirmCampaignChange] adopts it. Nothing is flipped ahead of the server, nothing is
 * reverted, and a failure leaves the last state the server actually sent on screen. See
 * [requestCampaignChange] for why it is confirmed and the workflow switch is not.
 *
 * ⚠️ THE READS, THE WRITES AND THE ORDER OF THEIR ANSWERS ARE [WorkflowExchange]'s.
 */
class WorkflowsViewModel(
    private val repository: WorkflowsRepository,
    private val workspaceId: String,
    /**
     * ⚠️ THE EFFECTIVE ROLE FOR THIS CALLER, passed down from the overview rather than read from
     * the workspace list: support access grants "agency" with no membership row, and the list
     * would understate that.
     */
    private val role: WorkspaceRole?,
) : ViewModel() {

    private val _state = MutableStateFlow(WorkflowsUiState())
    val state: StateFlow<WorkflowsUiState> = _state.asStateFlow()

    private val exchange = WorkflowExchange(repository, workspaceId, _state)

    /** Mirrors the route's `["agency","client"]` guard. See the ⛔ on the class. */
    val canToggle: Boolean = role.allowsMutation()

    /** Moved by every [load], so a run-history read can tell it was asked before one. */
    private var generation = 0

    init {
        load()
    }

    /**
     * Read the campaign status and the workflow list.
     *
     * ⛔ CLEARS THE RUN CACHE AND COLLAPSES THE OPEN ROW. A reload happens on entry, on a retry and
     * on a session change; carrying a cached history across one would leave an expanded panel
     * showing the runs of a workflow that may no longer be in the list — and after a session change
     * it could be another account's. Collapsing costs one re-fetch on the rare case where the same
     * row is reopened, which is the right side of that trade.
     *
     * ⚠️ TWO REQUESTS, TWO INDEPENDENT STATES, LAUNCHED SEPARATELY. Neither waits for the other and
     * neither can fail the other: the campaign card and the workflow list answer different
     * questions from different databases.
     */
    fun load() {
        generation += 1
        _state.value = _state.value.copy(
            campaign = CampaignState.Loading,
            workflows = WorkflowListState.Loading,
            expanded = null,
            runs = emptyMap(),
            // ⚠️ One kept for a lost answer goes when the read below lands, not before.
            toggleFailure = _state.value.toggleFailure.takeIf { exchange.listOrder.isOpen },
            // ⛔ THE CONFIRMATION IS DROPPED, NOT CARRIED. A dialog surviving a session change
            // would be asking about the PREVIOUS account's campaign, and its submit would then
            // write to whatever workspace this ViewModel now holds.
            //
            // ⚠️ `campaignPending` is deliberately NOT cleared: a request already in flight will
            // still answer, and clearing the flag would re-enable the control underneath it.
            campaignConfirm = null,
            campaignFailure = _state.value.campaignFailure.takeIf { exchange.campaignOrder.isOpen },
        )
        viewModelScope.launch { exchange.readCampaign() }
        viewModelScope.launch { exchange.readList() }
    }

    /**
     * Back in front: a change whose answer was lost is looked up once more, and nothing else is read.
     *
     * ⚠️ NOT [load], which blanks the screen: whatever else is on it is still a correct answer.
     */
    fun recheck() {
        with(exchange.campaignOrder) {
            if (isOpen && !isReading) viewModelScope.launch { exchange.readCampaign() }
        }
        with(exchange.listOrder) {
            if (isOpen && !isReading) viewModelScope.launch { exchange.readList() }
        }
    }

    /**
     * Open or close one workflow's history.
     *
     * ⛔ THE FETCH IS LAZY AND HAPPENS ONCE. Reading every workflow's runs on entry would be one
     * request per row for history nobody has asked to see; re-reading on every expand would punish
     * the natural comparison gesture (open, close, open the next, go back). The cache is cleared
     * only by [load], which is what a retry and a session change do.
     *
     * ⚠️ TAPPING THE OPEN ROW CLOSES IT and does not re-fetch on the way back in, unless its first
     * page failed: then nothing has been read yet, and opening it asks again.
     */
    fun toggleExpanded(workflowId: String) {
        val current = _state.value
        if (current.expanded == workflowId) {
            _state.value = current.copy(expanded = null)
            return
        }
        _state.value = current.copy(expanded = workflowId)
        if (current.runs[workflowId]?.unread != false) fetchRuns(workflowId, offset = 0)
    }

    /**
     * Read the next page of the open workflow's history, or the page that failed again.
     *
     * ⛔ THE OFFSET IS THE NUMBER OF ROWS THE SERVER SENT, NOT A PAGE COUNTER, because the server may
     * have applied a different `limit` than was asked for — it clamps to 1..50 and echoes what it
     * used. Counting pages would drift the moment those two disagreed, and the symptom is silently
     * skipped or duplicated runs rather than an error.
     *
     * ⚠️ A SECOND TAP WHILE ONE IS IN FLIGHT IS DROPPED, not queued: two requests at the same
     * offset would append the same rows twice.
     */
    fun loadMoreRuns(workflowId: String) {
        val history = _state.value.runs[workflowId] ?: return
        // ⚠️ `hasMore` comes with a page, so after a failed FIRST page it is false and says nothing.
        if (history.loading || !(history.hasMore || history.unread)) return
        fetchRuns(workflowId, offset = history.received)
    }

    /**
     * Turn one workflow on or off, optimistically.
     *
     * ⛔ REFUSED OUTRIGHT FOR A ROLE THE SERVER WOULD REFUSE — see the ⛔ on the class — and
     * refused for a switch already in flight, because a second tap would leave the optimistic
     * value and the eventual revert disagreeing about which way the row ended up.
     */
    fun setActive(workflowId: String, active: Boolean) {
        if (!canToggle) return
        if (!exchange.startToggle(workflowId, active)) return
        viewModelScope.launch { exchange.finishToggle(workflowId) }
    }

    /** ⚠️ Transient by nature, so the screen can dismiss it without a re-read. */
    fun dismissToggleFailure() {
        exchange.dismissLostToggles()
        _state.value = _state.value.copy(toggleFailure = null)
    }

    /**
     * Ask to pause or resume the campaign. Opens the confirmation; writes nothing.
     *
     * ⛔ THE ROLE GUARD IS HERE AS WELL AS ON THE CONTROL, for the reason [setActive]'s is: the
     * route excludes `viewer`, so the button is not drawn — but a ViewModel that would open the
     * dialog if asked is one refactor away from a confirmation whose submit 403s.
     *
     * ⚠️ A REQUEST TO SET THE VALUE IT ALREADY HOLDS IS DROPPED. The write is idempotent, so this
     * is not a safety guard — it is the same call the range chips make: a control that costs a
     * round trip to change nothing is worse than one that does not respond.
     */
    fun requestCampaignChange(enable: Boolean) {
        if (!canToggle) return
        val current = _state.value
        if (current.campaignPending) return
        val ready = current.campaign as? CampaignState.Ready ?: return
        if (ready.status.infiniteSdrEnabled == enable) return
        // ⛔ A failure still standing stays: asking changes nothing, and may be put away again.
        _state.value = current.copy(campaignConfirm = CampaignConfirm(enable))
    }

    /**
     * ⚠️ Backing out costs nothing and writes nothing — the dialog is the only thing cleared.
     *
     * ⚠️ AND THERE IS NO `dismissCampaignFailure`, UNLIKE [dismissToggleFailure]. That one exists
     * because the toggle failure is a banner over the whole list with no natural end; the campaign
     * failure sits ON the card whose button clears it, so every route out of it
     * (confirming again, a retry, a session change) already sets it to null. A dedicated dismiss
     * would be a fifth way to do what the button beside it does.
     */
    fun dismissCampaignConfirm() {
        _state.value = _state.value.copy(campaignConfirm = null)
    }

    /**
     * Commit the confirmed pause or resume.
     *
     * ⛔ NOT OPTIMISTIC, WHICH IS THE OPPOSITE CALL FROM [setActive] AND IS FORCED BY THE SAME
     * THING: the response shape. The workflow toggle answers a bare `{success:true}`, so a flip
     * with a revert is the only design available there. This route answers the READ's shape,
     * derived from the object it merged — so the truth arrives with the reply and there is nothing
     * to guess. Guessing would also be worse here than there: a resume that appeared to work and
     * had not would tell an operator their outbound engine is running when it is not.
     *
     * ⛔ AND IT READS THE TARGET OUT OF THE CONFIRMATION, not out of the card. Between opening the
     * dialog and confirming it, a background reload can have replaced the status underneath —
     * re-deriving `!current` at this point would write whichever value that left behind rather
     * than the one the sentence on screen described.
     */
    fun confirmCampaignChange() {
        if (!canToggle) return
        val current = _state.value
        // ⚠️ No separate in-flight check: committing clears the confirmation in the same write that
        // sets `campaignPending`, and nothing opens a new one while a write is pending, so a second
        // tap always finds the confirmation gone.
        val confirm = current.campaignConfirm ?: return

        exchange.campaignOrder.settle()
        _state.value = current.copy(
            campaignConfirm = null,
            campaignPending = true,
            campaignFailure = null,
        )

        viewModelScope.launch { exchange.setCampaign(confirm.enable) }
    }

    private fun fetchRuns(workflowId: String, offset: Int) {
        val existing = _state.value.runs[workflowId] ?: RunHistory()
        _state.value = _state.value.copy(
            runs = _state.value.runs + (workflowId to existing.copy(loading = true, failure = null)),
        )
        val asked = generation
        viewModelScope.launch {
            val result = repository.runs(
                workspaceId = workspaceId,
                workflowId = workflowId,
                limit = RUNS_PAGE_SIZE,
                offset = offset,
            )
            // ⛔ A RELOAD LANDED WHILE THIS WAS IN FLIGHT, SO THE ANSWER BELONGS TO THE VIEW IT
            // CLEARED. Writing it back would refill the cache [load] just emptied, and the next
            // expand would show it without a fetch: after a session change, possibly another
            // account's history.
            if (asked != generation) return@launch
            // ⚠️ Present: only [load] removes an entry, and it moves the generation checked above.
            val held = _state.value.runs.getValue(workflowId)
            val next = when (result) {
                is ApiResult.Success -> held.plus(result.value)
                // ⛔ THE ROWS ALREADY FETCHED SURVIVE. A failed third page must not discard the
                // first two, which are a correct answer the operator is reading.
                is ApiResult.Failure -> held.copy(loading = false, failure = result.toFailureText())
            }
            _state.value = _state.value.copy(runs = _state.value.runs + (workflowId to next))
        }
    }

    companion object {
        fun factory(
            repository: WorkflowsRepository,
            workspaceId: String,
            role: WorkspaceRole?,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { WorkflowsViewModel(repository, workspaceId, role) }
        }
    }
}
