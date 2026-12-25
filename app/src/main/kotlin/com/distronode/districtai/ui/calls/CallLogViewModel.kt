// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.calls

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.distronode.districtai.core.data.CallsRepository
import com.distronode.districtai.core.model.CallSummary
import kotlinx.coroutines.flow.Flow

/**
 * Holds the paged call log for one workspace.
 *
 * ⛔ `cachedIn(viewModelScope)` IS NOT OPTIONAL HERE. Without it the Pager's flow is cold and
 * restarts on every collection, so a configuration change — or simply navigating to a call and
 * back — refetches from page one and loses the scroll position. It also makes the flow safe to
 * collect more than once, which a recomposing screen does.
 *
 * ⚠️ The workspace is fixed for the lifetime of this ViewModel. Switching workspace must build a
 * new one rather than mutate this: the paging source's offsets and its deduplication set are only
 * meaningful within one tenant, and reusing them across a switch would mix two workspaces' rows.
 */
class CallLogViewModel(
    repository: CallsRepository,
    val workspaceId: String,
) : ViewModel() {

    val calls: Flow<PagingData<CallSummary>> =
        repository.callLog(workspaceId).cachedIn(viewModelScope)

    private var left = false

    /** The log's screen stopped; when it is only [recreating] (a rotation), nobody left it. */
    fun onStopped(recreating: Boolean) {
        left = !recreating
    }

    /**
     * Whether the log's screen starts after it was left, near enough to its top ([firstRow]) that it
     * is worth reading again. See [REREAD_WITHIN_ROWS].
     *
     * ⚠️ HELD HERE, NOT SAVED: once the system has ended the process, the rows are gone with this
     * instance and are being read anyway.
     */
    fun onStarted(firstRow: Int): Boolean = left.also { left = false } && firstRow < REREAD_WITHIN_ROWS

    companion object {
        /**
         * How far down the log may be read again on coming back to it.
         *
         * ⚠️ A re-read starts from the newest call and brings the first page back, so someone
         * further down than that would lose their place. Pulling down is still there for them.
         */
        const val REREAD_WITHIN_ROWS: Int = 50

        /**
         * ⚠️ Keyed on the workspace by the caller, not here — see the class note. The factory takes
         * the id so the ViewModelStore holds one instance per workspace rather than one that
         * silently changes tenant underneath its cached pages.
         */
        fun factory(
            repository: CallsRepository,
            workspaceId: String,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { CallLogViewModel(repository, workspaceId) }
        }
    }
}
