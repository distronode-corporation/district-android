// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.incoming

import android.Manifest
import android.app.Application
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.R
import com.distronode.districtai.call.CallLine
import com.distronode.districtai.call.IncomingCallController
import com.distronode.districtai.call.IncomingCallPhase
import com.distronode.districtai.call.IncomingCallSurfaces
import com.distronode.districtai.call.RecordingRinger
import com.distronode.districtai.call.InboundCallSessionFactory
import com.distronode.districtai.core.data.InboundCallRepository
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.media.CallConnectionState
import com.distronode.districtai.core.media.CallEngineFactory
import com.distronode.districtai.core.model.CallAnswerResponse
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.push.RecordingPushNotifier
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import com.distronode.districtai.ui.ScriptedResultRegistry
import com.distronode.districtai.ui.dialer.FakeTelecomBridge
import com.distronode.districtai.ui.dialer.IN_CALL_ALLOW_MIC_DESCRIPTION
import com.distronode.districtai.ui.dialer.IN_CALL_DONE_DESCRIPTION
import com.distronode.districtai.ui.dialer.IN_CALL_MIC_DESCRIPTION
import com.distronode.districtai.ui.dialer.IN_CALL_UNHEARD_DESCRIPTION
import com.distronode.districtai.ui.rooms.FakeCallEngine
import com.distronode.districtai.ui.scheduling.admin.calendar.TestLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.str
import org.robolectric.Shadows.shadowOf

/**
 * The plumbing between the process-scoped call controller and the ringing screen.
 *
 * ⛔ ANSWER ASKS FOR THE MICROPHONE FIRST, FROM EITHER DOOR. The on-screen button and the
 * notification's Answer action both go through the permission request, and a denial still answers:
 * the user pressed Answer. What is asserted is the request made and the controller's phase after it.
 *
 * ⚠️ THE CONTROLLER RUNS ON AN `UnconfinedTestDispatcher`, so an answer's refusal (the fake API's
 * default) lands before the next assertion without any clock, and the ring timeout is a virtual
 * delay that never fires on its own. It is cancelled with the scope in [tearDown].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class IncomingCallHostTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher())
    private val api = FakeDistrictApi()
    private val telecom = FakeTelecomBridge()
    private val registry = ScriptedResultRegistry()
    private val engine = FakeCallEngine()
    private val owner = TestLifecycleOwner()
    private val app = shadowOf(ApplicationProvider.getApplicationContext<Application>())
    private val controller = controller()

    /** Its own line, so a second one is not busy with the first one's call. */
    private fun controller() = IncomingCallController(
        repository = InboundCallRepository(api),
        surfaces = IncomingCallSurfaces(
            telecom = telecom,
            notifier = RecordingPushNotifier(),
            sessions = InboundCallSessionFactory(CallEngineFactory { engine }, telecom),
            foreground = {},
            ringer = RecordingRinger(),
            line = CallLine(),
        ),
        scope = scope,
    )

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun render(shown: () -> IncomingCallController = { controller }) {
        owner.registry.currentState = Lifecycle.State.RESUMED
        composeRule.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides registry.owner,
                LocalLifecycleOwner provides owner,
            ) {
                DistrictTheme { IncomingCallHost(shown()) }
            }
        }
    }

    private fun ringing() {
        controller.onIncomingCall(workspaceId = "ws-1", callId = "CA1")
        composeRule.waitForIdle()
    }

    @Test
    fun `with no call, nothing is drawn`() {
        render()

        composeRule.onNodeWithTag(INCOMING_ROOT_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
        assertEquals(emptyList<Any?>(), registry.launched)
    }

    @Test
    fun `Answer asks for the microphone and then answers`() {
        render()
        ringing()
        composeRule.onNodeWithTag(INCOMING_ANSWER_DESCRIPTION).assertExists()

        composeRule.onNodeWithTag(INCOMING_ANSWER_DESCRIPTION).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf<Any?>(Manifest.permission.RECORD_AUDIO), registry.launched)
        assertEquals(listOf("CA1/ws-1"), api.pushApi.answerRequests)
        assertEquals(IncomingCallPhase.ENDED, controller.state.value?.phase)
    }

    @Test
    fun `a denied microphone still answers, because the user pressed Answer`() {
        registry.permissionGranted = false
        render()
        ringing()

        composeRule.onNodeWithTag(INCOMING_ANSWER_DESCRIPTION).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("CA1/ws-1"), api.pushApi.answerRequests)
    }

    // ── A call answered without a microphone ─────────────────────────────────────────────────

    private fun answerable() {
        api.pushApi.answerResult = ApiResult.Success(
            CallAnswerResponse(success = true, url = "wss://in", token = "jwt", roomName = "call_ws-1_CA1"),
        )
        render()
        ringing()
    }

    /** Answered with the microphone refused: the call is up, and [registry] has been asked once. */
    private fun unheardCall() {
        registry.permissionGranted = false
        engine.microphoneRefused = true
        answerable()
        tap(INCOMING_ANSWER_DESCRIPTION)
        assertEquals(IncomingCallPhase.IN_CALL, controller.state.value?.phase)
        assertSays(R.string.call_microphone_not_allowed)
    }

    private fun assertSays(message: Int) {
        composeRule.onNodeWithText(str(message)).assertExists()
    }

    private fun tap(tag: String) {
        composeRule.onNodeWithTag(tag).performClick()
        composeRule.waitForIdle()
    }

    /** What the person does in the settings, and coming back from them. */
    private fun comeBack(allowed: Boolean) {
        composeRule.runOnIdle {
            owner.registry.currentState = Lifecycle.State.STARTED
            if (allowed) {
                app.grantPermissions(Manifest.permission.RECORD_AUDIO)
                engine.microphoneRefused = false
            }
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        composeRule.waitForIdle()
    }

    private fun allow() {
        registry.permissionGranted = true
        engine.microphoneRefused = false
    }

    private fun assertHeard() {
        assertEquals(true, controller.state.value?.call?.micEnabled)
        composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertDoesNotExist()
        assertEquals("joined once", 1, engine.calls.count { it.startsWith("connect") })
        assertEquals("answered once", listOf("CA1/ws-1"), api.pushApi.answerRequests)
    }

    @Test
    fun `a microphone allowed during the call comes on in the same call`() {
        unheardCall()
        allow()

        tap(IN_CALL_ALLOW_MIC_DESCRIPTION)

        assertHeard()
        assertEquals(2, registry.launched.size)
    }

    @Test
    fun `two quick presses ask once`() {
        unheardCall()
        registry.holdPermission = true

        composeRule.onNodeWithTag(IN_CALL_ALLOW_MIC_DESCRIPTION).performClick()
        composeRule.onNodeWithTag(IN_CALL_MIC_DESCRIPTION).performClick()
        composeRule.waitForIdle()

        assertEquals("the answer's own and one more", 2, registry.launched.size)
    }

    @Test
    fun `a microphone refused again is allowed in the settings, and comes on when the person is back`() {
        unheardCall()
        tap(IN_CALL_ALLOW_MIC_DESCRIPTION)
        assertSays(R.string.call_microphone_blocked)

        tap(IN_CALL_ALLOW_MIC_DESCRIPTION)
        val opened = app.nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        assertEquals("package", opened.data?.scheme)
        assertEquals("no third question", 2, registry.launched.size)

        comeBack(allowed = false)
        composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertExists()
        assertEquals(1, engine.calls.count { it == "mic:true" })

        comeBack(allowed = true)
        assertHeard()
    }

    @Test
    fun `a microphone allowed in the settings comes on, without a question asked or a press first`() {
        unheardCall()

        comeBack(allowed = true)

        assertHeard()
        assertEquals("the answer's own", 1, registry.launched.size)
    }

    @Test
    fun `a microphone the person muted stays muted when they come back with it newly allowed`() {
        answerable()
        tap(INCOMING_ANSWER_DESCRIPTION)
        assertHeard()
        tap(IN_CALL_MIC_DESCRIPTION)
        assertEquals(false, controller.state.value?.call?.micEnabled)

        comeBack(allowed = true)

        assertEquals(false, controller.state.value?.call?.micEnabled)
        composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertDoesNotExist()
        assertEquals(1, engine.calls.count { it == "mic:true" })
    }

    @Test
    fun `a microphone that stays off although it is allowed is not blamed on the permission`() {
        app.grantPermissions(Manifest.permission.RECORD_AUDIO)
        engine.microphoneFailure = IllegalStateException("publisher is not configured yet!")
        answerable()
        tap(INCOMING_ANSWER_DESCRIPTION)
        assertSays(R.string.call_microphone_not_on)

        tap(IN_CALL_ALLOW_MIC_DESCRIPTION)
        assertSays(R.string.call_microphone_not_on)
        assertEquals("nothing left to ask", 1, registry.launched.size)

        engine.microphoneFailure = null
        tap(IN_CALL_ALLOW_MIC_DESCRIPTION)
        assertHeard()
    }

    @Test
    fun `a microphone allowed in answer to the question but still off is no longer blamed on it`() {
        unheardCall()
        registry.permissionGranted = true
        app.grantPermissions(Manifest.permission.RECORD_AUDIO)

        tap(IN_CALL_ALLOW_MIC_DESCRIPTION)

        assertSays(R.string.call_microphone_not_on)
    }

    @Test
    fun `a call that ends while the question is open stays ended when it is answered`() {
        unheardCall()
        registry.holdPermission = true
        tap(IN_CALL_ALLOW_MIC_DESCRIPTION)

        composeRule.runOnIdle { engine.emitConnection(CallConnectionState.Disconnected("ROOM_DELETED")) }
        composeRule.waitForIdle()
        allow()
        composeRule.runOnIdle { registry.answerQuestion() }
        composeRule.waitForIdle()

        assertEquals(IncomingCallPhase.ENDED, controller.state.value?.phase)
        assertEquals("the join's own only", 1, engine.calls.count { it == "mic:true" })
        composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertDoesNotExist()
        tap(IN_CALL_DONE_DESCRIPTION)
        assertNull(controller.state.value)
    }

    @Test
    fun `a call answered with the microphone allowed says nothing about it`() {
        answerable()
        tap(INCOMING_ANSWER_DESCRIPTION)

        assertHeard()
        assertEquals(1, registry.launched.size)
    }

    @Test
    fun `the notification's Answer goes through the same permission request, once`() {
        render()
        ringing()

        controller.requestAnswerFromNotification()
        composeRule.waitForIdle()

        assertEquals(listOf<Any?>(Manifest.permission.RECORD_AUDIO), registry.launched)
        assertFalse("the request is consumed so a recomposition cannot replay it", controller.answerRequested.value)
        assertEquals(listOf("CA1/ws-1"), api.pushApi.answerRequests)
    }

    @Test
    fun `Decline ends the ring without asking for anything, and Done clears the screen`() {
        render()
        ringing()

        composeRule.onNodeWithTag(INCOMING_DECLINE_DESCRIPTION).performClick()
        composeRule.waitForIdle()
        assertEquals(IncomingCallPhase.ENDED, controller.state.value?.phase)
        assertEquals(emptyList<Any?>(), registry.launched)
        assertEquals(emptyList<String>(), api.pushApi.answerRequests)

        composeRule.onNodeWithTag(INCOMING_DISMISS_DESCRIPTION).performClick()
        composeRule.waitForIdle()
        assertNull(controller.state.value)
        composeRule.onNodeWithTag(INCOMING_ROOT_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `with another controller, the screen's buttons and the return to the app are for its call`() {
        app.grantPermissions(Manifest.permission.RECORD_AUDIO)
        val shown = mutableStateOf(controller)
        render { shown.value }
        ringing()
        tap(INCOMING_DECLINE_DESCRIPTION)

        val next = controller()
        composeRule.runOnIdle {
            shown.value = next
            next.onIncomingCall(workspaceId = "ws-1", callId = "CA2")
        }
        composeRule.waitForIdle()
        api.pushApi.answerResult = ApiResult.Success(
            CallAnswerResponse(success = true, url = "wss://in", token = "jwt", roomName = "call_ws-1_CA2"),
        )
        engine.microphoneRefused = true
        tap(INCOMING_ANSWER_DESCRIPTION)
        assertEquals(listOf("CA2/ws-1"), api.pushApi.answerRequests)
        assertEquals(false, next.state.value?.call?.micEnabled)

        comeBack(allowed = true)

        assertEquals(true, next.state.value?.call?.micEnabled)
        assertEquals("the first call stays over", IncomingCallPhase.ENDED, controller.state.value?.phase)
        composeRule.runOnIdle { next.hangUp() }
        tap(IN_CALL_DONE_DESCRIPTION)
        assertNull(next.state.value)
    }
}
