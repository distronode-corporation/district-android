// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.workflows

import com.distronode.districtai.core.data.WorkflowsRepository
import com.distronode.districtai.core.model.CampaignStatus
import com.distronode.districtai.core.model.CampaignStatusResponse
import com.distronode.districtai.core.model.WorkflowListItem
import com.distronode.districtai.core.model.WorkflowListResponse
import com.distronode.districtai.core.model.WorkflowRun
import com.distronode.districtai.core.model.WorkflowRunsResponse
import com.distronode.districtai.core.model.WorkflowToggleResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.CampaignPauseRequest
import com.distronode.districtai.core.network.DistrictApi
import com.distronode.districtai.core.network.WorkflowToggleRequest
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

/**
 * The automation monitor when answers are lost, or arrive in another order than they were asked for.
 *
 * ⛔ NOTHING HERE DEPENDS ON TIMING: an answer can be held until the test lets it go, so the order
 * is the test's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkflowsLostAnswerTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    /** Answers one route in order, the last one repeating, and holds the requests it is told to. */
    private class Route<T>(vararg answers: ApiResult<T>) {
        private val queue = ArrayDeque(answers.toList())
        private var gate: CompletableDeferred<Unit>? = null
        var sent = 0
            private set

        /** Holds the next request until the returned gate is completed. */
        fun hold() = CompletableDeferred<Unit>().also { gate = it }

        // ⚠️ The answer is chosen on arrival, before any hold: a held request answers with what
        // was next when it was sent, however late it is let go.
        suspend fun answer(): ApiResult<T> {
            sent += 1
            val answer = if (queue.size > 1) queue.removeFirst() else queue.first()
            val held = gate
            gate = null
            held?.await()
            return answer
        }
    }

    private class Api(
        val campaign: Route<CampaignStatusResponse> = Route(campaign(true)),
        val list: Route<WorkflowListResponse> = Route(list(true)),
        val pause: Route<CampaignStatusResponse> = Route(campaign(false)),
        val toggle: Route<WorkflowToggleResponse> = Route(accepted),
        val runs: Route<WorkflowRunsResponse> = Route(page("run-1", hasMore = false)),
    ) : DistrictApi by FakeDistrictApi() {
        val offsets = mutableListOf<Int>()

        override suspend fun campaignStatus(workspaceId: String) = campaign.answer()
        override suspend fun workflows(workspaceId: String) = list.answer()
        override suspend fun setCampaignEnabled(request: CampaignPauseRequest) = pause.answer()
        override suspend fun setWorkflowActive(request: WorkflowToggleRequest) = toggle.answer()
        override suspend fun workflowRuns(
            workspaceId: String,
            workflowId: String,
            limit: Int,
            offset: Int,
        ): ApiResult<WorkflowRunsResponse> {
            offsets += offset
            return runs.answer()
        }
    }

    private fun TestScope.opened(api: Api): WorkflowsViewModel =
        WorkflowsViewModel(WorkflowsRepository(api), workspaceId = "ws-1", role = WorkspaceRole.CLIENT)
            .also { advanceUntilIdle() }

    private fun TestScope.pause(vm: WorkflowsViewModel) {
        vm.requestCampaignChange(enable = false)
        vm.confirmCampaignChange()
        advanceUntilIdle()
    }

    private fun TestScope.switch(vm: WorkflowsViewModel, active: Boolean) {
        vm.setActive("wf-1", active)
        advanceUntilIdle()
    }

    private fun TestScope.recheck(vm: WorkflowsViewModel) {
        vm.recheck()
        advanceUntilIdle()
    }

    private fun TestScope.reload(vm: WorkflowsViewModel) {
        vm.load()
        advanceUntilIdle()
    }

    private fun TestScope.release(gate: CompletableDeferred<Unit>) {
        gate.complete(Unit)
        advanceUntilIdle()
    }

    private fun running(vm: WorkflowsViewModel) =
        (vm.state.value.campaign as CampaignState.Ready).status.infiniteSdrEnabled

    private fun isOn(vm: WorkflowsViewModel) =
        (vm.state.value.workflows as WorkflowListState.Ready).workflows.single().active

    // ── The campaign ─────────────────────────────────────────────────────────

    @Test
    fun `a pause whose answer was lost is read again, and is not certain at once`() = runTest {
        // ⛔ THE SERVICE CAN STILL BE MAKING THE CHANGE, so the read right after it can say "active"
        // although the pause lands a moment later. The failure goes with the next read, not this one.
        val api = Api(campaign = Route(campaign(true), campaign(true), campaign(false)), pause = Route(lost))
        val vm = opened(api)

        val check = api.campaign.hold()
        pause(vm)
        assertTrue("which way to change it is not known yet", vm.state.value.campaignPending)
        assertNotNull(vm.state.value.campaignFailure)
        recheck(vm)
        assertEquals("that read is on its way already", 2, api.campaign.sent)

        release(check)
        assertTrue(running(vm))
        assertFalse(vm.state.value.campaignPending)
        assertNotNull("the first read can be from before the change", vm.state.value.campaignFailure)

        recheck(vm)
        assertFalse(running(vm))
        assertNull(vm.state.value.campaignFailure)

        recheck(vm)
        assertEquals("nothing is open any more", 3, api.campaign.sent)
        assertEquals("never sent again by itself", 1, api.pause.sent)
    }

    @Test
    fun `a reload that replaces the check proves no more than the check would have`() = runTest {
        val api = Api(pause = Route(lost))
        val vm = opened(api)
        val check = api.campaign.hold()
        pause(vm)
        reload(vm)
        release(check)
        assertNotNull(vm.state.value.campaignFailure)
        assertFalse(vm.state.value.campaignPending)

        reload(vm)
        assertNull("a later read settles it", vm.state.value.campaignFailure)
    }

    @Test
    fun `a check that fails too leaves it open`() = runTest {
        val api = Api(campaign = Route(campaign(true), lost, lost, campaign(false)), pause = Route(lost))
        val vm = opened(api)
        pause(vm)
        assertTrue(vm.state.value.campaign is CampaignState.Failed)

        recheck(vm)
        assertNotNull("a failed read proves nothing", vm.state.value.campaignFailure)
        recheck(vm)
        assertFalse(running(vm))
        assertNull(vm.state.value.campaignFailure)
    }

    @Test
    fun `a refused pause reads nothing again`() = runTest {
        val api = Api(pause = Route(ApiResult.HttpFailure(402, "No.")))
        val vm = opened(api)
        pause(vm)
        recheck(vm)

        assertTrue(running(vm))
        assertNotNull(vm.state.value.campaignFailure)
        assertEquals(1, api.campaign.sent)
    }

    @Test
    fun `confirming again after a lost answer ends the check`() = runTest {
        val api = Api(pause = Route(lost, campaign(false)))
        val vm = opened(api)
        pause(vm)
        pause(vm)

        assertFalse(running(vm))
        assertNull(vm.state.value.campaignFailure)
        recheck(vm)
        assertEquals(2, api.campaign.sent)
    }

    @Test
    fun `a lost resume stays open when the next question is put away`() = runTest {
        // ⛔ THE CAMPAIGN MAY BE ON ALTHOUGH IT READS AS PAUSED, and asking changes nothing.
        val api = Api(campaign = Route(campaign(false), campaign(false), campaign(true)), pause = Route(lost))
        val vm = opened(api)
        vm.requestCampaignChange(enable = true)
        vm.confirmCampaignChange()
        advanceUntilIdle()
        assertFalse(running(vm))

        vm.requestCampaignChange(enable = true)
        assertNotNull(vm.state.value.campaignConfirm)
        assertNotNull(vm.state.value.campaignFailure)
        vm.dismissCampaignConfirm()
        assertNotNull(vm.state.value.campaignFailure)

        recheck(vm)
        assertTrue(running(vm))
        assertNull(vm.state.value.campaignFailure)
        recheck(vm)
        assertEquals("once", 3, api.campaign.sent)
        assertEquals(1, api.pause.sent)
    }

    @Test
    fun `a read asked for before a pause and answered after it does not turn it back`() = runTest {
        val api = Api()
        val state = MutableStateFlow(WorkflowsUiState())
        val exchange = WorkflowExchange(WorkflowsRepository(api), "ws-1", state)
        val older = api.campaign.hold()
        val read = launch { exchange.readCampaign() }
        advanceUntilIdle()
        exchange.setCampaign(enable = false)
        older.complete(Unit)
        read.join()

        assertFalse((state.value.campaign as CampaignState.Ready).status.infiniteSdrEnabled)
    }

    // ── The switch ───────────────────────────────────────────────────────────

    @Test
    fun `a switch whose answer was lost is read again`() = runTest {
        val api = Api(list = Route(list(true), list(true), list(false)), toggle = Route(lost))
        val vm = opened(api)
        switch(vm, active = false)
        assertTrue(isOn(vm))
        assertNotNull(vm.state.value.toggleFailure)
        assertEquals(2, api.list.sent)

        recheck(vm)
        assertFalse(isOn(vm))
        assertNull(vm.state.value.toggleFailure)
        assertEquals(1, api.toggle.sent)
    }

    @Test
    fun `another switch, taken or refused, leaves a lost answer open`() = runTest {
        for (answer in listOf(accepted, refused)) {
            val one = list(true).value
            val both = ApiResult.Success(
                one.copy(workflows = one.workflows + one.workflows.map { it.copy(id = "wf-2") }),
            )
            val api = Api(list = Route(both), toggle = Route(lost, answer))
            val vm = opened(api)
            switch(vm, active = false)
            vm.setActive("wf-2", false)
            advanceUntilIdle()
            assertNotNull(vm.state.value.toggleFailure)

            recheck(vm)
            assertNull(vm.state.value.toggleFailure)
            assertEquals(3, api.list.sent)
        }
    }

    @Test
    fun `of two lost answers, trying one again leaves the other open`() = runTest {
        val one = list(true).value
        val both = ApiResult.Success(
            one.copy(workflows = one.workflows + one.workflows.map { it.copy(id = "wf-2") }),
        )
        val api = Api(list = Route(both), toggle = Route(lost, lost, accepted))
        val vm = opened(api)
        switch(vm, active = false)
        vm.setActive("wf-2", false)
        advanceUntilIdle()
        vm.setActive("wf-2", false)
        advanceUntilIdle()
        assertNotNull("the first one is still not known", vm.state.value.toggleFailure)
        assertEquals(3, api.list.sent)

        recheck(vm)
        assertNull(vm.state.value.toggleFailure)
        assertEquals("coming back reads the list again", 4, api.list.sent)
    }

    @Test
    fun `coming back while the list is still being checked reads nothing more`() = runTest {
        val api = Api(toggle = Route(lost))
        val vm = opened(api)
        val check = api.list.hold()
        switch(vm, active = false)
        recheck(vm)
        assertEquals(2, api.list.sent)

        release(check)
        assertNotNull(vm.state.value.toggleFailure)
    }

    @Test
    fun `a dismissed switch failure is not looked up again`() = runTest {
        val api = Api(toggle = Route(lost))
        val vm = opened(api)
        switch(vm, active = false)
        vm.dismissToggleFailure()
        recheck(vm)

        assertEquals(2, api.list.sent)
    }

    @Test
    fun `a failure dismissed while another switch is on its way does not come back with it`() = runTest {
        val one = list(true).value
        val both = ApiResult.Success(
            one.copy(workflows = one.workflows + one.workflows.map { it.copy(id = "wf-2") }),
        )
        val api = Api(list = Route(both), toggle = Route(lost, lost, accepted))
        val vm = opened(api)
        switch(vm, active = false)
        val write = api.toggle.hold()
        vm.setActive("wf-2", false)
        advanceUntilIdle()
        vm.dismissToggleFailure()
        release(write)
        assertNotNull("the second answer was lost too", vm.state.value.toggleFailure)

        vm.setActive("wf-2", false)
        advanceUntilIdle()
        assertNull("the first one was dismissed", vm.state.value.toggleFailure)
        recheck(vm)
        assertEquals("nothing is open any more", 3, api.list.sent)
    }

    @Test
    fun `a refusal falls back to the last value the service accepted`() = runTest {
        // ⛔ OFF WAS ACCEPTED AND ON WAS REFUSED, so it is off, although the list was read when it
        // was on.
        val api = Api(toggle = Route(accepted, refused))
        val vm = opened(api)
        switch(vm, active = false)
        switch(vm, active = true)

        assertFalse(isOn(vm))
        assertNotNull(vm.state.value.toggleFailure)
    }

    @Test
    fun `a read that lands during a change leaves the switch where it was put`() = runTest {
        val api = Api()
        val vm = opened(api)
        val write = api.toggle.hold()
        switch(vm, active = false)
        reload(vm)
        assertFalse(isOn(vm))
        assertTrue("wf-1" in vm.state.value.pendingToggles)

        release(write)
        assertFalse(isOn(vm))
    }

    @Test
    fun `a refusal after a read during the change puts back what that read brought`() = runTest {
        val api = Api(list = Route(list(false), list(true)), toggle = Route(refused))
        val vm = opened(api)
        val write = api.toggle.hold()
        switch(vm, active = true)
        reload(vm)
        release(write)

        assertTrue(isOn(vm))
    }

    @Test
    fun `a read asked for before an accepted change does not undo it, and the next one is the truth`() = runTest {
        val api = Api()
        val vm = opened(api)
        val write = api.toggle.hold()
        switch(vm, active = false)
        val older = api.list.hold()
        reload(vm)
        release(write)
        release(older)
        assertFalse(isOn(vm))

        reload(vm)
        assertTrue(isOn(vm))
    }

    @Test
    fun `only the newest read of the list lands`() = runTest {
        val api = Api(list = Route(list(true), list(true), list(false)))
        val vm = opened(api)
        val older = api.list.hold()
        reload(vm)
        reload(vm)
        release(older)

        assertFalse(isOn(vm))
    }

    // ── Run history ──────────────────────────────────────────────────────────

    @Test
    fun `a first page that failed is read again by Try again, and by opening the row again`() = runTest {
        val api = Api(runs = Route(lost, lost, page("run-1", hasMore = false)))
        val vm = opened(api)
        vm.toggleExpanded("wf-1")
        advanceUntilIdle()
        assertTrue(vm.state.value.runs.getValue("wf-1").unread)

        vm.loadMoreRuns("wf-1")
        advanceUntilIdle()
        vm.toggleExpanded("wf-1")
        vm.toggleExpanded("wf-1")
        advanceUntilIdle()

        val history = vm.state.value.runs.getValue("wf-1")
        assertEquals(listOf("run-1"), history.runs.map { it.id })
        assertFalse(history.unread)
        assertEquals(listOf(0, 0, 0), api.offsets)
    }

    @Test
    fun `a run sent on two pages is listed once, and the next page starts after everything sent`() = runTest {
        val api = Api(
            runs = Route(
                page("run-1", "run-2", hasMore = true),
                page("run-2", "run-3", hasMore = true),
                page("run-4", hasMore = false),
            ),
        )
        val vm = opened(api)
        vm.toggleExpanded("wf-1")
        advanceUntilIdle()
        repeat(2) {
            vm.loadMoreRuns("wf-1")
            advanceUntilIdle()
        }

        assertEquals(
            listOf("run-1", "run-2", "run-3", "run-4"),
            vm.state.value.runs.getValue("wf-1").runs.map { it.id },
        )
        assertEquals(listOf(0, 2, 4), api.offsets)
    }

    // ── Which answers leave a change open ────────────────────────────────────

    @Test
    fun `only an answer that is a refusal says that nothing was changed`() {
        val open = listOf(
            lost,
            ApiResult.DecodeFailure(IllegalStateException(), ""),
            ApiResult.RegionsDegraded("", listOf("eu")),
            ApiResult.HttpFailure(500, ""),
            ApiResult.HttpFailure(408, ""),
            ApiResult.HttpFailure(302, ""),
        )
        val closed = listOf(
            refused,
            ApiResult.HttpFailure(409, ""),
            ApiResult.NotFound(""),
            ApiResult.RateLimited(""),
            ApiResult.Unauthorized(null),
        )

        assertTrue(open.all { it.leavesTheChangeOpen })
        assertTrue(closed.none { it.leavesTheChangeOpen })
    }

    private companion object {
        val lost = ApiResult.NetworkFailure(IOException("timeout"))
        val refused = ApiResult.Forbidden("No.")
        val accepted = ApiResult.Success(WorkflowToggleResponse(success = true))

        fun campaign(running: Boolean) = ApiResult.Success(
            CampaignStatusResponse(success = true, campaign = CampaignStatus(infiniteSdrEnabled = running)),
        )

        fun list(active: Boolean) = ApiResult.Success(
            WorkflowListResponse(
                success = true,
                workflows = listOf(
                    WorkflowListItem(
                        id = "wf-1",
                        name = "Follow-up",
                        active = active,
                        trigger = "contact_created",
                        createdAt = "2026-08-18T10:00:00.000Z",
                    ),
                ),
            ),
        )

        fun page(vararg ids: String, hasMore: Boolean) = ApiResult.Success(
            WorkflowRunsResponse(
                success = true,
                runs = ids.map { WorkflowRun(id = it, workflowId = "wf-1", status = "success") },
                total = 9,
                hasMore = hasMore,
            ),
        )
    }
}
