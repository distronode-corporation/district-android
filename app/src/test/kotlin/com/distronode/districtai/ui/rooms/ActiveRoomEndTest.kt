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
}
