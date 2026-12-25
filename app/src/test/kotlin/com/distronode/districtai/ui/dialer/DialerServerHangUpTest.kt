// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.dialer

import androidx.lifecycle.ViewModelStore
import com.distronode.districtai.call.NetworkReturn
import com.distronode.districtai.core.data.CallControlRepository
import com.distronode.districtai.core.data.CallsRepository
import com.distronode.districtai.core.data.DialRepository
import com.distronode.districtai.core.data.NumbersRepository
import com.distronode.districtai.core.data.HangUpOutcome
import com.distronode.districtai.core.media.CallConnectionState
import com.distronode.districtai.core.media.CallEngine
import com.distronode.districtai.core.media.CallEngineFactory
import com.distronode.districtai.core.model.CallHangUpResponse
import com.distronode.districtai.core.model.DialResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.DialRequest
import com.distronode.districtai.ui.rooms.FakeCallEngine
import com.distronode.districtai.ui.rooms.FakeCallEngineFactory
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.core.network.testing.FakeCallControlApi
import org.junit.Rule
import com.distronode.districtai.core.network.testing.MainDispatcherRule

/**
 * Ending the CARRIER leg, which is the half `Room.disconnect()` cannot do.
 *
 * ⛔ THE FAILURE THIS EXISTS FOR IS A BILL, NOT AN ERROR. An End button that disconnects only the
 * operator's own LiveKit participant leaves the SIP leg up, so the room outlives the operator and
 * the carrier leg runs on: carrier records show calls ended in under a second each billed roughly
 * 90 seconds, with nothing failing and nothing logged. Against a real callee the phone keeps
 * RINGING after the app has said "call ended".
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DialerServerHangUpTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    private lateinit var engineScope: CoroutineScope

    /** ⚠️ Offline until a test completes it. */
    private val connection = CompletableDeferred<Unit>()
    private var networkReturn = NetworkReturn { connection.await() }

    private val telecom = FakeTelecomBridge()

    private val callControlApi = FakeCallControlApi()

    @Before
    fun setUp() {
        engineScope = CoroutineScope(dispatcher)
    }

    @After
    fun tearDown() {
        engineScope.cancel()
    }

    private val placed = DialResponse(
        success = true,
        callId = "CA0123456789abcdef0123456789abcdef",
        roomName = "direct_ws-1-CA0123456789abcdef0123456789abcdef",
        token = "jwt-dial",
        url = "wss://livekit.test",
    )

    private fun api(dial: ApiResult<DialResponse> = ApiResult.Success(placed)) =
        FakeDistrictApi().apply {
            dialResult = dial
            callsResult = ApiResult.Success(emptyList())
        }

    private fun viewModel(
        api: FakeDistrictApi = api(),
        factory: CallEngineFactory = FakeCallEngineFactory(),
    ) = DialerViewModel(
        dialRepository = DialRepository(api),
        callsRepository = CallsRepository(api),
        callControl = CallControlRepository(callControlApi),
        networkReturn = networkReturn,
        sessions = SoftphoneSessionFactory(
            engineFactory = factory,
            telecom = telecom,
            // ⚠️ One per call, as in production: ending a call cancels its scope.
            engineScopeFactory = { CoroutineScope(dispatcher) },
            tickMillis = TICK,
        ),
        numbers = NumbersRepository(api),
        countryMemory = FakeDialerCountryMemory(),
        workspaceId = "ws-1",
        role = WorkspaceRole.AGENCY,
        serverHangUpScope = engineScope,
    )

    private fun DialerViewModel.dial() {
        onEntryChange("+14165550100")
        onDial()
        onMicrophonePermissionResult(granted = true)
    }

    @Test
    fun `hanging up a live call asks the server to end the carrier leg`() = runTest {
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()

        vm.hangUp {}
        advanceUntilIdle()

        assertEquals(listOf("ws-1" to placed.callId), callControlApi.hangUps)
    }

    @Test
    fun `the call id comes from the dial response and is not derived from the room name`() =
        runTest {
            // ⛔ `Call.callSid`, NOT A ROOM NAME. The room is `direct_<workspaceId>-<callSid>` and
            // the route matches on the callSid alone; sending the room name would 404 on every
            // hang-up while the app reported a clean end.
            val vm = viewModel()
            vm.dial()
            advanceUntilIdle()

            vm.hangUp {}
            advanceUntilIdle()

            assertEquals(placed.callId, callControlApi.hangUps.single().second)
        }

    @Test
    fun `a second hang-up spends no second request`() = runTest {
        // ⚠️ THE ROUTE IS IDEMPOTENT, so a second send would be SAFE — and it would still be wrong:
        // it would spend a request on behalf of a call nobody is on.
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()

        vm.hangUp {}
        vm.hangUp {}
        advanceUntilIdle()

        assertEquals(1, callControlApi.hangUps.size)
    }

    @Test
    fun `each call in a row ends its own carrier leg`() = runTest {
        // ⛔ THE BUG THIS PINS: the once-only latch belonged to the screen, which outlives a call, so
        // only the first call was ever hung up at the carrier.
        val api = api()
        val vm = viewModel(api)
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        advanceUntilIdle()
        vm.clearEndedCall()

        api.dialResult = ApiResult.Success(placed.copy(callId = SECOND_CALL))
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        vm.hangUp {}
        advanceUntilIdle()

        assertEquals(listOf("ws-1" to placed.callId, "ws-1" to SECOND_CALL), callControlApi.hangUps)
    }

    @Test
    fun `a later call hung up before its dial answers ends that call and not the last one`() = runTest {
        // ⚠️ THE FIRST CALL'S ID MUST BE GONE TOO: found here, it would take the latch, and the
        // answer to this dial would then have nothing left to send.
        val api = api()
        val vm = viewModel(api)
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        advanceUntilIdle()
        vm.clearEndedCall()

        api.dialResult = ApiResult.Success(placed.copy(callId = SECOND_CALL))
        vm.dial()
        vm.hangUp {}
        advanceUntilIdle()

        assertEquals(listOf("ws-1" to placed.callId, "ws-1" to SECOND_CALL), callControlApi.hangUps)
    }

    @Test
    fun `a hang-up during a dial that is then refused does not drop the next call`() = runTest {
        // ⛔ THE BUG THIS PINS: "hung up while dialling" was cleared only by a dial that succeeded, so
        // the call placed after a refused one was treated as abandoned while the callee's phone rang.
        val api = api(dial = ApiResult.NetworkFailure(IOException("offline")))
        val factory = FakeCallEngineFactory()
        val vm = viewModel(api, factory)
        vm.dial()
        vm.hangUp {}
        advanceUntilIdle()

        api.dialResult = ApiResult.Success(placed)
        vm.dial()
        advanceUntilIdle()

        assertEquals(CallPhase.RINGING, vm.state.value.call?.phase)
        assertTrue(factory.engine.calls.any { it.startsWith("connect:") })
        assertTrue("nobody hung this call up", callControlApi.hangUps.isEmpty())
        vm.hangUp {}
        advanceUntilIdle()
    }

    @Test
    fun `a hang-up while the room is being joined does not drop the next call`() = runTest {
        // ⚠️ THE DIAL HAS ANSWERED BY NOW, but the attempt runs until the join ends, so this hang-up
        // is marked as one during a dial as well.
        val gate = CompletableDeferred<Unit>()
        val api = api()
        var joins = 0
        val vm = viewModel(
            api,
            CallEngineFactory {
                val engine = FakeCallEngine()
                object : CallEngine by engine {
                    override suspend fun connect(url: String, token: String, e2eeKeyBase64: String?) {
                        joins += 1
                        if (joins == 1) gate.await()
                        engine.connect(url, token, e2eeKeyBase64)
                    }
                }
            },
        )
        vm.dial()
        runCurrent()
        vm.hangUp {}
        gate.complete(Unit)
        advanceUntilIdle()
        vm.clearEndedCall()

        api.dialResult = ApiResult.Success(placed.copy(callId = SECOND_CALL))
        vm.dial()
        advanceUntilIdle()

        assertEquals(CallPhase.RINGING, vm.state.value.call?.phase)
        assertEquals("only the first call was hung up", listOf("ws-1" to placed.callId), callControlApi.hangUps)
        vm.hangUp {}
        advanceUntilIdle()
    }

    @Test
    fun `a hang-up before any call was placed sends nothing`() = runTest {
        // ⚠️ THERE IS NO `callId` TO SEND. The keypad's End is reachable with no call in flight.
        val vm = viewModel()
        advanceUntilIdle()

        vm.hangUp {}
        advanceUntilIdle()

        assertTrue(callControlApi.hangUps.isEmpty())
    }

    @Test
    fun `a dial that lands AFTER the operator hung up still ends the carrier leg`() = runTest {
        // ⛔ THE CASE THE WHOLE DESIGN IS SHAPED AROUND, AND IT IS THE COMMON ONE. `calls/dial`
        // writes the row and instructs the carrier BEFORE it answers, so a response that has not
        // arrived may already be ringing somebody — and an operator who misdials hangs up in well
        // under a second. Discarding that response would throw away the only callId this client
        // will ever hold, and the phone at the far end would go on ringing.
        val factory = FakeCallEngineFactory()
        val vm = viewModel(factory = factory)

        vm.dial()
        // ⚠️ NOT advanced: the dial is still in flight, which is the whole point.
        vm.hangUp {}
        advanceUntilIdle()

        assertEquals(listOf("ws-1" to placed.callId), callControlApi.hangUps)
        // ⛔ AND NO SESSION IS BUILT. A call screen back on top of a call the operator already
        // ended would be worse than the bill.
        assertEquals(null, vm.state.value.call)
    }

    @Test
    fun `leaving the screen while the dial is in flight still ends the carrier leg, once`() = runTest {
        // ⛔ THE BUG THIS PINS: clearing the screen cancelled the dial, its answer with the call id was
        // thrown away, and the other phone went on ringing.
        val answer = CompletableDeferred<Unit>()
        val api = object : FakeDistrictApi() {
            override suspend fun dial(request: DialRequest): ApiResult<DialResponse> {
                answer.await()
                return super.dial(request)
            }
        }.apply {
            dialResult = ApiResult.Success(placed)
            callsResult = ApiResult.Success(emptyList())
        }
        val factory = FakeCallEngineFactory()
        val vm = viewModel(api, factory)
        val store = ViewModelStore().apply { put("dialer", vm) }
        vm.dial()
        runCurrent()

        store.clear()
        runCurrent()
        assertTrue("there is no id to send yet", callControlApi.hangUps.isEmpty())
        answer.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("ws-1" to placed.callId), callControlApi.hangUps)
        assertTrue("nobody joins the room", factory.engine.calls.isEmpty())
    }

    @Test
    fun `a call this device could not join is ended at the carrier, once`() = runTest {
        // ⚠️ BEFORE THE OPERATOR PRESSES ANYTHING: the failed call stays on screen for as long as they
        // like, and the other phone would ring all that time.
        val factory = FakeCallEngineFactory()
        factory.engine.connectFailure = IOException("no route")
        val vm = viewModel(factory = factory)
        vm.dial()
        advanceUntilIdle()
        assertEquals(CallPhase.FAILED, vm.state.value.call?.phase)
        assertEquals(listOf("ws-1" to placed.callId), callControlApi.hangUps)

        vm.hangUp {}
        advanceUntilIdle()

        assertEquals(1, callControlApi.hangUps.size)
    }

    @Test
    fun `a call that loses its room for good is ended at the carrier, once`() = runTest {
        // ⚠️ BEFORE THE OPERATOR PRESSES ANYTHING, as for a call that could not join: the other phone
        // may still be on it.
        val factory = FakeCallEngineFactory()
        val vm = viewModel(factory = factory)
        vm.dial()
        advanceUntilIdle()

        factory.engine.emitConnection(CallConnectionState.Reconnecting)
        advanceUntilIdle()
        factory.engine.emitConnection(CallConnectionState.Connected)
        advanceUntilIdle()
        assertTrue("a drop that comes back ends nothing", callControlApi.hangUps.isEmpty())

        factory.engine.emitConnection(CallConnectionState.Disconnected())
        advanceUntilIdle()
        assertEquals(CallPhase.ENDED, vm.state.value.call?.phase)
        assertEquals(listOf("ws-1" to placed.callId), callControlApi.hangUps)

        vm.hangUp {}
        advanceUntilIdle()
        assertEquals(1, callControlApi.hangUps.size)
    }

    @Test
    fun `a request that fails with the connection is sent again when the person ends the call`() = runTest {
        // ⛔ THE COMMON CASE: the room is lost because the device is offline, so the request sent at
        // once fails too, and the other phone would stay on the call.
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        val factory = FakeCallEngineFactory()
        val vm = viewModel(factory = factory)
        vm.dial()
        advanceUntilIdle()
        factory.engine.emitConnection(CallConnectionState.Disconnected())
        advanceUntilIdle()
        // ⚠️ Nothing is sent again by itself, also when the ended call changes on screen.
        vm.toggleSpeaker()
        advanceUntilIdle()
        assertEquals(1, callControlApi.hangUps.size)

        vm.hangUp {}
        advanceUntilIdle()
        assertEquals(2, callControlApi.hangUps.size)

        callControlApi.result = ApiResult.Success(CallHangUpResponse(success = true, ended = true))
        vm.clearEndedCall()
        advanceUntilIdle()
        assertEquals(List(3) { "ws-1" to placed.callId }, callControlApi.hangUps)

        // ⚠️ And once it is answered, leaving sends nothing more.
        vm.hangUp {}
        advanceUntilIdle()
        assertEquals(3, callControlApi.hangUps.size)
    }

    @Test
    fun `leaving while the request is on its way sends it again only if it fails`() = runTest {
        val factory = FakeCallEngineFactory()
        val vm = viewModel(factory = factory)
        val store = ViewModelStore().apply { put("dialer", vm) }
        vm.dial()
        advanceUntilIdle()
        val answer = CompletableDeferred<Unit>()
        callControlApi.gate = answer
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        factory.engine.emitConnection(CallConnectionState.Disconnected())
        runCurrent()

        store.clear()
        runCurrent()
        assertEquals("the first is still on its way", 1, callControlApi.hangUps.size)
        answer.complete(Unit)
        advanceUntilIdle()

        assertEquals("one more for the person, and no loop", 2, callControlApi.hangUps.size)
    }

    @Test
    fun `a request that fails with the connection is sent by itself when it is back, three times at most`() = runTest {
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        val factory = FakeCallEngineFactory()
        val vm = viewModel(factory = factory)
        val store = ViewModelStore().apply { put("dialer", vm) }
        vm.dial()
        advanceUntilIdle()
        factory.engine.emitConnection(CallConnectionState.Disconnected())
        runCurrent()
        // ⚠️ The person has left for good, so nobody but the app can send it.
        store.clear()
        runCurrent()
        assertEquals(2, callControlApi.hangUps.size)

        advanceTimeBy(LATER)
        runCurrent()
        assertEquals("nothing while it is offline", 2, callControlApi.hangUps.size)

        connection.complete(Unit)
        advanceUntilIdle()
        assertEquals("three more, each failing", List(5) { "ws-1" to placed.callId }, callControlApi.hangUps)
    }

    @Test
    fun `a network Android still calls working does not use up the repeats at once`() = runTest {
        // ⛔ A WEAK SIGNAL: the wait ends at once and nothing gets through. A single repeat was spent on
        // that, and nothing was sent when the connection really came back.
        connection.complete(Unit)
        callControlApi.result = ApiResult.NetworkFailure(IOException("no route"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        runCurrent()
        assertEquals("not again at once", 1, callControlApi.hangUps.size)

        advanceTimeBy(LATER)
        runCurrent()
        assertEquals("the first repeat found nothing either", 2, callControlApi.hangUps.size)

        callControlApi.result = ApiResult.Success(CallHangUpResponse(success = true, ended = true))
        advanceUntilIdle()
        assertEquals("the second one is answered, and the last", 3, callControlApi.hangUps.size)
        assertEquals(HangUpOutcome.Ended, vm.lastServerHangUp)
    }

    @Test
    fun `a refusal on a repeat is the last one`() = runTest {
        connection.complete(Unit)
        callControlApi.result = ApiResult.NetworkFailure(IOException("no route"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        runCurrent()

        callControlApi.result = ApiResult.Forbidden("signed out")
        advanceUntilIdle()
        assertEquals(2, callControlApi.hangUps.size)
    }

    @Test
    fun `a repeat that is due while the person's own request is on its way waits for that one`() = runTest {
        connection.complete(Unit)
        callControlApi.result = ApiResult.NetworkFailure(IOException("no route"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        runCurrent()
        val answer = CompletableDeferred<Unit>()
        callControlApi.gate = answer
        vm.hangUp {}
        advanceTimeBy(LATER)
        runCurrent()
        assertEquals("theirs, and no second one beside it", 2, callControlApi.hangUps.size)

        callControlApi.result = ApiResult.Success(CallHangUpResponse(success = true, ended = true))
        answer.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, callControlApi.hangUps.size)
    }

    @Test
    fun `a platform that cannot say when the network is back costs only the repeats`() = runTest {
        // ⛔ IT ANSWERS BY THROWING, in a scope with no handler: uncaught, that closes the app.
        networkReturn = NetworkReturn { throw SecurityException("no callback for this app") }
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        advanceUntilIdle()
        assertEquals("nothing by itself", 1, callControlApi.hangUps.size)

        callControlApi.result = ApiResult.Success(CallHangUpResponse(success = true, ended = true))
        vm.hangUp {}
        advanceUntilIdle()
        assertEquals("the person still can", 2, callControlApi.hangUps.size)
        assertEquals(HangUpOutcome.Ended, vm.lastServerHangUp)
    }

    @Test
    fun `the repeat still ends its own call after another one is placed`() = runTest {
        val api = api()
        val vm = viewModel(api)
        vm.dial()
        advanceUntilIdle()
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        vm.hangUp {}
        runCurrent()
        vm.clearEndedCall()
        runCurrent()
        callControlApi.hangUps.clear()

        callControlApi.result = ApiResult.Success(CallHangUpResponse(success = true, ended = true))
        api.dialResult = ApiResult.Success(placed.copy(callId = SECOND_CALL))
        vm.dial()
        runCurrent()
        connection.complete(Unit)
        advanceTimeBy(LATER)
        runCurrent()
        assertEquals(listOf("ws-1" to placed.callId), callControlApi.hangUps)

        vm.hangUp {}
        advanceUntilIdle()
        assertEquals(listOf("ws-1" to placed.callId, "ws-1" to SECOND_CALL), callControlApi.hangUps)
    }

    @Test
    fun `the repeats end with the session that placed the call`() = runTest {
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        runCurrent()
        assertEquals(1, callControlApi.hangUps.size)

        // ⚠️ Changed while the repeat waits for the connection.
        callControlApi.session += 1
        connection.complete(Unit)
        advanceUntilIdle()
        assertEquals("nothing by itself any more", 1, callControlApi.hangUps.size)

        callControlApi.result = ApiResult.Success(CallHangUpResponse(success = true, ended = true))
        vm.hangUp {}
        advanceUntilIdle()
        assertEquals("the person still can", 2, callControlApi.hangUps.size)
        assertEquals(HangUpOutcome.Ended, vm.lastServerHangUp)
    }

    @Test
    fun `a press that waits for a repeat belongs to the session it was made in`() = runTest {
        connection.complete(Unit)
        callControlApi.result = ApiResult.NetworkFailure(IOException("no route"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        runCurrent()
        val answer = CompletableDeferred<Unit>()
        callControlApi.gate = answer
        advanceTimeBy(LATER)
        runCurrent()
        assertEquals("the repeat is on its way", 2, callControlApi.hangUps.size)

        vm.hangUp {}
        callControlApi.session += 1
        answer.complete(Unit)
        advanceUntilIdle()
        assertEquals("the press waited, and its session is over", 2, callControlApi.hangUps.size)
    }

    @Test
    fun `a session that ends between two repeats stops the next one`() = runTest {
        connection.complete(Unit)
        callControlApi.result = ApiResult.NetworkFailure(IOException("no route"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        advanceTimeBy(LATER)
        runCurrent()
        assertEquals("the first repeat was still in it", 2, callControlApi.hangUps.size)

        callControlApi.session += 1
        advanceUntilIdle()
        assertEquals(2, callControlApi.hangUps.size)
    }

    @Test
    fun `a session that ends while the dial is on its way gets no repeats`() = runTest {
        connection.complete(Unit)
        callControlApi.result = ApiResult.NetworkFailure(IOException("no route"))
        val api = object : FakeDistrictApi() {
            override suspend fun dial(request: DialRequest): ApiResult<DialResponse> {
                callControlApi.session += 1
                return super.dial(request)
            }
        }.apply {
            dialResult = ApiResult.Success(placed)
            callsResult = ApiResult.Success(emptyList())
        }
        val vm = viewModel(api)
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        advanceUntilIdle()
        assertEquals("the person's own, and no more", 1, callControlApi.hangUps.size)
    }

    @Test
    fun `a repeat the connection comes too late for is dropped`() = runTest {
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        // ⚠️ Runs the ten minutes out.
        advanceUntilIdle()
        connection.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, callControlApi.hangUps.size)
    }

    @Test
    fun `a refusal is not repeated by itself`() = runTest {
        connection.complete(Unit)
        callControlApi.result = ApiResult.Forbidden("signed out")
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()
        vm.hangUp {}
        advanceUntilIdle()
        assertEquals("a refusal stays one", 1, callControlApi.hangUps.size)
    }

    @Test
    fun `a call nobody heard, lost for good, is ended at the carrier like any other`() = runTest {
        // ⚠️ THE TWO FAULTS TOGETHER: the microphone is refused, so the call goes on unheard, and then the
        // room is lost.
        val factory = FakeCallEngineFactory()
        factory.engine.microphoneRefused = true
        val vm = viewModel(factory = factory)
        vm.dial()
        advanceUntilIdle()
        assertTrue("an unheard call goes on", callControlApi.hangUps.isEmpty())
        assertEquals(false, vm.state.value.call?.isOver)

        factory.engine.emitConnection(CallConnectionState.Disconnected())
        advanceUntilIdle()
        assertEquals(CallPhase.ENDED, vm.state.value.call?.phase)
        assertEquals(listOf("ws-1" to placed.callId), callControlApi.hangUps)

        // ⛔ The microphone allowed now has no call to come on in.
        val before = factory.engine.calls.toList()
        factory.engine.microphoneRefused = false
        vm.retryMicrophone()
        advanceUntilIdle()
        assertEquals(before, factory.engine.calls)
        assertEquals(1, callControlApi.hangUps.size)
    }

    @Test
    fun `a request that fails late says nothing about the next call`() = runTest {
        val api = api()
        val vm = viewModel(api)
        vm.dial()
        advanceUntilIdle()
        val answer = CompletableDeferred<Unit>()
        callControlApi.gate = answer
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        vm.hangUp {}
        runCurrent()
        vm.clearEndedCall()

        api.dialResult = ApiResult.Success(placed.copy(callId = SECOND_CALL))
        vm.dial()
        runCurrent()
        answer.complete(Unit)
        advanceUntilIdle()
        // ⚠️ Closing the summary asked for the first call again, and it is still that call's own request.
        val first = List(2) { "ws-1" to placed.callId }
        assertEquals("nobody hung the second call up", first, callControlApi.hangUps)

        vm.hangUp {}
        advanceUntilIdle()
        assertEquals(first + ("ws-1" to SECOND_CALL), callControlApi.hangUps)
    }

    @Test
    fun `a refused dial leaves nothing to hang up`() = runTest {
        // ⚠️ ONLY A PLACED CALL CARRIES AN ID. A refusal means no call reached the carrier, so
        // there is nothing to end.
        val vm = viewModel(api(dial = ApiResult.Forbidden("viewers may not dial")))
        vm.dial()
        advanceUntilIdle()

        vm.hangUp {}
        advanceUntilIdle()

        assertTrue(callControlApi.hangUps.isEmpty())
    }

    @Test
    fun `a failed carrier hang-up is recorded and never shown`() = runTest {
        // ⛔ BY THE TIME THIS IS SENT THE CALL IS OVER LOCALLY and the operator is looking at a
        // summary. An error over it would report a failure for a call that ended correctly from
        // their point of view — so the outcome is a diagnostic, not a refusal on screen.
        callControlApi.result = ApiResult.NetworkFailure(IOException("offline"))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()

        vm.hangUp {}
        advanceUntilIdle()

        assertTrue(vm.lastServerHangUp is HangUpOutcome.NotEnded)
        assertEquals(null, vm.state.value.refusal)
    }

    @Test
    fun `an already-ended call is a success rather than a fault`() = runTest {
        // ⚠️ `ended: false` MEANS NO DEPLOYMENT HELD THE ROOM: the callee hung up, the room emptied,
        // or a previous hangup already ran.
        callControlApi.result =
            ApiResult.Success(CallHangUpResponse(success = true, ended = false))
        val vm = viewModel()
        vm.dial()
        advanceUntilIdle()

        vm.hangUp {}
        advanceUntilIdle()

        assertEquals(HangUpOutcome.AlreadyEnded, vm.lastServerHangUp)
    }

    private companion object {
        const val TICK = 1000L

        /** Past the pause before the first repeat, and short of the second. */
        const val LATER = 10_000L
        const val SECOND_CALL = "CAfedcba9876543210fedcba9876543210"
    }
}
