// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.calls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.ContentContainer
import com.distronode.districtai.core.designsystem.DistrictCard
import com.distronode.districtai.core.designsystem.DistrictIcons
import com.distronode.districtai.core.designsystem.DistrictScaffold
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.designsystem.DistrictTopBar
import com.distronode.districtai.core.designsystem.DistrictTopBarAction
import com.distronode.districtai.l10n.WireCategory
import com.distronode.districtai.l10n.callDurationText
import com.distronode.districtai.l10n.callTimeText
import com.distronode.districtai.l10n.serverText
import com.distronode.districtai.l10n.wireLabel
import com.distronode.districtai.ui.CenteredState
import com.distronode.districtai.ui.FailureState
import com.distronode.districtai.ui.InlineFailure

/**
 * One call in full.
 *
 * ⚠️ NO RECORDING. No call is recorded, so there is nothing to play; the transcript is the record
 * of what was said. The row's `recordingUrl` is always null and is not read.
 */
@Composable
fun CallDetailScreen(
    state: CallDetailUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
    onShowTranscript: () -> Unit,
    /** Report the call's AI content; null for a role that may not (the support routes exclude `viewer`). */
    onReport: (() -> Unit)? = null,
    live: LiveTranscriptController.State? = null,
) {
    DistrictScaffold(
        modifier = Modifier.testTag(CALL_DETAIL_ROOT_DESCRIPTION),
        topBar = {
            // ⚠️ The back affordance lives IN the app bar. A text button at the bottom of the
            // FAILURE state only would leave a call that loaded successfully with no visible way
            // back at all, only the system gesture.
            DistrictTopBar(
                title = stringResource(R.string.call_detail_title),
                onBack = onBack,
                // ⚠️ ONLY ONCE THE CALL LOADED: a report names a call the operator could see.
                actions = onReport?.takeIf { state is CallDetailUiState.Content }?.let { report ->
                    {
                        DistrictTopBarAction(
                            icon = DistrictIcons.Flag,
                            label = stringResource(R.string.report_action_call),
                            onClick = report,
                            modifier = Modifier.testTag(CALL_DETAIL_REPORT_DESCRIPTION),
                        )
                    }
                },
            )
        },
    ) { inset ->
        // ⛔ THE INSET WRAPS *EVERY* STATE, NOT JUST THE LOADED ONE. `DistrictScaffold` hands back the
        // app-bar padding as a modifier, and passing it only to the populated branch leaves the
        // loading, empty and failure states rendering UNDERNEATH the 56dp bar. Threading the inset
        // by hand into a single branch is easy to get wrong on every screen that does it; a Box
        // around the `when` makes it structural instead.
        Box(modifier = inset.fillMaxSize()) {
            when (state) {
                CallDetailUiState.Loading -> CenteredState(CALL_DETAIL_LOADING_DESCRIPTION) {
                    CircularProgressIndicator()
                }

                is CallDetailUiState.Failed -> FailureState(
                    failure = state.failure,
                    onRetry = onRetry,
                    onSignIn = onSignIn,
                    description = CALL_DETAIL_FAILURE_DESCRIPTION,
                )

                is CallDetailUiState.Content -> Content(state, live, onShowTranscript)
            }
        }
    }
}

@Composable
private fun Content(
    state: CallDetailUiState.Content,
    live: LiveTranscriptController.State?,
    onShowTranscript: () -> Unit,
) {
    val call = state.call
    // ⛔ THE SAME MAPPER THE LOG USES. Deriving these inline is what let this screen and the log
    // disagree about the duration — see [CallDisplay].
    val display = call.toDisplay()

    ContentContainer(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        contentPadding = PaddingValues(DistrictTheme.spacing.gutter),
        verticalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.row),
    ) {
        Text(
            text = display.displayName?.let { serverText(it) } ?: stringResource(R.string.overview_no_caller_id),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            text = buildString {
                append(
                    stringResource(
                        if (display.outbound) {
                            R.string.overview_direction_outbound
                        } else {
                            R.string.overview_direction_inbound
                        },
                    ),
                )
                append(" · ")
                // Pre-formatted in the OPERATOR's timezone server-side. Reformatting locally would
                // render it in the device's zone and disagree with the browser.
                append(callTimeText(display.time, display.createdAt))
                // ⛔ GUARDED, NOT APPENDED UNCONDITIONALLY. The server always formats a duration
                // string, so a missed call (which never connected) would read "· 0s" here while the
                // call log correctly shows nothing.
                display.durationLabel?.let {
                    append(" · ")
                    append(callDurationText(it, display.durationSeconds))
                }
            },
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            // ⚠️ Via the mapper, so a live call reads "Live" here exactly as it does in the log
            // rather than showing the raw wire status on one screen and the label on the other.
            text = if (display.live) {
                stringResource(R.string.overview_status_live)
            } else {
                wireLabel(WireCategory.CALL_STATUS, display.status)
            },
            style = MaterialTheme.typography.labelLarge,
        )

        SummarySection(call.aiSummary)

        call.sentiment?.let {
            LabelledCard(stringResource(R.string.call_detail_sentiment), wireLabel(WireCategory.SENTIMENT, it))
        }
        call.disposition?.let {
            LabelledCard(stringResource(R.string.call_detail_disposition), wireLabel(WireCategory.DISPOSITION, it))
        }
        call.transferStatus?.let { status ->
            LabelledCard(
                stringResource(R.string.call_detail_transfer),
                listOfNotNull(
                    wireLabel(WireCategory.TRANSFER_STATUS, status),
                    call.transferReason?.let { wireLabel(WireCategory.TRANSFER_REASON, it) },
                ).joinToString(" · "),
            )
        }
        // ⚠️ The wire key is `sms`, not `smsBody` — the column is followUpSMSBody and the handler
        // renames it. Present only when a follow-up was actually sent.
        call.followUp?.let { followUp ->
            LabelledCard(
                stringResource(R.string.call_detail_follow_up),
                listOfNotNull(followUp.email, followUp.sms).joinToString("\n").ifBlank { "—" },
            )
        }

        // Every analysis field is optional with a default because the column is unstructured JSON,
        // so each list is rendered only when it actually has content.
        call.analysis?.let { analysis ->
            ListCard(stringResource(R.string.call_detail_key_points), analysis.keyPoints)
            ListCard(stringResource(R.string.call_detail_objections), analysis.objections)
            ListCard(stringResource(R.string.call_detail_topics), analysis.topics)
            ListCard(stringResource(R.string.call_detail_action_items), analysis.actionItems)
        }

        // ⚠️ THE LIVE TRANSCRIPT REPLACES THE ON-DEMAND ONE while the call is followed live, and
        // gives the place back when the server has none for this call or the socket cannot be had.
        if (live != null && !live.fallsBack) {
            LiveTranscriptSection(live)
        } else {
            TranscriptSection(state, offered = call.hasTranscript || display.live, onShowTranscript)
        }
    }
}

@Composable
private fun TranscriptSection(
    state: CallDetailUiState.Content,
    /**
     * Whether there is a transcript to ask for. ⚠️ True for a call in progress whatever its row
     * says: the row was written before the transcript was.
     */
    offered: Boolean,
    onShowTranscript: () -> Unit,
) {
    when (val transcript = state.transcript) {
        // Not fetched until asked for — transcripts are large enough that the timeline stopped
        // embedding them.
        TranscriptState.Idle -> if (offered) {
            TextButton(
                onClick = onShowTranscript,
                modifier = Modifier.testTag(CALL_DETAIL_SHOW_TRANSCRIPT_DESCRIPTION),
            ) {
                Text(stringResource(R.string.call_detail_transcript_show))
            }
        }

        TranscriptState.Loading -> CircularProgressIndicator(color = DistrictTheme.colors.district)

        is TranscriptState.Loaded -> LabelledCard(
            stringResource(R.string.call_detail_transcript),
            transcript.text,
            description = CALL_DETAIL_TRANSCRIPT_DESCRIPTION,
        )

        // ⚠️ The server sends "" for a call with no transcript, so this is the empty case rather
        // than an error.
        TranscriptState.Absent -> Text(
            text = stringResource(R.string.call_detail_transcript_absent),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag(CALL_DETAIL_NO_TRANSCRIPT_DESCRIPTION),
        )

        is TranscriptState.Failed -> InlineFailure(
            title = null,
            failure = transcript.failure,
            onRetry = onShowTranscript,
            description = CALL_DETAIL_TRANSCRIPT_FAILURE_DESCRIPTION,
        )
    }
}

@Composable
internal fun LabelledCard(label: String, value: String, description: String? = null) {
    if (value.isBlank()) return
    DistrictCard {
        Column(
            modifier = Modifier
                .padding(DistrictTheme.spacing.gutter)
                .then(
                    description?.let { Modifier.testTag(it) } ?: Modifier,
                ),
        ) {
            Text(text = label, style = MaterialTheme.typography.labelSmall)
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = DistrictTheme.spacing.hairline),
            )
        }
    }
}

@Composable
private fun ListCard(label: String, values: List<String>) {
    if (values.isEmpty()) return
    LabelledCard(label, values.joinToString("\n") { "• $it" })
}

/** Stable handles for tests. */
const val CALL_DETAIL_ROOT_DESCRIPTION: String = "district-call-detail-root"
const val CALL_DETAIL_REPORT_DESCRIPTION: String = "district-call-detail-report"
const val CALL_DETAIL_LOADING_DESCRIPTION: String = "district-call-detail-loading"
const val CALL_DETAIL_FAILURE_DESCRIPTION: String = "district-call-detail-failure"
const val CALL_DETAIL_SHOW_TRANSCRIPT_DESCRIPTION: String = "district-call-detail-show-transcript"
const val CALL_DETAIL_TRANSCRIPT_DESCRIPTION: String = "district-call-detail-transcript"
const val CALL_DETAIL_TRANSCRIPT_FAILURE_DESCRIPTION: String = "district-call-detail-transcript-failure"
const val CALL_DETAIL_NO_TRANSCRIPT_DESCRIPTION: String = "district-call-detail-no-transcript"
