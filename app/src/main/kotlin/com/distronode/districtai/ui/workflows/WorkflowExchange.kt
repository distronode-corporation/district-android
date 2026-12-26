// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.workflows

import com.distronode.districtai.core.data.WorkflowsRepository
import com.distronode.districtai.core.model.WorkflowListItem
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.ui.toFailureText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The reads and writes of the campaign and the list, and which of their answers may still be shown.
 *
 * ⛔ WHEN A WRITE'S ANSWER IS LOST, WHAT IT CHANGES IS READ AGAIN AND NEVER SENT AGAIN. The failure
 * stays beside the value read until a later read lands: see [ReadOrder].
 *
 * ⚠️ APART FROM [WorkflowsViewModel] because it owns the order of the answers and nothing else; the
 * ViewModel decides what may be asked for. Everything here runs on the main dispatcher.
 */
internal class WorkflowExchange(
    private val repository: WorkflowsRepository,
    private val workspaceId: String,
    private val state: MutableStateFlow<WorkflowsUiState>,
) {
    /** A switch whose change is on its way: what was asked for, and what a refusal puts back. */
    private data class Toggle(val wanted: Boolean, val before: Boolean)

    val campaignOrder = ReadOrder()
    val listOrder = ReadOrder()

    /** The workflows whose lost answers [listOrder] keeps open. */
    private val lostToggles = mutableSetOf<String>()

    private val toggling = mutableMapOf<String, Toggle>()

    /** Changes accepted while a read of the list was on its way: it may be from before them. */
    private val acceptedMidRead = mutableMapOf<String, Boolean>()

    suspend fun readCampaign() {
        val read = campaignOrder.begin()
        val result = repository.campaignStatus(workspaceId)
        if (!campaignOrder.accept(read)) return
        val checked = campaignOrder.isOpen
        val settled = result is ApiResult.Success && campaignOrder.settledBy(read)
        state.update {
            it.copy(
                campaign = when (result) {
                    is ApiResult.Success -> CampaignState.Ready(result.value)
                    is ApiResult.Failure -> CampaignState.Failed(result.toFailureText())
                },
                campaignPending = it.campaignPending && !checked,
                campaignFailure = if (settled) null else it.campaignFailure,
            )
        }
    }

    suspend fun readList() {
        val read = listOrder.begin()
        // A change accepted before this read began is in its answer.
        acceptedMidRead.clear()
        val result = repository.workflows(workspaceId)
        if (!listOrder.accept(read)) return
        val settled = result is ApiResult.Success && listOrder.settledBy(read)
        if (settled) lostToggles.clear()
        state.update {
            it.copy(
                workflows = when (result) {
                    is ApiResult.Success -> WorkflowListState.Ready(result.value.workflows.map(::shown))
                    is ApiResult.Failure -> WorkflowListState.Failed(result.toFailureText())
                },
                toggleFailure = if (settled) null else it.toggleFailure,
            )
        }
    }

    /**
     * A row as it is drawn over the read that brought it.
     *
     * ⛔ A CHANGE STILL ON ITS WAY STAYS SHOWN, and so does one accepted while the read was: the
     * read can be from before either. What was read is what a refusal then puts back.
     */
    private fun shown(row: WorkflowListItem): WorkflowListItem {
        val current = acceptedMidRead[row.id] ?: row.active
        val toggle = toggling[row.id] ?: return row.copy(active = current)
        toggling[row.id] = toggle.copy(before = current)
        return row.copy(active = toggle.wanted)
    }

    /** Sends the confirmed pause or resume. */
    suspend fun setCampaign(enable: Boolean) {
        val result = repository.setCampaignEnabled(workspaceId, enable)
        if (result is ApiResult.Success) {
            // The state the service left: a read on its way may be from before it.
            campaignOrder.dropReads()
            state.update {
                it.copy(
                    campaign = CampaignState.Ready(result.value),
                    campaignPending = false,
                    campaignFailure = null,
                )
            }
            return
        }
        val failure = result as ApiResult.Failure
        val lost = failure.leavesTheChangeOpen
        // ⛔ THE CARD KEEPS THE LAST STATE THE SERVER SENT. Blanking it, or showing the value that
        // was refused, would answer "is my campaign running" with something nobody wrote. ⚠️ Still
        // pending while a lost answer is checked: which way to change it is not known before that.
        state.update { it.copy(campaignPending = lost, campaignFailure = failure.toFailureText()) }
        if (lost) {
            campaignOrder.answerLost()
            readCampaign()
        }
    }

    /**
     * Shows [active] on the switch at once.
     *
     * @return false when there is no such row, or its last change is still on its way.
     */
    fun startToggle(workflowId: String, active: Boolean): Boolean {
        val list = state.value.workflows as? WorkflowListState.Ready ?: return false
        val before = list.workflows.firstOrNull { it.id == workflowId }?.active ?: return false
        if (workflowId in toggling) return false
        toggling[workflowId] = Toggle(wanted = active, before = before)
        lostToggles -= workflowId
        // What another workflow's lost answer left open stays open.
        val stays = lostToggles.isNotEmpty()
        if (!stays) listOrder.settle()
        state.update {
            it.copy(
                workflows = it.workflows.replacingActive(workflowId, active),
                pendingToggles = it.pendingToggles + workflowId,
                toggleFailure = if (stays) it.toggleFailure else null,
            )
        }
        return true
    }

    /** The failure was dismissed: every answer lost so far is no longer looked up. */
    fun dismissLostToggles() {
        listOrder.settle()
        lostToggles.clear()
    }

    /** Sends the change [startToggle] shows, and shows what its answer leaves. */
    suspend fun finishToggle(workflowId: String) {
        val result = repository.setActive(workspaceId, workflowId, toggling.getValue(workflowId).wanted)
        val toggle = toggling.getValue(workflowId)
        toggling -= workflowId
        val failure = result as? ApiResult.Failure
        if (failure == null && listOrder.isReading) acceptedMidRead[workflowId] = toggle.wanted
        state.update {
            it.copy(
                // ⚠️ The value the service last sent or accepted, not `!wanted`.
                workflows = it.workflows.replacingActive(
                    workflowId,
                    if (failure == null) toggle.wanted else toggle.before,
                ),
                pendingToggles = it.pendingToggles - workflowId,
                toggleFailure = failure?.toFailureText() ?: it.toggleFailure,
            )
        }
        if (failure?.leavesTheChangeOpen == true) {
            listOrder.answerLost()
            lostToggles += workflowId
            readList()
        }
    }
}

/** Replaces one workflow's `active` flag, leaving every other row, and a list not read, as it is. */
private fun WorkflowListState.replacingActive(workflowId: String, active: Boolean): WorkflowListState =
    when (this) {
        is WorkflowListState.Ready ->
            WorkflowListState.Ready(workflows.map { if (it.id == workflowId) it.copy(active = active) else it })
        else -> this
    }
