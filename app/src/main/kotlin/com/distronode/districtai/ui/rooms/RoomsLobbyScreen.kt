// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.rooms

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.ButtonSize
import com.distronode.districtai.core.designsystem.ButtonVariant
import com.distronode.districtai.core.designsystem.ContentContainer
import com.distronode.districtai.core.designsystem.DistrictBadge
import com.distronode.districtai.core.designsystem.DistrictButton
import com.distronode.districtai.core.designsystem.DistrictCard
import com.distronode.districtai.core.designsystem.DistrictScaffold
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.designsystem.DistrictTopBar
import com.distronode.districtai.core.designsystem.EmptyState
import com.distronode.districtai.core.designsystem.Eyebrow
import com.distronode.districtai.core.designsystem.SkeletonBlock
import com.distronode.districtai.core.designsystem.Tone
import com.distronode.districtai.core.model.MeetRoomName
import com.distronode.districtai.core.model.MeetingSummary
import com.distronode.districtai.l10n.WireCategory
import com.distronode.districtai.l10n.wireLabel
import com.distronode.districtai.ui.InlineFailure
import androidx.compose.foundation.layout.FlowRow

/**
 * The rooms lobby: start a meeting, or read the minutes of one that already happened.
 *
 * ⛔ THE MINUTES ARE THE REASON THIS SCREEN EXISTS, NOT A SECONDARY LIST. The Companion joins every
 * `meet_` room and writes them up; without somewhere to read them the feature is invisible on a
 * phone. So a completed meeting shows its preview inline rather than hiding it behind a tap.
 *
 * ⛔ AND THE PREVIEW IS LABELLED AS ONE. The server truncates to 220 characters, so presenting it
 * as "the minutes" would be quietly delivering two sentences where a page was written. The row says
 * it is a preview and offers the full record.
 *
 * ⚠️ THE JOIN FORM STAYS USABLE WHEN THE HISTORY READ FAILS. They are unrelated server surfaces,
 * and gating the field on the list would turn an outage of the archive into an inability to hold a
 * meeting — see [RoomsLobbyUiState].
 */
@Composable
fun RoomsLobbyScreen(
    state: RoomsLobbyUiState,
    onRoomNameChange: (String) -> Unit,
    onJoin: () -> Unit,
    onRejoin: (String) -> Unit,
    onOpenMeeting: (String) -> Unit,
    onCloseMeeting: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DistrictScaffold(
        modifier = modifier.testTag(ROOMS_ROOT_DESCRIPTION),
        topBar = { DistrictTopBar(title = stringResource(R.string.rooms_title), onBack = onBack) },
    ) { inset ->
        ContentContainer(modifier = inset.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(
                modifier = Modifier.padding(DistrictTheme.spacing.gutter),
                verticalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.section),
            ) {
                StartRoomCard(state, onRoomNameChange, onJoin)

                Eyebrow(stringResource(R.string.rooms_history_label))
                when (val list = state.meetings) {
                    MeetingsListState.Loading -> LoadingRows()
                    is MeetingsListState.Ready ->
                        MeetingList(list.meetings, state.rejoining == null, onRejoin, onOpenMeeting)
                    is MeetingsListState.Failed -> InlineFailure(
                        title = stringResource(R.string.rooms_history_failed),
                        failure = list.failure,
                        onRetry = onRetry,
                        description = ROOMS_HISTORY_FAILURE_DESCRIPTION,
                    )
                }
            }
        }
    }

    state.openMeeting?.let { detail ->
        MeetingRecordDialog(detail = detail, onDismiss = onCloseMeeting)
    }
}

@Composable
private fun LoadingRows() {
    Column(
        modifier = Modifier.testTag(ROOMS_LOADING_DESCRIPTION),
        verticalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.row),
    ) {
        repeat(SKELETON_ROWS) { SkeletonBlock(height = DistrictTheme.spacing.header) }
    }
}

@Composable
private fun MeetingList(
    meetings: List<MeetingSummary>,
    canRejoin: Boolean,
    onRejoin: (String) -> Unit,
    onOpenMeeting: (String) -> Unit,
) {
    if (meetings.isEmpty()) {
        EmptyState(
            title = stringResource(R.string.rooms_empty_title),
            body = stringResource(R.string.rooms_empty_body),
            modifier = Modifier.testTag(ROOMS_EMPTY_DESCRIPTION),
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.row)) {
        meetings.forEach { meeting -> MeetingCard(meeting, canRejoin, onRejoin, onOpenMeeting) }
    }
}

@Composable
private fun MeetingCard(
    meeting: MeetingSummary,
    canRejoin: Boolean,
    onRejoin: (String) -> Unit,
    onOpenMeeting: (String) -> Unit,
) {
    val live = meeting.status == STATUS_IN_PROGRESS
    DistrictCard(
        modifier = Modifier.testTag(meetingRowDescription(meeting.id)),
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                // ⚠️ The human half of the room name when nobody titled the meeting — the full
                // `meet_<uuid>_standup` is not something to show a person, and an empty line would
                // leave the row unidentifiable.
                text = meeting.title?.takeIf { it.isNotBlank() }
                    ?: MeetRoomName.displayName(meeting.roomName),
                style = MaterialTheme.typography.titleSmall,
                color = DistrictTheme.colors.foreground,
                modifier = Modifier.weight(1f),
            )
            DistrictBadge(
                text = wireLabel(WireCategory.MEETING_STATUS, meeting.status),
                tone = if (live) Tone.District else Tone.Neutral,
            )
        }
        Text(
            // ⛔ NAMED AS A PREVIEW, and the "no minutes yet" case gets its own sentence rather
            // than an empty line — an in-progress meeting has no summary and that is normal, not
            // a fault. See MeetingSummary.summaryPreview.
            text = meeting.summaryPreview?.let { stringResource(R.string.rooms_preview, previewShown(it)) }
                ?: stringResource(
                    if (live) R.string.rooms_no_minutes_yet else R.string.rooms_no_minutes,
                ),
            style = MaterialTheme.typography.bodySmall,
            color = DistrictTheme.colors.mutedForeground,
            modifier = Modifier.padding(top = DistrictTheme.spacing.tight),
        )
        // ⚠️ A FLOW ROW: beside « Lire le procès-verbal », « Rejoindre » broke "Rej / oin / dre" at 200%
        // font (visual QA AA11). It moves to its own line instead.
        FlowRow(
            modifier = Modifier.padding(top = DistrictTheme.spacing.tight),
            horizontalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.tight),
            verticalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.tight),
        ) {
            // "Read the minutes" only once there are minutes: a running meeting's card says they are
            // written when it ends (visual QA AA19).
            if (!live) {
                DistrictButton(
                    text = stringResource(R.string.rooms_open_meeting),
                    onClick = { onOpenMeeting(meeting.id) },
                    variant = ButtonVariant.Ghost,
                    size = ButtonSize.Sm,
                    modifier = Modifier.testTag(meetingOpenDescription(meeting.id)),
                )
            }
            // ⛔ REJOIN IS OFFERED ONLY FOR A MEETING STILL RUNNING. Joining the room of a finished
            // meeting is not an error server-side — the name is still valid — so nothing would
            // stop it; it would just silently start a SECOND meeting under the name whose minutes
            // the user was reading, and the Companion would write those up too.
            if (live) {
                DistrictButton(
                    text = stringResource(R.string.rooms_rejoin),
                    onClick = { onRejoin(meeting.id) },
                    variant = ButtonVariant.Secondary,
                    size = ButtonSize.Sm,
                    enabled = canRejoin,
                    modifier = Modifier.testTag(meetingRejoinDescription(meeting.id)),
                )
            }
        }
    }
}

private const val SKELETON_ROWS = 3

/** ⚠️ The server's own string for a running meeting; the column carries no enum. */
internal const val STATUS_IN_PROGRESS: String = "in-progress"

/**
 * Per-row handles, derived in one place so a row and its test cannot drift apart.
 *
 * ⚠️ Keyed on the MEETING ID rather than the list index: the list is newest-first and a meeting
 * that ends re-sorts nothing but a new one shifts every index below it.
 */
internal fun meetingRowDescription(id: String): String = "district-rooms-meeting-$id"

internal fun meetingOpenDescription(id: String): String = "district-rooms-open-$id"

internal fun meetingRejoinDescription(id: String): String = "district-rooms-rejoin-$id"

/** Stable handles for tests; a literal duplicated in a test drifts silently. */
const val ROOMS_ROOT_DESCRIPTION: String = "district-rooms-root"
const val ROOMS_LOADING_DESCRIPTION: String = "district-rooms-loading"
const val ROOMS_EMPTY_DESCRIPTION: String = "district-rooms-empty"
const val ROOMS_HISTORY_FAILURE_DESCRIPTION: String = "district-rooms-history-failure"

@Preview(showBackground = true)
@Composable
internal fun RoomsLobbyScreenPreview() {
    DistrictTheme {
        RoomsLobbyScreen(
            state = RoomsLobbyUiState(
                meetings = MeetingsListState.Ready(
                    listOf(
                        MeetingSummary(
                            id = "m1",
                            roomName = "meet_ws_standup",
                            status = STATUS_IN_PROGRESS,
                            createdAt = "2026-08-18T09:00:00.000Z",
                        ),
                        MeetingSummary(
                            id = "m2",
                            roomName = "meet_ws_weekly-review",
                            title = "Weekly review",
                            status = "completed",
                            durationSec = 2520,
                            summaryPreview = "The team reviewed Thursday's inbound volume…",
                            participantCount = 2,
                            createdAt = "2026-08-14T15:00:00.000Z",
                        ),
                    ),
                ),
                roomName = "Weekly Review",
                normalizedName = "weekly-review",
            ),
            onRoomNameChange = {},
            onJoin = {},
            onRejoin = {},
            onOpenMeeting = {},
            onCloseMeeting = {},
            onRetry = {},
            onBack = {},
        )
    }
}

/** The longest preview the service sends: it cuts a longer summary to this many characters. */
internal const val SUMMARY_PREVIEW_MAX = 220

/**
 * A preview as the card shows it: one the service cut short ends in an ellipsis, so it does not
 * read as a sentence that stops mid-way (visual QA AA19).
 */
internal fun previewShown(preview: String): String =
    if (preview.length >= SUMMARY_PREVIEW_MAX) preview.trimEnd() + "\u2026" else preview
