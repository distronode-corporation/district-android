// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import com.distronode.districtai.core.data.CallControlRepository
import com.distronode.districtai.core.data.CallsRepository
import com.distronode.districtai.core.data.DialRepository
import com.distronode.districtai.core.data.InboundCallRepository
import com.distronode.districtai.core.data.NumbersRepository
import com.distronode.districtai.core.media.CallConnectionState
import com.distronode.districtai.core.media.CallEngine
import com.distronode.districtai.core.media.CallEngineFactory
import com.distronode.districtai.core.model.CallAnswerResponse
import com.distronode.districtai.core.model.DialResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.DialRequest
import com.distronode.districtai.core.network.testing.FakeCallControlApi
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import com.distronode.districtai.push.RecordingPushNotifier
import com.distronode.districtai.ui.dialer.CallPhase
import com.distronode.districtai.ui.dialer.DialerViewModel
import com.distronode.districtai.ui.dialer.FakeDialerCountryMemory
import com.distronode.districtai.ui.dialer.FakeTelecomBridge
import com.distronode.districtai.ui.dialer.SoftphoneSessionFactory
import com.distronode.districtai.ui.rooms.FakeCallEngine
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The dialler and the incoming-call controller together, on one line and one Telecom.
 *
 * ⛔ EACH ONE'S OWN TESTS CANNOT SEE THIS: on its own, each already refused a second call of its own
 * kind. What went wrong was a call of the other kind.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OneCallAtATimeTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    private val scope = CoroutineScope(dispatcher)
    private val line = CallLine()
    private val telecom = FakeTelecomBridge()
    private val notifier = RecordingPushNotifier()
    private val engines = mutableListOf<FakeCallEngine>()
    private val engineFactory = CallEngineFactory {
        val engine = FakeCallEngine().also { prepare(it) }.also { engines += it }
        object : CallEngine by engine {
            override suspend fun disconnect() {
                closing?.await()
                engine.disconnect()
            }
        }
    }

    /** Set to hold a room open while it closes, and a dial while it is answered. */
    private var closing: CompletableDeferred<Unit>? = null
    private var dialling: CompletableDeferred<Unit>? = null
    private var prepare: (FakeCallEngine) -> Unit = {}

    private val api = object : FakeDistrictApi() {
        override suspend fun dial(request: DialRequest): ApiResult<DialResponse> {
            dialling?.await()
            return super.dial(request)
        }
    }.apply {
        dialResult = ApiResult.Success(
            DialResponse(
                success = true,
                callId = "CA1",
                roomName = "direct_ws-1-CA1",
                token = "jwt",
                url = "wss://out",
            ),
        )
        pushApi.answerResult = ApiResult.Success(
            CallAnswerResponse(success = true, url = "wss://in", token = "jwt", roomName = "call_ws-1_CA9"),
        )
    }

    private val incoming = IncomingCallController(
        repository = InboundCallRepository(api),
        surfaces = IncomingCallSurfaces(
            telecom = telecom,
            notifier = notifier,
            sessions = InboundCallSessionFactory(engineFactory, telecom, { CoroutineScope(dispatcher) }),
            foreground = ForegroundCallHost {},
            ringer = RecordingRinger(),
            line = line,
        ),
        scope = scope,
    )

    private val dialer by lazy {
        DialerViewModel(
            dialRepository = DialRepository(api),
            callsRepository = CallsRepository(api),
            callControl = CallControlRepository(FakeCallControlApi()),
            networkReturn = NetworkReturn { awaitCancellation() },
            sessions = SoftphoneSessionFactory(engineFactory, telecom, { CoroutineScope(dispatcher) }, line = line),
            numbers = NumbersRepository(api),
            countryMemory = FakeDialerCountryMemory(),
            workspaceId = "ws-1",
            role = WorkspaceRole.AGENCY,
            serverHangUpScope = scope,
        )
    }

    private fun dial() {
        dialer.onEntryChange("+14165550100")
        dialer.onDial()
        dialer.onMicrophonePermissionResult(granted = true)
    }

    private fun ring(callId: String = "CA9") = incoming.onIncomingCall("ws-1", callId)

    /** ⚠️ Both calls are ended inside the body: a live one's clock would keep `runTest` draining forever. */
    private fun callTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            incoming.hangUp()
            dialer.hangUp {}
            runCurrent()
            scope.cancel()
        }
    }

    @Test
    fun `a ring during a call the user placed is dropped, and that call is untouched`() = callTest {
        // ⛔ THE BUG THIS PINS: the ring replaced the live call in Telecom while its media went on, and
        // an answer opened the microphone in a second room.
        dial()
        runCurrent()

        ring()
        incoming.answer()
        runCurrent()

        assertNull("nothing rings", incoming.state.value)
        assertTrue(notifier.drawn.isEmpty())
        assertEquals("Telecom hears of one call", listOf("outgoing:+14165550100"), telecom.calls)
        assertEquals("one engine, so one microphone", 1, engines.size)
        assertEquals(CallPhase.RINGING, dialer.state.value.call?.phase)
        telecom.systemHangUp()
        runCurrent()
        assertEquals("the headset still ends the user's own call", CallPhase.ENDED, dialer.state.value.call?.phase)
    }

    @Test
    fun `a ring while the dial is still in flight is dropped`() = callTest {
        // ⚠️ TELECOM KNOWS OF NO CALL YET, which is why it is not the one asked.
        dial()

        ring()

        assertNull(incoming.state.value)
        assertTrue(telecom.calls.isEmpty())
    }

    @Test
    fun `a ring after the user hung up is taken`() = callTest {
        dial()
        runCurrent()
        dialer.hangUp {}
        runCurrent()

        ring()

        assertEquals(IncomingCallPhase.RINGING, incoming.state.value?.phase)
    }

    @Test
    fun `a ring after a dial that was refused is taken`() = callTest {
        api.dialResult = ApiResult.NetworkFailure(IOException("offline"))
        dial()
        runCurrent()

        ring()

        assertEquals(IncomingCallPhase.RINGING, incoming.state.value?.phase)
    }

    @Test
    fun `a hang-up during the dial frees the line at once, and the late answer takes nothing back`() = callTest {
        dial()
        dialer.hangUp {}
        ring()
        runCurrent()

        assertEquals(IncomingCallPhase.RINGING, incoming.state.value?.phase)
        assertFalse("still the ringing call's", line.take(Any()))
        assertTrue("the abandoned dial builds no session", engines.isEmpty())
    }

    @Test
    fun `a call the far end hung up does not hold the line, and leaving it does not end the next one`() = callTest {
        // ⛔ TWO HALVES. The dead call's screen waits for the user, so a line held until they come back
        // would drop every ring; and its own hang-up, pressed late, must not reach the new call's
        // connection, because Telecom does not ask whose end it is told of.
        dial()
        runCurrent()
        engines.single().emitConnection(CallConnectionState.Disconnected("ROOM_DELETED"))
        runCurrent()
        assertEquals("disconnected", telecom.calls.last())

        ring()
        assertEquals(IncomingCallPhase.RINGING, incoming.state.value?.phase)
        dialer.hangUp {}
        runCurrent()

        assertEquals("the ring is the last thing Telecom heard", "incoming", telecom.calls.last())
        assertFalse("and it still holds the line", line.take(Any()))
    }

    @Test
    fun `the last call's room closing late does not touch the next dial`() = callTest {
        dial()
        runCurrent()
        val lastRoom = CompletableDeferred<Unit>().also { closing = it }
        dialer.hangUp {}
        runCurrent()
        dialer.clearEndedCall()
        val answer = CompletableDeferred<Unit>().also { dialling = it }
        dial()
        runCurrent()

        lastRoom.complete(Unit)
        runCurrent()

        assertFalse("the new dial still holds the line", line.take(Any()))
        assertEquals(CallPhase.DIALING, dialer.state.value.call?.phase)
        answer.complete(Unit)
        runCurrent()
    }

    @Test
    fun `an answered call whose room closes on its own is over, and lets the user dial`() = callTest {
        ring()
        incoming.answer()
        runCurrent()
        assertEquals(IncomingCallPhase.IN_CALL, incoming.state.value?.phase)

        engines.single().emitConnection(CallConnectionState.Disconnected("ROOM_DELETED"))
        runCurrent()

        assertEquals(IncomingCallPhase.ENDED, incoming.state.value?.phase)
        assertEquals("its engine is freed", 1, engines.single().releases)
        dial()
        runCurrent()
        assertEquals(1, api.dialRequests.size)
        assertEquals(CallPhase.RINGING, dialer.state.value.call?.phase)
    }

    @Test
    fun `a call whose join failed does not hold the line either`() = callTest {
        prepare = { it.connectFailure = IllegalStateException("no route") }
        dial()
        runCurrent()
        assertEquals(CallPhase.FAILED, dialer.state.value.call?.phase)

        ring()
        dialer.hangUp {}
        runCurrent()

        assertEquals("incoming", telecom.calls.last())
    }

    @Test
    fun `a placed call whose microphone failed stays up, holds the line and can be heard later`() = callTest {
        prepare = { it.microphoneFailure = IllegalStateException("publisher is not configured yet!") }
        dial()
        runCurrent()

        assertEquals(CallPhase.RINGING, dialer.state.value.call?.phase)
        assertEquals(true, dialer.state.value.call?.unheard)
        ring()
        assertNull("still one call at a time", incoming.state.value)

        engines.single().microphoneFailure = null
        dialer.retryMicrophone()
        runCurrent()
        assertEquals(true, dialer.state.value.call?.micEnabled)
        assertEquals(false, dialer.state.value.call?.unheard)
        assertEquals("dialled once", 1, api.dialRequests.size)
    }

    @Test
    fun `an answered call whose microphone failed stays up and says so`() = callTest {
        prepare = { it.microphoneFailure = IllegalStateException("publisher is not configured yet!") }
        ring()
        incoming.answer()
        runCurrent()

        assertEquals(IncomingCallPhase.IN_CALL, incoming.state.value?.phase)
        assertEquals(true, incoming.state.value?.call?.unheard)
        assertFalse("the line is taken", line.take(Any()))
    }

    @Test
    fun `allowing the microphone with no call placed does nothing`() = callTest {
        dialer.retryMicrophone()
        incoming.retryMicrophone()
        runCurrent()

        assertTrue(engines.isEmpty())
    }

    @Test
    fun `a call that starts ringing over the microphone question stops the dial`() = callTest {
        dialer.onEntryChange("+14165550100")
        dialer.onDial()
        ring()

        dialer.onMicrophonePermissionResult(granted = true)
        runCurrent()

        assertTrue("nobody else is rung", api.dialRequests.isEmpty())
        assertNull(dialer.state.value.call)
        assertEquals(IncomingCallPhase.RINGING, incoming.state.value?.phase)

        incoming.decline()
        runCurrent()
        dial()
        runCurrent()
        assertEquals("the line is free again", 1, api.dialRequests.size)
    }
}
