// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.calls

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.CreationExtras
import com.distronode.districtai.core.data.CallsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import org.junit.Rule
import com.distronode.districtai.core.network.testing.MainDispatcherRule

/**
 * ⛔ THE INVARIANT THIS PROTECTS IS ONE VIEWMODEL PER WORKSPACE. The paging source's offsets and
 * its deduplication set are only meaningful within one tenant, so a ViewModel whose workspace
 * changed underneath it would interleave two workspaces' rows in one list. The factory takes the
 * id precisely so the ViewModelStore can key on it; asserting the id is carried through is what
 * makes that keying possible for a caller.
 *
 * ⚠️ Nothing here collects the paging flow. `cachedIn(viewModelScope)` is asserted structurally
 * (the flow exists and survives a second read) rather than by driving Paging, which needs a
 * differ and belongs in the screen tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallLogViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    private fun repository() = CallsRepository(FakeDistrictApi())

    @Test
    fun `carries the workspace it was built for`() {
        val subject = CallLogViewModel(repository(), workspaceId = "ws-1")

        assertEquals("ws-1", subject.workspaceId)
    }

    @Test
    fun `the same flow instance is handed out twice, so a recomposing screen re-collects a cache`() {
        // ⛔ Without `cachedIn` the Pager's flow is cold and restarts on every collection, so
        // navigating to a call and back refetches from page one and loses the scroll position.
        val subject = CallLogViewModel(repository(), workspaceId = "ws-1")

        assertTrue(subject.calls === subject.calls)
    }

    @Test
    fun `only a log that was left is read again when its screen starts`() {
        val subject = CallLogViewModel(repository(), workspaceId = "ws-1")
        assertFalse("the first start", subject.onStarted(firstRow = 0))

        subject.onStopped(recreating = true)
        assertFalse("a rotation", subject.onStarted(firstRow = 0))

        subject.onStopped(recreating = false)
        assertTrue("back from a call", subject.onStarted(firstRow = 0))
        assertFalse("once", subject.onStarted(firstRow = 0))
    }

    @Test
    fun `someone past the first page keeps their place when they come back`() {
        val subject = CallLogViewModel(repository(), workspaceId = "ws-1")
        val last = CallLogViewModel.REREAD_WITHIN_ROWS

        subject.onStopped(recreating = false)
        assertFalse(subject.onStarted(firstRow = last))

        subject.onStopped(recreating = false)
        assertTrue(subject.onStarted(firstRow = last - 1))
    }

    @Test
    fun `the factory builds a viewmodel bound to the id it was given`() {
        val factory = CallLogViewModel.factory(repository(), workspaceId = "ws-2")

        val created = factory.create(CallLogViewModel::class.java, CreationExtras.Empty)

        assertEquals("ws-2", created.workspaceId)
    }

    @Test
    fun `two workspaces get two viewmodels, never one that changes tenant`() {
        val shared = repository()

        val first = CallLogViewModel.factory(shared, "ws-1").create(CallLogViewModel::class.java, CreationExtras.Empty)
        val second = CallLogViewModel.factory(shared, "ws-2").create(CallLogViewModel::class.java, CreationExtras.Empty)

        assertNotSame(first, second)
        assertEquals("ws-1", first.workspaceId)
        assertEquals("ws-2", second.workspaceId)
    }

    @Test
    fun `the factory returns something the ViewModelStore will accept`() {
        val created: ViewModel =
            CallLogViewModel.factory(repository(), "ws-1").create(CallLogViewModel::class.java, CreationExtras.Empty)

        assertTrue(created is CallLogViewModel)
    }
}
