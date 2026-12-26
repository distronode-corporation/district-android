// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.rooms

import com.distronode.districtai.core.data.MeetingsRepository
import com.distronode.districtai.core.media.CallConnectionState
import com.distronode.districtai.core.media.CallEngine
import com.distronode.districtai.core.media.CallEngineFactory
import com.distronode.districtai.core.media.MediaParticipant
import com.distronode.districtai.core.model.RoomTokenResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A live room that ends without a press on Leave: removed, closed, joined elsewhere, or lost. */
@OptIn(ExperimentalCoroutinesApi::class)
class ActiveRoomEndTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    /** ⚠️ The test's own: `runTest`'s background scope is not run by `advanceUntilIdle`. */
    private val engineScope = CoroutineScope(dispatcher)

    @After
    fun tearDown() = engineScope.cancel()

    private val api = FakeDistrictApi().apply {
        roomTokenResult = ApiResult.Success(
            RoomTokenResponse(success = true, token = "jwt-abc", url = "wss://livekit.test"),
        )
    }

    private fun roomOn(vararg engines: CallEngine): ActiveRoomViewModel {
        val next = engines.iterator()
        return ActiveRoomViewModel(
            engineFactory = CallEngineFactory { next.next() },
            repository = MeetingsRepository(api),
            roomName = "meet_ws-abc_standup",
            role = WorkspaceRole.AGENCY,
            webOrigin = "https://www.distronode.test",
            engineScope = engineScope,
        )
    }

    /** An engine whose camera changes each wait for [gate], as the SDK's first publish does. */
    private fun slowCamera(gate: CompletableDeferred<Unit>, engine: FakeCallEngine) = object : CallEngine by engine {
        override suspend fun setCameraEnabled(enabled: Boolean) {
            gate.await()
            engine.setCameraEnabled(enabled)
        }
    }

    @Test
    fun `a room that ends by itself frees the engine, empties the room and joins nothing again`() = runTest {
        // ⛔ REMOVED, CLOSED, OR JOINED ELSEWHERE. It read "You have left this room" over the last
        // tiles, with a microphone button that still said on.
        val engine = FakeCallEngine()
        val vm = roomOn(engine)
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        advanceUntilIdle()
        val people = listOf(MediaParticipant("user-4f2a", "Ada"), MediaParticipant("agent-1", null, isAgent = true))
        engine.emitParticipants(people)
        advanceUntilIdle()

        engine.emitConnection(CallConnectionState.Disconnected("PARTICIPANT_REMOVED"))
        advanceUntilIdle()
        val before = engine.calls.toList()
        engine.emitParticipants(people.take(1))
        vm.toggleMicrophone()
        vm.toggleCamera()
        vm.toggleSpeaker()
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        advanceUntilIdle()

        val state = vm.state.value
        assertTrue(state.dropped)
        assertTrue(state.ended)
        assertTrue(state.participants.isEmpty())
        assertFalse(state.companionPresent)
        assertFalse(state.micEnabled)
        assertEquals(1, engine.releases)
        assertEquals(before, engine.calls)
        assertEquals("nothing joins again by itself", 1, api.roomTokenRequests.size)

        var left = 0
        vm.leave { left++ }
        advanceUntilIdle()
        assertEquals(1, left)
        assertEquals("the freed engine is left alone", before, engine.calls)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a camera still being turned on when the room ends is waited for, and then freed with it`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val engine = FakeCallEngine()
        val vm = roomOn(slowCamera(gate, engine))
        vm.onPermissionsResult(microphoneGranted = false, cameraGranted = true)
        runCurrent()
        repeat(3) { vm.toggleCamera() }
        runCurrent()

        engine.emitConnection(CallConnectionState.Disconnected())
        runCurrent()
        assertEquals("not under the change that is running", 0, engine.releases)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("camera:true"), engine.calls.filter { it.startsWith("camera:") })
        assertEquals(1, engine.releases)
        assertFalse(vm.state.value.cameraEnabled)
    }

    @Test
    fun `a microphone still being changed when the room ends is waited for, and turned on no more`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val engine = FakeCallEngine()
        val slow = object : CallEngine by engine {
            override suspend fun setMicrophoneEnabled(enabled: Boolean) {
                gate.await()
                engine.setMicrophoneEnabled(enabled)
            }
        }
        val vm = roomOn(slow)
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = false)
        runCurrent()
        // ⚠️ The join's own change is the one that is running; these wait their turn behind it.
        repeat(2) { vm.toggleMicrophone() }
        runCurrent()

        engine.emitConnection(CallConnectionState.Disconnected())
        runCurrent()
        assertEquals("not under the change that is running", 0, engine.releases)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("mic:true"), engine.calls.filter { it.startsWith("mic:") })
        assertEquals(1, engine.releases)
        assertFalse("the engine's own flag is not this room's any more", vm.state.value.micEnabled)
    }

    /** An engine that reports [reported], one after the other, inside its join. */
    private fun reporting(engine: FakeCallEngine, vararg reported: CallConnectionState, failure: Throwable? = null) =
        object : CallEngine by engine {
            override suspend fun connect(url: String, token: String, e2eeKeyBase64: String?) {
                reported.forEach(engine::emitConnection)
                failure?.let { throw it }
            }
        }

    @Test
    fun `a room that ends as the join resolves is ended, and the microphone stays off`() = runTest {
        val engine = FakeCallEngine()
        val vm = roomOn(reporting(engine, CallConnectionState.Connected, CallConnectionState.Disconnected()))
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        advanceUntilIdle()

        assertTrue(vm.state.value.dropped)
        assertFalse("mic:true" in engine.calls)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a disconnect reported by a join that fails is a failed join, not a lost room`() = runTest {
        val engine = FakeCallEngine()
        // ⚠️ As the real engine does: the SDK's own event first, then Failed, then the throw.
        val reported = arrayOf(CallConnectionState.Disconnected(), CallConnectionState.Failed("no"))
        val vm = roomOn(reporting(engine, *reported, failure = IllegalStateException("no")))
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        advanceUntilIdle()

        assertFalse(vm.state.value.dropped)
        assertTrue(vm.state.value.ended)
    }

    // ── Coming back ──────────────────────────────────────────────────────────

    @Test
    fun `rejoin joins once more with a new engine, after the old one is freed`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val old = FakeCallEngine()
        val new = FakeCallEngine()
        val vm = roomOn(slowCamera(gate, old), new)
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        advanceUntilIdle()
        vm.toggleCamera()
        vm.toggleSpeaker()
        advanceUntilIdle()
        old.emitConnection(CallConnectionState.Disconnected("PARTICIPANT_REMOVED"))
        advanceUntilIdle()

        // ⚠️ Two quick presses are one way back.
        vm.rejoin()
        vm.rejoin()
        advanceUntilIdle()
        assertEquals(CallConnectionState.Connecting, vm.state.value.connection)
        assertFalse(vm.state.value.dropped)
        assertFalse(vm.state.value.speakerOn)
        assertEquals("the old engine still has a change running", 0, old.releases)
        assertTrue("two engines would fight over the microphone", new.calls.isEmpty())

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, old.releases)
        assertEquals(listOf("connect:wss://livekit.test:jwt-abc", "mic:true"), new.calls)
        assertEquals(CallConnectionState.Connected, vm.state.value.connection)
        assertTrue(vm.state.value.micEnabled)
        assertEquals("a token of its own", 2, api.roomTokenRequests.size)

        // What the old engine still says is not about this room.
        old.emitParticipants(listOf(MediaParticipant("user-gone", "Gone")))
        advanceUntilIdle()
        assertTrue(vm.state.value.participants.isEmpty())

        vm.leave {}
        advanceUntilIdle()
        assertEquals("disconnect", new.calls.last())
        assertEquals(1, new.releases)
        assertEquals(1, old.releases)
    }

    @Test
    fun `a join that failed can be tried again, whether the token or the media server refused`() = runTest {
        for (refusedByServer in listOf(true, false)) {
            val good = api.roomTokenResult
            val first = FakeCallEngine()
            val second = FakeCallEngine()
            if (refusedByServer) {
                api.roomTokenResult = ApiResult.Forbidden("no")
            } else {
                first.connectFailure = IllegalStateException("media server unreachable")
            }
            val vm = roomOn(first, second)
            vm.onPermissionsResult(microphoneGranted = false, cameraGranted = false)
            advanceUntilIdle()
            assertTrue(vm.state.value.ended)

            api.roomTokenResult = good
            vm.rejoin()
            advanceUntilIdle()

            assertEquals(1, first.releases)
            assertEquals(CallConnectionState.Connected, vm.state.value.connection)
            assertFalse(vm.state.value.ended)
        }
    }

    @Test
    fun `leaving while the old engine is still being closed opens no new one`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val old = FakeCallEngine()
        val vm = roomOn(slowCamera(gate, old))
        vm.onPermissionsResult(microphoneGranted = false, cameraGranted = true)
        advanceUntilIdle()
        vm.toggleCamera()
        advanceUntilIdle()
        old.emitConnection(CallConnectionState.Disconnected())
        advanceUntilIdle()
        vm.rejoin()
        advanceUntilIdle()

        var left = 0
        vm.leave { left++ }
        advanceUntilIdle()
        assertEquals("the screen does not wait for it", 1, left)
        gate.complete(Unit)
        // ⚠️ `roomOn` has no second engine: asking for one would throw.
        advanceUntilIdle()

        assertEquals(1, old.releases)
        assertEquals(1, api.roomTokenRequests.size)
        vm.rejoin()
        advanceUntilIdle()
        assertEquals(1, api.roomTokenRequests.size)
    }

    @Test
    fun `there is nothing to rejoin while the room is running`() = runTest {
        val vm = roomOn(FakeCallEngine())
        vm.onPermissionsResult(microphoneGranted = true, cameraGranted = true)
        advanceUntilIdle()

        vm.rejoin()
        advanceUntilIdle()

        assertEquals(CallConnectionState.Connected, vm.state.value.connection)
        assertEquals(1, api.roomTokenRequests.size)
    }
}
