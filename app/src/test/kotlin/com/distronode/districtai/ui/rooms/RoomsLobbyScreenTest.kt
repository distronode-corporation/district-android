// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.rooms

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.model.MeetingDetail
import com.distronode.districtai.core.model.MeetingSummary
import com.distronode.districtai.R
import com.distronode.districtai.str
import com.distronode.districtai.ui.FailureText
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import com.distronode.districtai.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * ⛔ THREE THINGS ON THIS SCREEN ARE ONLY WRONG IN THE RENDERING. Offering "rejoin" on a finished
 * meeting (which silently starts a SECOND meeting under the name whose minutes the user was
 * reading, and the Companion writes those up too); presenting the 220-character `summaryPreview`
 * as though it were the minutes; and hiding the join form when the history read fails, which turns
 * an outage of the archive into an inability to hold a meeting.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class RoomsLobbyScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val liveMeeting = MeetingSummary(
        id = "m-live",
        roomName = "meet_ws-abc_standup",
        status = "in-progress",
        createdAt = "2026-08-18T09:00:00.000Z",
    )

    private val doneMeeting = MeetingSummary(
        id = "m-done",
        roomName = "meet_ws-abc_weekly-review",
        title = "Weekly review",
        status = "completed",
        durationSec = 2520,
        summaryPreview = "The team reviewed Thursday's inbound volume",
        participantCount = 2,
        createdAt = "2026-08-14T15:00:00.000Z",
    )

    private var typed = mutableListOf<String>()
    private var joinTaps = 0
    private var rejoined = mutableListOf<String>()
    private var opened = mutableListOf<String>()
    private var closeTaps = 0
    private var retryTaps = 0

    private fun render(state: RoomsLobbyUiState, modifier: Modifier = Modifier) {
        composeRule.setContent {
            DistrictTheme {
                RoomsLobbyScreen(
                    modifier = modifier,
                    state = state,
                    onRoomNameChange = { typed += it },
                    onJoin = { joinTaps++ },
                    onRejoin = { rejoined += it },
                    onOpenMeeting = { opened += it },
                    onCloseMeeting = { closeTaps++ },
                    onRetry = { retryTaps++ },
                    onBack = {},
                )
            }
        }
    }

    private fun ready(vararg meetings: MeetingSummary) =
        RoomsLobbyUiState(meetings = MeetingsListState.Ready(meetings.toList()))

    // ── The history ──────────────────────────────────────────────────────────

    @Test
    fun `renders a row per meeting`() {
        render(ready(liveMeeting, doneMeeting))

        composeRule.onNodeWithTag(ROOMS_ROOT_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(meetingRowDescription("m-live")).assertExists()
        composeRule.onNodeWithTag(meetingRowDescription("m-done")).assertExists()
    }

    @Test
    fun `rejoin is offered ONLY for a meeting still running`() {
        // ⛔ THE SAFETY ASSERTION ON THIS SCREEN. Joining the room of a finished meeting is not an
        // error server-side — the name is still valid — so nothing would stop it. It would just
        // start a second meeting under the name whose minutes the user was reading.
        render(ready(liveMeeting, doneMeeting))

        composeRule.onNodeWithTag(meetingRejoinDescription("m-live")).assertExists()
        composeRule
            .onNodeWithTag(meetingRejoinDescription("m-done"), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun `rejoin names the meeting it belongs to`() {
        render(ready(liveMeeting))

        composeRule
            .onNodeWithTag(meetingRejoinDescription("m-live"))
            .performScrollTo()
            .performClick()

        assertEquals(listOf("m-live"), rejoined)
    }

    @Test
    fun `rejoin waits while the last press is still being answered`() {
        render(ready(liveMeeting).copy(rejoining = "m-live"))

        composeRule.onNodeWithTag(meetingRejoinDescription("m-live")).assertIsNotEnabled()
    }

    @Test
    fun `a preview is labelled as one, never as the minutes`() {
        // ⛔ THE SERVER TRUNCATES TO 220 CHARACTERS. Presenting two sentences as the minutes would
        // quietly deliver a fraction of what was written, and the row would look complete.
        render(ready(doneMeeting))

        composeRule
            .onNodeWithText(str(R.string.rooms_preview, "The team reviewed Thursday's inbound volume"))
            .assertExists()
    }

    @Test
    fun `the minutes are offered only once a meeting has ended`() {
        // Visual QA AA19: the running meeting's card says its minutes come at the end.
        render(ready(liveMeeting, doneMeeting))

        composeRule.onNodeWithTag(meetingOpenDescription("m-done")).assertExists()
        composeRule
            .onNodeWithTag(meetingOpenDescription("m-live"), useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun `a preview the service cut short ends in an ellipsis`() {
        val cut = "a".repeat(SUMMARY_PREVIEW_MAX - 5) + " the "
        assertEquals("a".repeat(SUMMARY_PREVIEW_MAX - 5) + " the\u2026", previewShown(cut))
        assertEquals("Short and whole.", previewShown("Short and whole."))
    }

    @Test
    fun `an in-progress meeting says its minutes are still to come`() {
        // ⚠️ AN EMPTY LINE WOULD READ AS A FAULT. A meeting that has not ended genuinely has no
        // summary, and that deserves its own sentence.
        render(ready(liveMeeting))

        composeRule.onNodeWithText(str(R.string.rooms_no_minutes_yet)).assertExists()
    }

    @Test
    fun `an untitled meeting falls back to the human half of the room name`() {
        // ⚠️ `meet_<uuid>_standup` is not something to show a person, and a blank title is a row
        // nobody can identify.
        render(ready(liveMeeting))

        composeRule.onNodeWithText("standup").assertExists()
    }

    @Test
    fun `an empty history is an explanatory empty state`() {
        render(ready())

        composeRule.onNodeWithTag(ROOMS_EMPTY_DESCRIPTION).assertIsDisplayed()
    }

    @Test
    fun `a failed history offers a retry and KEEPS the join form`() {
        // ⛔ THEY ARE UNRELATED SERVER SURFACES. Hiding the field behind the archive would turn an
        // outage of the minutes history into an inability to hold a meeting.
        render(
            RoomsLobbyUiState(
                meetings = MeetingsListState.Failed(FailureText(UiText.Literal("eu is down"))),
                roomName = "standup",
                normalizedName = "standup",
            ),
        )

        composeRule.onNodeWithTag(ROOMS_HISTORY_FAILURE_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(ROOMS_START_DESCRIPTION).assertIsDisplayed()
        composeRule
            .onNodeWithTag(ROOMS_JOIN_DESCRIPTION)
            .performScrollTo()
            .assertIsEnabled()
    }

    @Test
    fun `a non-retryable failure offers no retry button`() {
        // ⚠️ A role refusal repeats identically, and a button that cannot help is worse than none.
        render(
            RoomsLobbyUiState(
                meetings = MeetingsListState.Failed(
                    FailureText(UiText.Literal("forbidden"), retryable = false),
                ),
            ),
        )

        composeRule.onNodeWithText(str(R.string.overview_retry)).assertDoesNotExist()
        assertEquals(0, retryTaps)
    }

    // ── Starting a room ──────────────────────────────────────────────────────

    @Test
    fun `join is disabled until a usable name is typed`() {
        // ⛔ `meet_<ws>_` fails the server's regex and comes back as 400 "Invalid meeting room
        // format", which reads as a server fault for what is really an empty field.
        render(ready(liveMeeting))

        composeRule
            .onNodeWithTag(ROOMS_JOIN_DESCRIPTION)
            .performScrollTo()
            .assertIsNotEnabled()
    }

    @Test
    fun `the field reports what was typed, character by character`() {
        // ⚠️ THE SCREEN NEVER REWRITES THE FIELD. Normalising in place would move the cursor and
        // eat spaces; the preview line is what tells the user what the room will be called.
        render(ready(liveMeeting))

        composeRule
            .onNodeWithTag(ROOMS_NAME_FIELD_DESCRIPTION)
            .performScrollTo()
            .performTextInput("Weekly")

        assertEquals(listOf("Weekly"), typed)
    }

    @Test
    fun `the preview says what the typed name will become`() {
        render(
            RoomsLobbyUiState(
                meetings = MeetingsListState.Ready(emptyList()),
                roomName = "Weekly Review",
                normalizedName = "weekly-review",
            ),
        )

        composeRule
            .onNodeWithText(str(R.string.rooms_name_preview, "weekly-review"))
            .assertExists()
    }

    @Test
    fun `the Companion is announced before anybody joins`() {
        // ⛔ IT TRANSCRIBES EVERY MEETING AUTOMATICALLY. Being told afterwards is being told too
        // late, so the notice sits on the form rather than only inside the room.
        render(ready())

        composeRule
            .onNodeWithTag(ROOMS_COMPANION_NOTICE_DESCRIPTION)
            .assertExists()
    }

    @Test
    fun `join fires once`() {
        render(
            RoomsLobbyUiState(
                meetings = MeetingsListState.Ready(emptyList()),
                roomName = "standup",
                normalizedName = "standup",
            ),
        )

        composeRule
            .onNodeWithTag(ROOMS_JOIN_DESCRIPTION)
            .performScrollTo()
            .performClick()

        assertEquals(1, joinTaps)
    }

    // ── The meeting record ───────────────────────────────────────────────────

    @Test
    fun `opening a meeting asks for it by id`() {
        render(ready(doneMeeting))

        composeRule
            .onNodeWithTag(meetingOpenDescription("m-done"))
            .performScrollTo()
            .performClick()

        assertEquals(listOf("m-done"), opened)
    }

    @Test
    fun `the record shows the full minutes and the transcript`() {
        render(
            ready(doneMeeting).copy(
                openMeeting = MeetingDetailState.Ready(
                    MeetingDetail(
                        id = "m-done",
                        summary = "The full minutes, all of them.",
                        transcript = "Ada: Inbound is up about a third on Thursdays.",
                    ),
                ),
            ),
        )

        composeRule.onNodeWithTag(ROOMS_RECORD_DESCRIPTION).assertExists()
        composeRule.onNodeWithText("The full minutes, all of them.").assertExists()
        composeRule
            .onNodeWithTag(ROOMS_RECORD_TRANSCRIPT_DESCRIPTION)
            .assertExists()
    }

    @Test
    fun `a meeting with no transcript shows no transcript section`() {
        // ⚠️ An empty heading over nothing reads as data that failed to load.
        render(
            ready(doneMeeting).copy(
                openMeeting = MeetingDetailState.Ready(
                    MeetingDetail(id = "m-done", summary = "Minutes.", transcript = null),
                ),
            ),
        )

        composeRule
            .onNodeWithTag(ROOMS_RECORD_TRANSCRIPT_DESCRIPTION, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun `a failed record read is reported inside the overlay`() {
        render(
            ready(doneMeeting).copy(
                openMeeting = MeetingDetailState.Failed(FailureText(UiText.Literal("Not found."))),
            ),
        )

        composeRule.onNodeWithTag(ROOMS_RECORD_FAILURE_DESCRIPTION).assertExists()
        // ⚠️ The list stays behind it — a detail failure must not blank rows the user is reading.
        composeRule.onNodeWithTag(meetingRowDescription("m-done")).assertExists()
    }

    @Test
    fun `closing the record fires the dismiss callback`() {
        render(
            ready(doneMeeting).copy(
                openMeeting = MeetingDetailState.Ready(MeetingDetail(id = "m-done")),
            ),
        )

        composeRule.onNodeWithTag(ROOMS_RECORD_CLOSE_DESCRIPTION).performClick()

        assertEquals(1, closeTaps)
    }

    @Test
    fun `no record is shown when none is open`() {
        render(ready(doneMeeting))

        composeRule.onNodeWithTag(ROOMS_RECORD_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `the caller's modifier reaches the lobby`() {
        render(ready(), Modifier.testTag("lobby-host"))

        composeRule.onNodeWithTag("lobby-host").assertIsDisplayed()
    }

    @Test
    fun `a blank title falls back to the room name, like a missing one`() {
        render(ready(liveMeeting.copy(title = "   ")))

        composeRule.onNodeWithText("standup").assertExists()
    }

    @Test
    fun `a finished meeting with no preview says no minutes were saved, not that they are coming`() {
        render(ready(doneMeeting.copy(summaryPreview = null)))

        composeRule.onNodeWithText(str(R.string.rooms_no_minutes)).assertExists()
        composeRule.onNodeWithText(str(R.string.rooms_no_minutes_yet)).assertDoesNotExist()
    }

    @Test
    fun `an unknown status claims nothing about the minutes, in the row and in the record`() {
        render(
            ready(doneMeeting.copy(status = "paused", summaryPreview = null)).copy(
                openMeeting = MeetingDetailState.Ready(MeetingDetail(id = "m-done", status = "paused")),
            ),
        )

        composeRule.onAllNodesWithText("—").assertCountEquals(2)
        composeRule.onNodeWithText(str(R.string.rooms_no_minutes)).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.rooms_no_minutes_yet)).assertDoesNotExist()
    }

    @Test
    fun `an opening record shows a placeholder, not an empty dialog`() {
        render(ready(doneMeeting).copy(openMeeting = MeetingDetailState.Loading))

        composeRule.onNodeWithTag(ROOMS_RECORD_DESCRIPTION).assertExists()
        composeRule.onNodeWithTag(ROOMS_RECORD_FAILURE_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.rooms_record_minutes)).assertDoesNotExist()
    }

    @Test
    fun `a record with no minutes says so, whether the summary is missing or blank`() {
        var shown by mutableStateOf(MeetingDetail(id = "m-done", transcript = "  "))
        composeRule.setContent {
            DistrictTheme {
                MeetingRecordDialog(
                    detail = MeetingDetailState.Ready(shown),
                    onDismiss = {},
                )
            }
        }

        listOf(null, "  ").forEach { summary ->
            // ⛔ A meeting that is over is not said to get its minutes when it ends.
            shown = shown.copy(status = "completed", summary = summary)
            composeRule.waitForIdle()
            composeRule.onNodeWithText(str(R.string.rooms_no_minutes)).assertExists()
            shown = shown.copy(status = "in-progress")
            composeRule.waitForIdle()
            composeRule.onNodeWithText(str(R.string.rooms_no_minutes_yet)).assertExists()
            // ⚠️ A blank transcript is no transcript: an empty heading over nothing reads as a
            // failed load.
            composeRule
                .onNodeWithTag(ROOMS_RECORD_TRANSCRIPT_DESCRIPTION, useUnmergedTree = true)
                .assertDoesNotExist()
        }
    }

    @Test
    fun `the design preview draws the join form and both kinds of meeting`() {
        composeRule.setContent { RoomsLobbyScreenPreview() }

        composeRule.onNodeWithTag(meetingRowDescription("m1")).assertExists()
        composeRule.onNodeWithTag(meetingRowDescription("m2")).assertExists()
    }
}
