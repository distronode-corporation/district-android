// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.distronode.districtai.core.data.DeskRepository
import com.distronode.districtai.core.model.DeskTicketStatus
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.model.allowsMutation
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.ui.toFailureText
import com.distronode.districtai.ui.updateLatest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * One ticket, its thread, and the two writes on it.
 *
 * ⛔ EVERY WRITE ADOPTS THE SERVER'S ECHO RATHER THAN THE VALUE IT ASKED FOR, AND BOTH WRITES HAVE
 * A SPECIFIC REASON:
 * - A reply auto-sets the ticket to `waiting` **unless it is resolved**, where the server
 *   deliberately leaves the state alone. A screen that assumed `waiting` would be wrong for exactly
 *   the ticket an operator is most likely to be answering as a courtesy.
 * - Resolving stamps `resolvedAt` and any other status CLEARS it. A screen holding its own copy
 *   would show a resolution time for a ticket that has since been reopened, and every figure
 *   computed from it is wrong in a way that looks plausible.
 *
 * ⛔ EACH COMPLETION LANDS ON THE LATEST STATE, NOT THE ONE CAPTURED AT THE TAP. A status chip
 * stays tappable while a reply is sending, so the two writes overlap; restoring a tap-time snapshot
 * would leave the reply's spinner running forever and drop a reply that was delivered. See
 * [updateLatest].
 *
 * ⛔ A FAILED WRITE NEVER DESTROYS THE THREAD. Both failures land in a field on `Content` rather
 * than replacing the state, because the correspondence already on screen is still true and is the
 * thing the operator needs in order to try again.
 *
 * ⛔ NOTHING HERE SENDS A REPLY AGAIN BY ITSELF. The operator does, and [DeskRetryKey] gives the same
 * words the same idempotency key, so a reply whose answer was lost is not posted twice.
 */
class DeskTicketViewModel(
    private val repository: DeskRepository,
    val workspaceId: String,
    val ticketId: String,
    role: WorkspaceRole?,
) : ViewModel() {

    /** ⛔ Gates the whole destination, not just the writes — see [DeskViewModel.canUse]. */
    val canUse: Boolean = role.allowsMutation()

    private val _state = MutableStateFlow<DeskTicketUiState>(DeskTicketUiState.Loading)
    val state: StateFlow<DeskTicketUiState> = _state.asStateFlow()

    private val _draft = MutableStateFlow("")
    val draft: StateFlow<String> = _draft.asStateFlow()

    private val replyKey = DeskRetryKey<String>()

    /** How many status echoes were adopted: a read that began before one is older than it. */
    private var statusEchoes = 0

    init {
        load()
    }

    fun load() {
        if (!canUse) return
        _state.value = DeskTicketUiState.Loading
        viewModelScope.launch {
            when (val result = repository.ticket(workspaceId, ticketId)) {
                is ApiResult.Success -> _state.value = DeskTicketUiState.Content(result.value)
                is ApiResult.Failure ->
                    _state.value = DeskTicketUiState.Failed(result.toFailureText())
            }
        }
    }

    fun editDraft(value: String) {
        _draft.value = value
        replyKey.boxHolds(value.trim())
    }

    /**
     * Answer the customer.
     *
     * ⚠️ THE DRAFT IS CLEARED ONLY ON SUCCESS. A failed send that emptied the box would lose the
     * sentence the operator wrote, which is the whole content of the action.
     */
    fun send() {
        if (!canUse) return
        val current = _state.value as? DeskTicketUiState.Content ?: return
        val body = _draft.value.trim()
        // ⚠️ Not under a reload either: its answer may be older than this reply, and would drop it.
        if (body.isEmpty() || current.sending || current.reloading) return

        _state.value = current.copy(sending = true, sendFailure = null)
        val key = replyKey.keyFor(body, current.messages)
        viewModelScope.launch {
            when (val result = repository.reply(workspaceId, ticketId, body, key)) {
                is ApiResult.Success -> {
                    replyKey.succeeded(key)
                    _draft.value = ""
                    val reply = result.value
                    val echoed = reply.ticket
                    val message = reply.message
                    if (echoed == null || message == null || reply.deduplicated == true) {
                        // ⛔ A REPLAYED ANSWER IS AS OLD AS THE FIRST WRITE. Its status may have been
                        // changed since, so the thread is read again rather than given that status.
                        // ⛔ THE DEGRADED REPLAY: the reply landed and the server can no longer say
                        // which one it was. Re-reading is the only way to show the truth, and
                        // guessing a `waiting` status here is exactly the mistake this class exists
                        // to avoid.
                        // ⛔ AN ANSWER WITHOUT ITS MESSAGE cannot show the reply either.
                        reread { it.copy(sending = false, lastNotified = reply.notified) }
                    } else {
                        // ⛔ [DeskTicketUiState.Content.replyNotShown] IS LEFT AS IT IS: this answer
                        // brings its own message, never the earlier one that is missing.
                        updateContent { latest ->
                            latest.copy(
                                ticket = latest.ticket.adopting(echoed, appending = message),
                                sending = false,
                                lastNotified = reply.notified,
                            )
                        }
                    }
                }
                is ApiResult.Failure -> {
                    // ⛔ IT MAY HAVE BEEN POSTED ALL THE SAME, and the thread tells. The failure is said
                    // at once, and nothing more is sent until the thread is read.
                    val maybePosted = replyKey.failed(key, result, box = _draft.value.trim())
                    updateContent { it.copy(sending = maybePosted, sendFailure = result.toFailureText()) }
                    if (maybePosted) reread(replySent = false) { it.copy(sending = false) }
                }
            }
        }
    }

    /**
     * Read the thread again for a reply that was posted and cannot be shown from its answer, or that
     * failed and may have been posted.
     *
     * ⛔ A FAILED READ LEAVES THE THREAD THAT IS ON SCREEN, AND SAYS THE REPLY WAS SENT
     * ([DeskTicketUiState.Content.replyNotShown]). A failure in its place, or nothing at all, would
     * read as if the reply had failed, and it would be typed again under a new key.
     *
     * ⛔ A STATUS CHANGED DURING THE READ IS KEPT. The read may be from before it, and only its
     * messages are news then.
     *
     * ⛔ A FAILED REPLY THAT IS IN THE THREAD WAS POSTED. Its failure goes and it leaves the box, whatever
     * the read was for: left there, it would be sent twice.
     *
     * @param replySent false for a reply that failed: a failed read then says nothing of its own.
     * @param settle ends the in-flight flag of whichever action asked for the read.
     */
    private suspend fun reread(
        replySent: Boolean = true,
        settle: (DeskTicketUiState.Content) -> DeskTicketUiState.Content,
    ) {
        val echoesBefore = statusEchoes
        val read = (repository.ticket(workspaceId, ticketId) as? ApiResult.Success)?.value
        val posted = read?.let { replyKey.settle(it.messages, box = _draft.value.trim()) }
        if (posted?.inBox == true) _draft.value = ""
        updateContent { latest ->
            val shown = latest.ticket
            val settled = settle(latest)
            settled.copy(
                ticket = when {
                    read == null -> shown
                    statusEchoes == echoesBefore -> read
                    else -> read.copy(
                        status = shown.status,
                        updatedAt = shown.updatedAt,
                        resolvedAt = shown.resolvedAt,
                    )
                },
                replyNotShown = read == null && (replySent || latest.replyNotShown),
                sendFailure = latest.sendFailure.takeUnless { posted?.latest == true },
                // ⚠️ What is known of an earlier reply's email is not about the one just found.
                lastNotified = settled.lastNotified.takeUnless { posted?.latest == true },
            )
        }
    }

    /**
     * Read the thread again for a reply that was sent and is not shown.
     *
     * ⛔ THE READ AND NEVER THE REPLY, which is with the customer already.
     */
    fun reload() {
        val current = _state.value as? DeskTicketUiState.Content ?: return
        // ⚠️ A send in flight settles the notice itself.
        if (!current.replyNotShown || current.reloading || current.sending) return

        _state.value = current.copy(reloading = true)
        viewModelScope.launch { reread { it.copy(reloading = false) } }
    }

    /**
     * ⚠️ NOT CONFIRM-GATED, DELIBERATELY, AND THE REASON IS THAT NOTHING HERE IS IRREVERSIBLE. HQ's
     * confirm exists because its writes delete CRM rows and spend money; a ticket status is three
     * values an operator can move between freely, and a confirmation on each would be friction
     * charged for no risk. The state is echoed back so a mistaken tap is visible immediately.
     */
    fun setStatus(status: DeskTicketStatus) {
        if (!canUse) return
        val current = _state.value as? DeskTicketUiState.Content ?: return
        if (current.statusChanging || current.ticket.knownStatus == status) return

        _state.value = current.copy(statusChanging = true, statusFailure = null)
        viewModelScope.launch {
            when (val result = repository.setStatus(workspaceId, ticketId, status)) {
                is ApiResult.Success -> {
                    statusEchoes++
                    updateContent { latest ->
                        latest.copy(
                            // ⛔ The echo, never `status`. See the ⛔ on this class.
                            ticket = latest.ticket.adopting(result.value),
                            statusChanging = false,
                        )
                    }
                }
                is ApiResult.Failure -> updateContent {
                    it.copy(statusChanging = false, statusFailure = result.toFailureText())
                }
            }
        }
    }

    /**
     * ⛔ REPLAYS THE READ AND NEVER A WRITE. A reply may already have been posted when the session
     * expired, and re-sending it would put a second message in the customer's thread.
     */
    fun retryOrNoop() {
        if (_state.value is DeskTicketUiState.Failed) load()
    }

    private fun updateContent(block: (DeskTicketUiState.Content) -> DeskTicketUiState) =
        _state.updateLatest(DeskTicketUiState.Content::class.java, block)

    companion object {
        fun factory(
            repository: DeskRepository,
            workspaceId: String,
            ticketId: String,
            role: WorkspaceRole?,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { DeskTicketViewModel(repository, workspaceId, ticketId, role) }
        }
    }
}
