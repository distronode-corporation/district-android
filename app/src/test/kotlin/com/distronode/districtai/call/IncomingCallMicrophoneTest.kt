// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import com.distronode.districtai.core.data.InboundCallRepository
import com.distronode.districtai.core.media.CallEngineFactory
import com.distronode.districtai.core.model.CallAnswerResponse
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import com.distronode.districtai.push.RecordingPushNotifier
import com.distronode.districtai.ui.dialer.FakeTelecomBridge
import com.distronode.districtai.ui.rooms.FakeCallEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/**
 * The microphone of an answered call that joined without one: which call it comes on in, and that it
 * waits for the service.
 *
 * ⚠️ A CLASS OF ITS OWN, WITH A COPIED HARNESS, for the reason [IncomingCallDeclineTest] gives. Every
 * call has its own engine here, so that a microphone turned on in the wrong call shows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IncomingCallMicrophoneTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    private val controllerScope = CoroutineScope(dispatcher)
    private val engineScope = CoroutineScope(dispatcher)

    /** A service whose answer to the claim the test chooses, and can hold back with [gate]. */
    private class ClaimingHost : ForegroundCallHost {
        var gives = true
        var gate: CompletableDeferred<Unit>? = null
        var claims = 0

        override fun setCallActive(active: Boolean) = Unit

        override suspend fun claimMicrophone(): Boolean {
            claims++
            gate?.await()
            return gives
        }
    }

    private inner class Harness {
        val api = FakeDistrictApi().apply {
            pushApi.answerResult = ApiResult.Success(
                CallAnswerResponse(success = true, url = "wss://media.example", token = "jwt", roomName = "room"),
            )
        }
        val telecom = FakeTelecomBridge()
        val host = ClaimingHost()
        val engines = mutableListOf<FakeCallEngine>()
        var microphoneRefused = true
        val controller = IncomingCallController(
            repository = InboundCallRepository(api),
            surfaces = IncomingCallSurfaces(
                telecom = telecom,
                notifier = RecordingPushNotifier(),
                sessions = InboundCallSessionFactory(
                    engineFactory = CallEngineFactory {
                        FakeCallEngine().also {
                            it.microphoneRefused = microphoneRefused
                            engines += it
                        }
                    },
                    telecom = telecom,
                    engineScopeFactory = { engineScope },
                    tickMillis = 1_000L,
                ),
                foreground = host,
                ringer = RecordingRinger(),
                line = CallLine(),
            ),
            scope = controllerScope,
            ringTimeoutMillis = 30_000L,
        )

        val call get() = controller.state.value?.call

        /** The microphone is allowed from now on, as in the app's settings. */
        fun allow() {
            microphoneRefused = false
            engines.forEach { it.microphoneRefused = false }
        }
    }

    private fun callTest(body: suspend TestScope.(Harness) -> Unit) = runTest {
        val harness = Harness()
        try {
            body(harness)
        } finally {
            harness.controller.hangUp()
            runCurrent()
            controllerScope.cancel()
            engineScope.cancel()
        }
    }

    private fun TestScope.answer(h: Harness, callId: String) {
        h.controller.onIncomingCall("ws-1", callId)
        h.controller.answer()
        runCurrent()
        assertEquals(IncomingCallPhase.IN_CALL, h.controller.state.value?.phase)
    }

    private fun TestScope.comeBack(h: Harness) {
        h.controller.retryMicrophone()
        runCurrent()
    }

    /** The first call ends while the person is in the settings. */
    private fun TestScope.firstCallEnds(h: Harness) {
        answer(h, "CA1")
        h.controller.hangUp()
        runCurrent()
        h.controller.dismiss()
    }

    @Test
    fun `a call answered after the first one ended gets its sound when the person is back`() = callTest { h ->
        firstCallEnds(h)
        answer(h, "CA2")
        assertEquals(true, h.call?.unheard)

        h.allow()
        comeBack(h)

        assertEquals(true, h.call?.micEnabled)
        assertEquals(false, h.call?.unheard)
        assertEquals("the call that ended is left alone", 1, h.engines[0].calls.count { it == "mic:true" })
        assertEquals(2, h.engines[1].calls.count { it == "mic:true" })
    }

    @Test
    fun `a call answered after the first one ended and then muted stays muted when the person is back`() =
        callTest { h ->
            firstCallEnds(h)
            h.allow()
            answer(h, "CA2")
            h.controller.toggleMicrophone()
            runCurrent()
            assertEquals(false, h.call?.micEnabled)

            comeBack(h)

            assertEquals(false, h.call?.micEnabled)
            assertEquals(1, h.engines[1].calls.count { it == "mic:true" })
            assertEquals("nothing to ask the service for", 0, h.host.claims)
        }

    @Test
    fun `without the service's microphone type the notice stays, and the next return tries again`() =
        callTest { h ->
            answer(h, "CA1")
            h.allow()
            h.host.gives = false

            comeBack(h)

            assertEquals(true, h.call?.unheard)
            assertEquals(false, h.call?.micEnabled)
            assertEquals("the join's own only", 1, h.engines[0].calls.count { it == "mic:true" })

            h.host.gives = true
            comeBack(h)

            assertEquals(true, h.call?.micEnabled)
            assertEquals(false, h.call?.unheard)
            assertEquals(2, h.host.claims)
        }

    @Test
    fun `the service is asked once at a time`() = callTest { h ->
        answer(h, "CA1")
        h.allow()
        h.host.gate = CompletableDeferred()

        comeBack(h)
        comeBack(h)
        assertEquals(1, h.host.claims)

        h.host.gate?.complete(Unit)
        runCurrent()
        assertEquals(true, h.call?.micEnabled)
    }

    @Test
    fun `an answer from the service after the hang-up turns nothing on, and the next call can ask`() =
        callTest { h ->
            answer(h, "CA1")
            val gate = CompletableDeferred<Unit>()
            h.host.gate = gate
            comeBack(h)

            h.controller.hangUp()
            gate.complete(Unit)
            runCurrent()

            assertEquals(1, h.engines[0].calls.count { it == "mic:true" })
            h.controller.dismiss()
            assertNull(h.controller.state.value)

            h.host.gate = null
            answer(h, "CA2")
            h.allow()
            comeBack(h)
            assertNotNull(h.call)
            assertEquals(true, h.call?.micEnabled)
        }

    @Test
    fun `a claim still waiting when its call ends does not hold up the next call`() = callTest { h ->
        answer(h, "CA1")
        // ⚠️ The service never answers this one, as when the platform dropped the start.
        h.host.gate = CompletableDeferred()
        comeBack(h)
        h.controller.hangUp()
        runCurrent()
        h.controller.dismiss()

        h.host.gate = null
        answer(h, "CA2")
        h.allow()
        comeBack(h)

        assertEquals("asked again, for this call", 2, h.host.claims)
        assertEquals(true, h.call?.micEnabled)
        assertEquals("the call that ended is left alone", 1, h.engines[0].calls.count { it == "mic:true" })
    }
}
