// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.hq.voice

import com.distronode.districtai.R
import com.distronode.districtai.core.model.HqAgentState
import com.distronode.districtai.core.model.HqMicMode
import com.distronode.districtai.core.model.HqResolutionStatus
import com.distronode.districtai.core.model.HqVoiceProposal
import com.distronode.districtai.core.model.HqVoiceTokenResponse
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.ui.FailureText
import com.distronode.districtai.ui.UiText
import com.distronode.districtai.ui.toFailureText

/** Everything the voice bar draws. */
data class HqVoiceUiState(
    val phase: HqVoicePhase = HqVoicePhase.Idle,
    /** Final transcript segments, in order. */
    val segments: List<HqVoiceSegment> = emptyList(),
    val agentState: HqAgentState? = null,
    val proposals: List<HqVoiceProposalCard> = emptyList(),
    val micMode: HqMicMode = HqMicMode.OPEN,
    val isMicrophoneOn: Boolean = false,
    /**
     * Above zero when the screen should ask for the microphone permission.
     *
     * ⚠️ A COUNTER, CONSUMED ONCE LAUNCHED ([HqVoiceSession.onMicrophoneRequested]), so a rotation
     * or a return to the screen never asks again, as on the Live calls screen.
     */
    val microphoneRequest: Int = 0,
)

/** Where a session stands. */
sealed interface HqVoicePhase {
    /** Whether a session is under way: Talk is replaced by its controls. */
    val isActive: Boolean get() = false

    data object Idle : HqVoicePhase

    data object Minting : HqVoicePhase {
        override val isActive: Boolean get() = true
    }

    /** ⛔ THE CONSENT NOTICE IS UP. Nothing is joined and the microphone has not been asked for. */
    data class Notice(val credential: HqVoiceTokenResponse) : HqVoicePhase {
        override val isActive: Boolean get() = true
    }

    /** The member said Start; the system is asking for the microphone. */
    data class Permission(val credential: HqVoiceTokenResponse) : HqVoicePhase {
        override val isActive: Boolean get() = true
    }

    data object Connecting : HqVoicePhase {
        override val isActive: Boolean get() = true
    }

    data object Live : HqVoicePhase {
        override val isActive: Boolean get() = true
    }

    data class Ended(val reason: HqVoiceEndReason) : HqVoicePhase
}

/** Why a session ended, which decides the sentence under Talk. */
sealed interface HqVoiceEndReason {
    /** Whether the sentence is a failure (drawn in the destructive colour). */
    val isFailure: Boolean get() = true

    data object ByMember : HqVoiceEndReason {
        override val isFailure: Boolean get() = false
    }

    /** ⚠️ ANDROID: a call, a District call's ring or another app took the audio focus. */
    data object Interrupted : HqVoiceEndReason {
        override val isFailure: Boolean get() = false
    }

    data object TimedOut : HqVoiceEndReason {
        override val isFailure: Boolean get() = false
    }

    /** The room closed on its own. */
    data object Disconnected : HqVoiceEndReason {
        override val isFailure: Boolean get() = false
    }

    /** The agent left the room while it was live. */
    data object AgentLeft : HqVoiceEndReason {
        override val isFailure: Boolean get() = false
    }

    /** Refused before anything started: a call or a meeting holds the audio. */
    data object Busy : HqVoiceEndReason

    /** No agent joined within [com.distronode.districtai.core.model.HqVoice.AGENT_JOIN_SECONDS]. Discarded. */
    data object NoAgent : HqVoiceEndReason

    data object MicrophoneDenied : HqVoiceEndReason

    data object JoinFailed : HqVoiceEndReason

    /** The service refused the token in its own sentence (the allowance or capacity). */
    data class Refused(val failure: FailureText) : HqVoiceEndReason

    data class Failed(val failure: FailureText) : HqVoiceEndReason
}

/** One finished piece of the transcript. */
data class HqVoiceSegment(val id: String, val text: String, val fromMember: Boolean)

/**
 * A proposal the member has not resolved yet, or one just resolved.
 *
 * ⛔ A TAP WHOSE ANSWER WAS LOST DOES NOT END IT, and is not "could not be made": the change may
 * have been made. The service takes a proposal once, so the next tap says what became of it.
 */
data class HqVoiceProposalCard(
    val proposal: HqVoiceProposal,
    val outcome: HqResolutionStatus? = null,
    val isWorking: Boolean = false,
    /** What the service said to the last tap that did not resolve it. */
    val refusal: UiText? = null,
    /** Whether that ended it: handled already, too old, or unknown. */
    val isOver: Boolean = false,
) {
    val id: String get() = proposal.proposalId

    /** Whether it can be tapped. ⛔ One tap at a time. */
    val isOpen: Boolean get() = outcome == null && !isOver && !isWorking

    /** ⛔ THE VOICE MAY HAVE RESOLVED IT MEANWHILE, and then its outcome stands. */
    internal fun refused(failure: ApiResult.Failure): HqVoiceProposalCard {
        if (outcome != null) return copy(isWorking = false)
        val code = failure.code()
        val refusal = when (code) {
            ALREADY_RESOLVED_CODE -> UiText.Resource(R.string.hq_voice_already_handled)
            EXPIRED_CODE -> UiText.Resource(R.string.hq_voice_expired)
            else -> failure.toFailureText().message
        }
        return copy(isWorking = false, refusal = refusal, isOver = code in ENDING_CODES)
    }

    private companion object {
        const val ALREADY_RESOLVED_CODE = "already_resolved"
        const val EXPIRED_CODE = "expired"
        val ENDING_CODES = setOf(ALREADY_RESOLVED_CODE, EXPIRED_CODE, "not_found", "invalid_request")
    }
}
