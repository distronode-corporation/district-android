// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.dialer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.media.CallConnectionState
import com.distronode.districtai.str
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * ⛔ THE THREE FAILURES THAT ARE ONLY VISIBLE IN THE RENDERING.
 *  1. A duration drawn while the callee's phone is still ringing. `Connected` means "in the room",
 *     not "on the phone", and the number on this screen is what an operator compares against an
 *     invoice — so the timer must not exist during the ring.
 *  2. A camera control on a call that publishes no video. The token the dial route mints would
 *     PERMIT video, so the absence of the control is the only thing stopping a phone call becoming
 *     a billed video upload nobody can see.
 *  3. `Reconnecting` drawn as a failure. A phone walking out of wifi does this routinely and the
 *     SDK recovers by itself; a failure screen teaches people to hang up on a call that was about
 *     to come back.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class InCallScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var micTaps = 0
    private var speakerTaps = 0
    private var hangUpTaps = 0
    private var dismissTaps = 0
    private var allowTaps = 0

    private fun render(call: ActiveCallUiState, step: MicrophoneStep = MicrophoneStep.RETRY) {
        composeRule.setContent {
            DistrictTheme {
                InCallScreen(call = call, handlers = handlers(step))
            }
        }
    }

    private fun handlers(step: MicrophoneStep = MicrophoneStep.RETRY) =
        DialerHandlers(
            onEntryChange = {},
            onCallBack = {},
            onDial = {},
            onCheckLength = {},
            onPickCountry = {},
            onToggleMicrophone = { micTaps++ },
            onToggleSpeaker = { speakerTaps++ },
            onHangUp = { hangUpTaps++ },
            onDismissEndedCall = { dismissTaps++ },
            onBack = {},
            microphoneAccess = MicrophoneAccess(step) { allowTaps++ },
        )

    private fun call(
        connection: CallConnectionState = CallConnectionState.Connected,
        answered: Boolean = false,
        elapsedSeconds: Int = 0,
        micEnabled: Boolean = true,
        speakerOn: Boolean = false,
        ended: Boolean = false,
    ) = ActiveCallUiState(
        number = "+14165550100",
        connection = connection,
        answered = answered,
        elapsedSeconds = elapsedSeconds,
        micEnabled = micEnabled,
        speakerOn = speakerOn,
        ended = ended,
    )

    // ── The title ────────────────────────────────────────────────────────────

    /**
     * ⛔ THE TITLE GROUPS THE NUMBER AS THE LINE BEFORE CALL DID (Seer on district-core-rust #63).
     * Call sends E.164, and grouping it by its last ten digits read a French number's code as `+3`.
     */
    @Test
    fun `the title groups the number by its own calling code`() {
        render(call().copy(number = "+33639980123"))
        composeRule.onNodeWithTag(IN_CALL_NUMBER_DESCRIPTION).assertTextEquals("+33 6 39 98 01 23")
    }

    @Test
    fun `a North American title reads as before`() {
        render(call())
        composeRule.onNodeWithTag(IN_CALL_NUMBER_DESCRIPTION).assertTextEquals("+1 416 555 0100")
    }

    // ── The four phases ──────────────────────────────────────────────────────

    @Test
    fun `placing the call says so and shows no duration`() {
        render(call(connection = CallConnectionState.Connecting))

        composeRule.onNodeWithTag(IN_CALL_ROOT_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_DIALING_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `being in the room while the far end rings says Calling and shows no duration`() {
        // ⛔ THE ONE THAT MATTERS. The dial route returns before the callee's phone rings, so a
        // screen that started a timer on `Connected` would count the ringing as conversation.
        render(call(connection = CallConnectionState.Connected, answered = false))

        composeRule.onNodeWithTag(IN_CALL_RINGING_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an answered call shows the duration counting up`() {
        render(call(answered = true, elapsedSeconds = 75))

        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithText("01:15").assertExists()
        composeRule.onNodeWithTag(IN_CALL_RINGING_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an ended call keeps its duration and says where the record is`() {
        // ⚠️ THE SCREEN STAYS, rather than popping. The operator needs the duration — and needs to
        // be told the record is the call log, because this app never writes the call's outcome.
        render(call(answered = true, elapsedSeconds = 75, ended = true))

        composeRule.onNodeWithTag(IN_CALL_ENDED_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_LOG_NOTICE_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION).assertIsDisplayed()
        // ⛔ THE LIVE CONTROLS ARE GONE. A mute button on a finished call is a control that cannot
        // work, and a hang-up on one invites a second press that would race the first's teardown.
        composeRule.onNodeWithTag(IN_CALL_HANG_UP_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(IN_CALL_DONE_DESCRIPTION).assertIsDisplayed()
    }

    @Test
    fun `a failed connection says so instead of showing a running call`() {
        render(call(connection = CallConnectionState.Failed("unreachable")))

        composeRule.onNodeWithTag(IN_CALL_FAILED_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `reconnecting is a banner over the call, not a replacement for it`() {
        render(call(connection = CallConnectionState.Reconnecting, answered = true, elapsedSeconds = 30))

        composeRule.onNodeWithTag(IN_CALL_RECONNECTING_DESCRIPTION).assertIsDisplayed()
        // ⛔ THE CALL IS STILL DRAWN, timer and controls included. Replacing it with an error would
        // tear down a call that was about to recover.
        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_HANG_UP_DESCRIPTION).assertIsDisplayed()
    }

    // ── Controls ─────────────────────────────────────────────────────────────

    @Test
    fun `there is no camera control anywhere on a call`() {
        // ⛔ THE SOFTPHONE PUBLISHES NO VIDEO, and the token would permit it — so the absence of a
        // control is the entire enforcement. The room screen's handles are used deliberately: if
        // somebody ever copies that row of controls across, this fails.
        render(call(answered = true))

        composeRule.onNodeWithTag("district-room-camera", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("district-room-flip", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `mute, speaker and hang up each fire once`() {
        render(call(answered = true))

        composeRule.onNodeWithTag(IN_CALL_MIC_DESCRIPTION).performClick()
        composeRule.onNodeWithTag(IN_CALL_SPEAKER_DESCRIPTION).performClick()
        composeRule.onNodeWithTag(IN_CALL_HANG_UP_DESCRIPTION).performClick()

        assertEquals(1, micTaps)
        assertEquals(1, speakerTaps)
        assertEquals(1, hangUpTaps)
    }

    @Test
    fun `done dismisses the ended call`() {
        render(call(ended = true, elapsedSeconds = 10))

        composeRule.onNodeWithTag(IN_CALL_DONE_DESCRIPTION).performClick()

        assertEquals(1, dismissTaps)
    }

    @Test
    fun `a muted microphone offers Unmute and a speaker in use offers Speaker on`() {
        render(call(answered = true, micEnabled = false, speakerOn = true))

        composeRule.onNodeWithTag(IN_CALL_MIC_DESCRIPTION).assertTextEquals("Unmute")
        composeRule.onNodeWithTag(IN_CALL_SPEAKER_DESCRIPTION).assertTextEquals("Speaker on")
    }

    @Test
    fun `the far end dropping before the answer stops the ring label and shows no time talked`() {
        // ⚠️ A remote disconnect before the answer is the callee declining or the carrier failing
        // the dial. The phase is ENDED, so "Calling" must go, and the duration (zero) is what tells
        // this apart from a call that was answered and then hung up. The hang-up stays to clear it.
        render(call(connection = CallConnectionState.Disconnected(), answered = false))

        composeRule.onNodeWithTag(IN_CALL_RINGING_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION).assertTextEquals("00:00")
        composeRule.onNodeWithTag(IN_CALL_HANG_UP_DESCRIPTION).assertIsDisplayed()
    }

    @Test
    fun `an unheard call says so and offers the microphone, from the notice and from Unmute`() {
        render(call(answered = true, micEnabled = false).copy(microphoneRefused = true))

        composeRule.onNodeWithText(str(R.string.call_microphone_not_on)).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_MIC_DESCRIPTION).assertTextEquals("Unmute").performClick()
        composeRule.onNodeWithTag(IN_CALL_ALLOW_MIC_DESCRIPTION)
            .assertTextEquals(str(R.string.call_microphone_turn_on))
            .performClick()

        assertEquals(2, allowTaps)
        assertEquals(0, micTaps)
        composeRule.onNodeWithTag(IN_CALL_HANG_UP_DESCRIPTION).assertIsDisplayed()
    }

    @Test
    fun `without the permission the notice says how to allow the microphone`() {
        render(call(answered = true, micEnabled = false).copy(microphoneRefused = true), MicrophoneStep.ASK)

        composeRule.onNodeWithText(str(R.string.call_microphone_not_allowed)).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_ALLOW_MIC_DESCRIPTION)
            .assertTextEquals(str(R.string.call_microphone_allow))
    }

    @Test
    fun `after a refusal the notice names Settings`() {
        render(call(answered = true, micEnabled = false).copy(microphoneRefused = true), MicrophoneStep.SETTINGS)

        composeRule.onNodeWithText(str(R.string.call_microphone_blocked)).assertIsDisplayed()
        composeRule.onNodeWithTag(IN_CALL_ALLOW_MIC_DESCRIPTION)
            .assertTextEquals(str(R.string.call_microphone_settings))
    }

    @Test
    fun `a muted call and a call that is over carry no notice`() {
        var shown by mutableStateOf(call(answered = true, micEnabled = false))
        composeRule.setContent { DistrictTheme { InCallScreen(shown, handlers()) } }
        composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertDoesNotExist()

        shown = call(connection = CallConnectionState.Disconnected(), micEnabled = false).copy(microphoneRefused = true)
        composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertDoesNotExist()
    }

    @Test
    fun `the preview renders an answered call with its duration`() {
        composeRule.setContent { InCallScreenPreview() }

        composeRule.onNodeWithTag(IN_CALL_TIMER_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithText("01:15").assertExists()
    }
}
