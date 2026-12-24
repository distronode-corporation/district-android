// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.dialer

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.media.CallConnectionState
import com.distronode.districtai.str
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The unheard notice on a short screen: Hang up keeps its height and its place, and the notice can be read.
 *
 * ⛔ A CALL THAT CANNOT BE HUNG UP IS THE FAILURE HERE. The notice came above the controls in a column
 * that did not scroll, so on a phone held sideways it took the height the last of them needed.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w640dp-h360dp-land")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InCallScreenLayoutTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var hangUpTaps = 0

    private var call by mutableStateOf(
        ActiveCallUiState(
            number = "+14165550100",
            connection = CallConnectionState.Connected,
            answered = true,
            micEnabled = false,
            microphoneRefused = true,
        ),
    )

    private fun render(step: MicrophoneStep, fontScale: Float) {
        val handlers = DialerHandlers(
            {}, {}, {}, {}, {}, {}, {}, { hangUpTaps++ }, {}, {}, microphoneAccess = MicrophoneAccess(step) {},
        )
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                DistrictTheme { InCallScreen(call, handlers) }
            }
        }
    }

    /** Hang up is whole, on the screen and works; the notice and its button can be reached and are whole. */
    private fun assertUsable(step: MicrophoneStep, fontScale: Float) {
        render(step, fontScale)
        val fullHeight = with(Density(composeRule.density.density)) { FULL_HEIGHT.roundToPx() }
        val screen = composeRule.onNodeWithTag(IN_CALL_ROOT_DESCRIPTION).fetchSemanticsNode().boundsInRoot

        listOf(IN_CALL_MIC_DESCRIPTION, IN_CALL_SPEAKER_DESCRIPTION, IN_CALL_HANG_UP_DESCRIPTION).forEach { tag ->
            val node = composeRule.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
            assertTrue("$tag is ${node.size.height} px high", node.size.height >= fullHeight)
            assertEquals("$tag is not clipped", node.size.height.toFloat(), node.boundsInRoot.height, 1f)
            assertTrue("$tag is on the screen", node.boundsInRoot.bottom <= screen.bottom)
        }
        assertFalse("Hang up is cut", cut(str(R.string.call_hang_up)))
        composeRule.onNodeWithTag(IN_CALL_HANG_UP_DESCRIPTION).performClick()
        assertEquals(1, hangUpTaps)

        composeRule.onNodeWithTag(IN_CALL_ALLOW_MIC_DESCRIPTION).performScrollTo().assertIsDisplayed()
        assertFalse("the notice is cut", cut(str(step.message)))
        assertFalse("its button is cut", cut(str(step.button)))
    }

    /** Whether any line of [text] is drawn outside its box. See `HqVoiceBarLayoutTest`. */
    private fun cut(text: String): Boolean {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        val layout = layouts.single()
        val last = layout.lineCount - 1
        val widest = (0..last).maxOf { layout.getLineRight(it) - layout.getLineLeft(it) }
        return widest > layout.size.width + 1f || layout.getLineBottom(last) > layout.size.height + 1f ||
            layout.didOverflowHeight
    }

    @Test
    fun `on a phone held sideways Hang up keeps its height under the notice`() = assertUsable(MicrophoneStep.ASK, 1f)

    @Test
    fun `at twice the font size too`() = assertUsable(MicrophoneStep.SETTINGS, 2f)

    @Test
    @Config(qualifiers = "fr-rCA-w640dp-h360dp-land")
    fun `in French, held sideways, at twice the font size, Autoriser is whole`() = assertUsable(MicrophoneStep.ASK, 2f)

    @Test
    @Config(qualifiers = "fr-rCA-w320dp-h640dp")
    fun `in French on a narrow phone at twice the font size, Ouvrir les Parametres is whole`() =
        assertUsable(MicrophoneStep.SETTINGS, 2f)

    @Test
    fun `at twice the font size while the call reconnects`() {
        call = call.copy(connection = CallConnectionState.Reconnecting)
        assertUsable(MicrophoneStep.ASK, 2f)
        composeRule.onNodeWithTag(IN_CALL_RECONNECTING_DESCRIPTION).performScrollTo().assertIsDisplayed()
    }

    /** ⚠️ As much of the notice as fits is on the screen, from its start, without a scroll by the test. */
    private fun assertNoticeInView() {
        val notice = composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).fetchSemanticsNode()
        val visible = composeRule.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot.height
        assertEquals("the notice's start is on the screen", notice.positionInRoot.y, notice.boundsInRoot.top, 1f)
        val fits = minOf(notice.size.height.toFloat(), visible)
        assertEquals("and as much of it as fits", fits, notice.boundsInRoot.height, 1f)

        val sentence = composeRule.onNodeWithText(str(R.string.call_microphone_blocked), useUnmergedTree = true)
            .fetchSemanticsNode()
        assertEquals("the sentence's start too", sentence.positionInRoot.y, sentence.boundsInRoot.top, 1f)
        assertTrue("${sentence.boundsInRoot.height} px of the sentence are visible", sentence.boundsInRoot.height > 0f)
    }

    @Test
    fun `the notice is scrolled into view when it appears during the call`() {
        val unheard = call
        call = call.copy(micEnabled = true, microphoneRefused = false)
        render(MicrophoneStep.SETTINGS, 2f)
        composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertDoesNotExist()

        call = unheard
        composeRule.waitForIdle()

        assertNoticeInView()
    }

    @Test
    fun `the notice is in view on a call that opens without a microphone, and the person can scroll away`() {
        render(MicrophoneStep.SETTINGS, 2f)
        assertNoticeInView()

        composeRule.onNodeWithTag(IN_CALL_NUMBER_DESCRIPTION).performScrollTo().assertIsDisplayed()
        repeat(TICKS) {
            call = call.copy(elapsedSeconds = call.elapsedSeconds + 1)
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithTag(IN_CALL_NUMBER_DESCRIPTION).assertIsDisplayed()
        val number = composeRule.onNodeWithTag(IN_CALL_NUMBER_DESCRIPTION).fetchSemanticsNode()
        assertEquals("the number is not cut", number.size.height.toFloat(), number.boundsInRoot.height, 1f)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun `on a phone held upright the notice sits right above the controls`() {
        render(MicrophoneStep.RETRY, 1f)

        val notice = composeRule.onNodeWithTag(IN_CALL_UNHEARD_DESCRIPTION).assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot
        val mic = composeRule.onNodeWithTag(IN_CALL_MIC_DESCRIPTION).fetchSemanticsNode().boundsInRoot
        val gap = with(Density(composeRule.density.density)) { NEAR.toPx() }
        assertTrue("from ${notice.bottom} to ${mic.top}", mic.top - notice.bottom in 0f..gap)
    }

    @Test
    fun `the sentence is announced, and nothing else on the notice is`() {
        render(MicrophoneStep.RETRY, 1f)

        fun announced(text: String) = composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.LiveRegion)
        assertEquals(LiveRegionMode.Polite, announced(str(R.string.call_microphone_not_on)))
        assertEquals(null, announced(str(R.string.call_microphone_turn_on)))
    }

    private companion object {
        /** The drawn height of a District button. */
        val FULL_HEIGHT = 40.dp

        /** Above the row spacing and a button's touch margin, far below the free space on a tall screen. */
        val NEAR = 32.dp

        const val TICKS = 3
    }
}
