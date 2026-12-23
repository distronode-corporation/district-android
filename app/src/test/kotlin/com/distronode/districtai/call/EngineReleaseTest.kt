// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.distronode.districtai.core.data.CallsRepository
import com.distronode.districtai.core.data.MeetingsRepository
import com.distronode.districtai.core.data.SuperviseRepository
import com.distronode.districtai.core.media.CallConnectionState
import com.distronode.districtai.core.media.CallEngine
import com.distronode.districtai.core.media.CallEngineFactory
import com.distronode.districtai.core.model.RoomTokenResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.core.network.testing.FakeSuperviseApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import com.distronode.districtai.ui.dialer.FakeTelecomBridge
import com.distronode.districtai.ui.dialer.SoftphoneSession
import com.distronode.districtai.ui.live.LiveCallsLog
import com.distronode.districtai.ui.live.LiveCallsSources
import com.distronode.districtai.ui.live.LiveCallsViewModel
import com.distronode.districtai.ui.rooms.ActiveRoomViewModel
import com.distronode.districtai.ui.rooms.FakeCallEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * Every owner of a [CallEngine] frees it: once, after its room was left, and never under a join or a
 * microphone still being published.
 *
 * ⚠️ HERE FOR ALL OF THEM, because it is one rule. A room that was only left kept its WebRTC factory,
 * its audio module and its threads until the process died, one set per call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EngineReleaseTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    /** Outlives every owner, as in production. */
    private val screen = CoroutineScope(SupervisorJob() + dispatcher)

    private val engines = mutableListOf<SlowEngine>()

    /** Set before an engine is built, so its join or its microphone waits. */
    private var joinGate: CompletableDeferred<Unit>? = null
    private var microphoneGate: CompletableDeferred<Unit>? = null
    private var leaveGate: CompletableDeferred<Unit>? = null

    private val engine get() = engines.single()

    @After
    fun tearDown() {
        screen.cancel()
    }

    private fun build() = SlowEngine(joinGate, microphoneGate, leaveGate).also { engines += it }

    // ── A phone call, placed or answered ─────────────────────────────────────────────────────────

    private fun call() = SoftphoneSession(
        number = "+14165550100",
        engine = build(),
        scope = CoroutineScope(SupervisorJob() + dispatcher),
        telecom = FakeTelecomBridge(),
        tickMillis = 1_000L,
    ).apply { begin(screen) {} }

    @Test
    fun `an ended call frees its engine once, after the room was left`() = runTest(dispatcher) {
        val session = call()
        launch { session.connect("wss://x", "t") }
        runCurrent()
        assertEquals(0, engine.releases)

        session.end {}
        session.end {}
        runCurrent()

        assertEquals("disconnect", engine.calls.last())
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a call hung up during its join frees the engine only once the join has ended`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>().also { joinGate = it }
        val session = call()
        launch { session.connect("wss://x", "t") }
        runCurrent()

        var ended = 0
        session.end { ended++ }
        runCurrent()
        assertEquals("the caller is told at once", 1, ended)
        assertEquals("the join is still using it", 0, engine.releases)
        gate.complete(Unit)
        runCurrent()

        assertEquals("left again after the join, then freed", "disconnect", engine.calls.last())
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a call hung up while its microphone publishes frees the engine after it`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>().also { microphoneGate = it }
        val session = call()
        launch { session.connect("wss://x", "t") }
        runCurrent()

        session.end {}
        runCurrent()
        assertEquals(0, engine.releases)
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, engine.releases)
    }

    @Test
    fun `a mute tapped after the call ended does not reach the freed engine`() = runTest(dispatcher) {
        val session = call()
        launch { session.connect("wss://x", "t") }
        runCurrent()
        session.end {}
        runCurrent()
        val before = engine.calls.toList()

        session.toggleMicrophone(screen)
        runCurrent()

        assertEquals(before, engine.calls)
    }

    // ── A meeting room ───────────────────────────────────────────────────────────────────────────

    private val meetings = FakeDistrictApi().apply {
        roomTokenResult = ApiResult.Success(RoomTokenResponse(success = true, token = "t", url = "wss://x"))
    }

    private fun room() = ActiveRoomViewModel(
        engineFactory = CallEngineFactory { build() },
        repository = MeetingsRepository(meetings),
        roomName = "meet_ws-1_standup",
        role = WorkspaceRole.AGENCY,
        webOrigin = "https://www.distronode.test",
        engineScope = CoroutineScope(SupervisorJob() + dispatcher),
    )

    @Test
    fun `leaving a meeting frees its engine once, and clearing the screen after it adds nothing`() =
        runTest(dispatcher) {
            val vm = room()
            val store = stored(vm)
            vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
            runCurrent()

            vm.leave {}
            runCurrent()
            store.clear()
            runCurrent()

            assertEquals("disconnect", engine.calls.last())
            assertEquals(1, engine.releases)
        }

    @Test
    fun `a meeting screen cleared without leaving frees its engine`() = runTest(dispatcher) {
        val vm = room()
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        runCurrent()

        stored(vm).clear()
        runCurrent()

        assertEquals(1, engine.releases)
    }

    @Test
    fun `a meeting left during its join frees the engine only once the join has ended`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>().also { joinGate = it }
        val vm = room()
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        runCurrent()

        vm.leave {}
        runCurrent()
        assertEquals(0, engine.releases)
        gate.complete(Unit)
        runCurrent()

        assertEquals("disconnect", engine.calls.last())
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a control tapped after a meeting was left does not reach the freed engine`() = runTest(dispatcher) {
        val vm = room()
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        runCurrent()
        vm.toggleCamera()
        runCurrent()
        vm.leave {}
        runCurrent()
        val before = engine.calls.toList()

        vm.toggleMicrophone()
        vm.toggleCamera()
        vm.flipCamera()
        runCurrent()

        assertEquals(before, engine.calls)
    }

    // ── A supervised call ────────────────────────────────────────────────────────────────────────

    private val supervised = FakeSuperviseApi.AI_CALL.id

    private fun TestScope.supervising() = LiveCallsViewModel(
        LiveCallsSources(SuperviseRepository(FakeSuperviseApi()), CallsRepository(LiveCallsLog())),
        "ws-1",
        true,
        CallEngineFactory { build() },
        feed = null,
        engineScope = CoroutineScope(SupervisorJob() + dispatcher),
    ).also {
        runCurrent()
        it.listen(supervised)
        runCurrent()
    }

    @Test
    fun `a takeover frees the listening engine, and handing back frees the takeover's`() = runTest(dispatcher) {
        val vm = supervising()

        vm.takeOver.ask(supervised)
        vm.takeOver.confirm()
        vm.takeOver.onMicrophonePermissionResult(true)
        runCurrent()
        assertEquals(listOf(1, 0), engines.map { it.releases })
        vm.leave()
        runCurrent()

        assertEquals(listOf(1, 1), engines.map { it.releases })
    }

    @Test
    fun `a supervised room that ends on its own frees its engine`() = runTest(dispatcher) {
        supervising()

        engine.inner.emitConnection(CallConnectionState.Disconnected("ROOM_DELETED"))
        runCurrent()

        assertEquals(1, engine.releases)
    }

    @Test
    fun `a supervisor's screen cleared during the join frees the engine`() = runTest(dispatcher) {
        joinGate = CompletableDeferred()
        val vm = supervising()
        assertEquals(0, engine.releases)

        stored(vm).clear()
        runCurrent()

        // ⚠️ Clearing the screen cancels the join, which ends it: nothing is left to wait for.
        assertFalse(engine.calls.any { it.startsWith("connect:") })
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a listening room still closing when the screen is cleared is left all the same`() = runTest(dispatcher) {
        val gate = CompletableDeferred<Unit>().also { leaveGate = it }
        val vm = supervising()
        leaveGate = null
        vm.listen(FakeSuperviseApi.TEAM_CALL.id)
        runCurrent()

        stored(vm).clear()
        runCurrent()
        assertEquals("the first is still closing", listOf(0, 1), engines.map { it.releases })
        gate.complete(Unit)
        runCurrent()

        assertEquals("disconnect", engines.first().calls.last())
        assertEquals(listOf(1, 1), engines.map { it.releases })
    }

    private fun stored(vm: ViewModel): ViewModelStore = ViewModelStore().also { store ->
        ViewModelProvider(
            store,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = vm as T
            },
        )[vm::class.java]
    }
}

/** A [FakeCallEngine] whose join, microphone and leaving each take until their gate, if they have one. */
private class SlowEngine(
    private val joinGate: CompletableDeferred<Unit>?,
    private val microphoneGate: CompletableDeferred<Unit>?,
    private val leaveGate: CompletableDeferred<Unit>?,
    val inner: FakeCallEngine = FakeCallEngine(),
) : CallEngine by inner {
    val calls get() = inner.calls
    val releases get() = inner.releases

    override suspend fun connect(url: String, token: String, e2eeKeyBase64: String?) {
        joinGate?.await()
        inner.connect(url, token, e2eeKeyBase64)
    }

    override suspend fun setMicrophoneEnabled(enabled: Boolean) {
        microphoneGate?.await()
        inner.setMicrophoneEnabled(enabled)
    }

    override suspend fun disconnect() {
        leaveGate?.await()
        inner.disconnect()
    }
}
