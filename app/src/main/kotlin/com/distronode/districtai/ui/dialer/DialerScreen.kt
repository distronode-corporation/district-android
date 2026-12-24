// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.dialer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.distronode.districtai.l10n.callTimeText
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.ButtonSize
import com.distronode.districtai.core.designsystem.ButtonVariant
import com.distronode.districtai.core.designsystem.ContentContainer
import com.distronode.districtai.core.designsystem.DistrictButton
import com.distronode.districtai.core.designsystem.DistrictCard
import com.distronode.districtai.core.designsystem.DistrictListRow
import com.distronode.districtai.core.designsystem.DistrictRowDivider
import com.distronode.districtai.core.designsystem.DistrictScaffold
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.designsystem.DistrictTopBar
import com.distronode.districtai.core.designsystem.EmptyState
import com.distronode.districtai.core.designsystem.Eyebrow
import com.distronode.districtai.core.model.CallSummary
import com.distronode.districtai.ui.resolve

/**
 * The keypad, the call-back list, and — when a call is live — the in-call screen in its place.
 *
 * ⛔ ONE SCREEN FOR BOTH, BECAUSE THEY ARE ONE DESTINATION. See the ⛔ on [DialerUiState]: an
 * in-call destination reached by navigation is restored after process death and its start effect
 * runs again, which would place a second billable call with no user action. Swapping the content
 * of one destination has no such restore path — a killed process comes back to an idle keypad,
 * which is the truth, because the socket died with it.
 *
 * ⛔ A VIEWER SEES THE SCREEN AND NOT THE CONTROLS. The dial route excludes `viewer` server-side,
 * so this is presence rather than wording — but the entry into the screen is already hidden for
 * that role, and a viewer arriving here came from a restored back stack or a deep link. Stating
 * why is better than a dial button that 403s.
 */
@Composable
fun DialerScreen(
    state: DialerUiState,
    handlers: DialerHandlers,
) {
    val call = state.call
    if (call != null) {
        InCallScreen(call = call, handlers = handlers)
        return
    }
    DistrictScaffold(
        modifier = Modifier.testTag(DIALER_ROOT_DESCRIPTION),
        topBar = {
            DistrictTopBar(title = stringResource(R.string.dialer_title), onBack = handlers.onBack)
        },
    ) { inset ->
        ContentContainer(modifier = inset.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.row),
            ) {
                item { EntryCard(state, handlers) }
                item { CallbacksHeading() }
                callbacks(state.callbacks, handlers)
            }
        }
    }
}

/**
 * The country button, the number field, what the number rings, and the call button: dialler
 * design A.
 *
 * ⛔ A TEXT FIELD RATHER THAN A TWELVE-KEY GRID, AND THE REASON IS THE NUMBERS THIS PRODUCT DIALS:
 * they are pasted, called back from the log, or typed with a country code, and a grid makes `+`
 * awkward and pasting impossible. The field takes a phone keyboard.
 *
 * ⛔ THE COUNTRY IS IN FRONT OF THE NUMBER AND THE WHOLE INTERNATIONAL NUMBER IS UNDER IT BEFORE
 * CALL. A Canadian mobile typed as `+4165550123` is Switzerland; the flag moves there as the digits
 * arrive, and Call stays off because no Swiss number has eight digits after the code.
 */
@Composable
private fun EntryCard(state: DialerUiState, handlers: DialerHandlers) {
    var picking by rememberSaveable { mutableStateOf(false) }
    // The gutter the heading and the rows below keep (visual QA AA13): the card no longer runs to
    // the screen's edges.
    DistrictCard(
        modifier = Modifier
            .padding(horizontal = DistrictTheme.spacing.gutter)
            .testTag(DIALER_ENTRY_CARD_DESCRIPTION),
    ) {
        Eyebrow(stringResource(R.string.dialer_number_label))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DistrictTheme.spacing.tight),
            modifier = Modifier.padding(top = DistrictTheme.spacing.tight),
        ) {
            CountryButton(country = state.country, enabled = state.canDial, onClick = { picking = true })
            NumberField(state, handlers, Modifier.weight(1f))
        }
        EntryLines(state)
        if (state.canDial) {
            CallButton(state, handlers)
            // ⚠️ SAID BEFORE THE PERMISSION DIALOG, so the dialog has a visible reason. A request
            // with no explanation is the one users deny permanently.
            Notice(R.string.dialer_mic_notice, DIALER_MIC_NOTICE_DESCRIPTION)
        } else {
            Notice(R.string.dialer_viewer_notice, DIALER_VIEWER_NOTICE_DESCRIPTION)
        }
        // ⚠️ THE REFUSAL LIVES HERE, ON THE KEYPAD, because a refused dial produced no call —
        // there is no call screen to show it over.
        state.refusal?.let { failure ->
            Text(
                text = failure.message.resolve(),
                style = MaterialTheme.typography.bodySmall,
                color = DistrictTheme.colors.destructive,
                modifier = Modifier
                    .padding(top = DistrictTheme.spacing.tight)
                    .testTag(DIALER_REFUSAL_DESCRIPTION),
            )
        }
    }
    if (picking) {
        DialerCountryPicker(
            home = state.homeCountry,
            current = state.country,
            onPick = { iso ->
                picking = false
                handlers.onPickCountry(iso)
            },
            onDismiss = { picking = false },
        )
    }
}

@Composable
private fun Notice(textId: Int, description: String) {
    Text(
        text = stringResource(textId),
        style = MaterialTheme.typography.bodySmall,
        color = DistrictTheme.colors.mutedForeground,
        modifier = Modifier
            .padding(top = DistrictTheme.spacing.tight)
            .testTag(description),
    )
}

@Composable
private fun CallbacksHeading() {
    Row(modifier = Modifier.padding(horizontal = DistrictTheme.spacing.gutter)) {
        Eyebrow(stringResource(R.string.dialer_callbacks_label))
    }
}

/**
 * The recent inbound callers.
 *
 * ⛔ "CALL BACK", NOT "REDIAL", AND THE LIST IS FILTERED TO MATCH. `CallSummary.from` on an
 * OUTBOUND row is the workspace's own number, so a redial built from it would dial the workspace's
 * own line — see `CallsRepository.recentCallbacks`, which is where the filter lives. Labelling
 * this redial would promise something the call log cannot support.
 *
 * ⚠️ A TAP FILLS THE FIELD; IT DOES NOT DIAL. One tap must never place a call, least of all from a
 * scrolling list where a mis-scroll lands on a row.
 */
private fun LazyListScope.callbacks(
    state: CallbacksState,
    handlers: DialerHandlers,
) {
    when (state) {
        CallbacksState.Loading -> item {
            ContentContainer {
                Text(
                    text = stringResource(R.string.dialer_callbacks_label),
                    style = MaterialTheme.typography.bodySmall,
                    color = DistrictTheme.colors.mutedForeground,
                    modifier = Modifier
                        .padding(DistrictTheme.spacing.gutter)
                        .testTag(DIALER_CALLBACKS_LOADING_DESCRIPTION),
                )
            }
        }

        is CallbacksState.Failed -> item {
            ContentContainer {
                EmptyState(
                    title = stringResource(R.string.dialer_callbacks_failed),
                    body = state.failure.message.resolve(),
                    modifier = Modifier.testTag(DIALER_CALLBACKS_FAILED_DESCRIPTION),
                )
            }
        }

        is CallbacksState.Ready -> if (state.calls.isEmpty()) {
            item {
                ContentContainer {
                    EmptyState(
                        title = stringResource(R.string.dialer_callbacks_empty_title),
                        body = stringResource(R.string.dialer_callbacks_empty),
                        modifier = Modifier.testTag(DIALER_CALLBACKS_EMPTY_DESCRIPTION),
                    )
                }
            }
        } else {
            items(state.calls, key = { it.id }) { call ->
                ContentContainer {
                    CallbackRow(call, handlers)
                    DistrictRowDivider()
                }
            }
        }
    }
}

@Composable
private fun CallbackRow(call: CallSummary, handlers: DialerHandlers) {
    // ⚠️ `from` IS NON-NULL BY CONSTRUCTION HERE — the repository drops rows without one, because
    // a row with no number is not something to call back. The elvis is for the type, not for a
    // case that can reach the screen.
    val number = call.from.orEmpty()
    DistrictListRow(
        title = call.number,
        subtitle = "${displayNumber(number)} · ${callTimeText(call.time, call.createdAt)}",
        onClick = { handlers.onCallBack(number) },
        modifier = Modifier.testTag(callbackRowDescription(call.id)),
        trailing = {
            DistrictButton(
                text = stringResource(R.string.dialer_call),
                onClick = { handlers.onCallBack(number) },
                variant = ButtonVariant.Ghost,
                size = ButtonSize.Sm,
            )
        },
    )
}

/**
 * Every callback the dialler and the in-call screen need.
 *
 * ⚠️ A HOLDER RATHER THAN SEVEN PARAMETERS, the same call `RoomControls` and `ComposerHandlers`
 * make: detekt caps a parameter list, and seven identically-typed lambdas at a call site is an
 * invitation to swap two of them silently.
 */
data class DialerHandlers(
    val onEntryChange: (String) -> Unit,
    val onCallBack: (String) -> Unit,
    val onDial: () -> Unit,
    /** The operator stopped typing (focus left the field, or Done). */
    val onCheckLength: () -> Unit,
    /** A country was chosen in the list. */
    val onPickCountry: (String) -> Unit,
    val onToggleMicrophone: () -> Unit,
    val onToggleSpeaker: () -> Unit,
    val onHangUp: () -> Unit,
    val onDismissEndedCall: () -> Unit,
    val onBack: () -> Unit,
    /** For a call whose microphone did not come on. See [rememberMicrophoneAccess]. */
    val microphoneAccess: MicrophoneAccess = MicrophoneAccess(inSettings = false) {},
)

/** ⚠️ Keyed on the call id, which is stable across a reload. */
internal fun callbackRowDescription(id: String): String = "district-dialer-callback-$id"

/** Stable handles for tests; a literal duplicated in a test drifts silently. */
const val DIALER_ROOT_DESCRIPTION: String = "district-dialer-root"
const val DIALER_ENTRY_CARD_DESCRIPTION: String = "district-dialer-entry"
const val DIALER_FIELD_DESCRIPTION: String = "district-dialer-field"
const val DIALER_HINT_DESCRIPTION: String = "district-dialer-hint"
const val DIALER_DESTINATION_DESCRIPTION: String = "district-dialer-destination"
const val DIALER_PROBLEM_DESCRIPTION: String = "district-dialer-problem"
const val DIALER_COUNTRY_BUTTON_DESCRIPTION: String = "district-dialer-country"
const val DIALER_CALL_REFUSED_DESCRIPTION: String = "district-dialer-call-refused"
const val DIALER_CALL_DESCRIPTION: String = "district-dialer-call"
const val DIALER_MIC_NOTICE_DESCRIPTION: String = "district-dialer-mic-notice"
const val DIALER_VIEWER_NOTICE_DESCRIPTION: String = "district-dialer-viewer-notice"
const val DIALER_REFUSAL_DESCRIPTION: String = "district-dialer-refusal"
const val DIALER_CALLBACKS_LOADING_DESCRIPTION: String = "district-dialer-callbacks-loading"
const val DIALER_CALLBACKS_FAILED_DESCRIPTION: String = "district-dialer-callbacks-failed"
const val DIALER_CALLBACKS_EMPTY_DESCRIPTION: String = "district-dialer-callbacks-empty"

// ⚠️ INTERNAL RATHER THAN PRIVATE so `DialerScreenTest` can render it: a preview that stopped
// composing would break Android Studio's renderer without failing anything else.
@Preview(showBackground = true)
@Composable
internal fun DialerScreenPreview() {
    DistrictTheme {
        DialerScreen(
            state = DialerUiState(
                canDial = true,
                entry = "(416) 555-0199",
                country = "CA",
                homeCountry = "CA",
                callbacks = CallbacksState.Ready(emptyList()),
            ),
            handlers = DialerHandlers({}, {}, {}, {}, {}, {}, {}, {}, {}, {}),
        )
    }
}
