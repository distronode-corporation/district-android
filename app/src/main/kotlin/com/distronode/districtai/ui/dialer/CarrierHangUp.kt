// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.dialer

import com.distronode.districtai.call.NetworkReturn
import com.distronode.districtai.core.data.CallControlRepository
import com.distronode.districtai.core.data.HangUpOutcome
import com.distronode.districtai.core.network.ApiResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The request that ends ONE placed call at the carrier.
 *
 * ⛔ ONE PER CALL, AND IT OUTLIVES THE SCREEN AND THE NEXT CALL. [callId] is the only name the carrier leg
 * has on this device, so what is still to be sent for it stays with it.
 *
 * ⚠️ ONE ANSWERED REQUEST. The route is idempotent, so a second send would be safe; this exists so that
 * the paths that can reach it — the ordinary hang-up, the dial that comes back after one, and a room
 * that is over — do not each spend a request on a call nobody is on.
 */
internal class CarrierHangUp(
    private val callId: String,
    private val workspaceId: String,
    private val repository: CallControlRepository,
    private val network: NetworkReturn,
    /** ⛔ Outlives `onCleared`, which is one of the moments a request is sent. */
    private val scope: CoroutineScope,
    private val onOutcome: (HangUpOutcome) -> Unit,
) {
    private enum class Step {
        NOT_ASKED,
        SENDING,

        /** Sending, and the person has hung up, closed the summary or left since. */
        SENDING_ASKED_AGAIN,

        /** ⛔ The call may still be up at the carrier. */
        FAILED,
        ANSWERED,
    }

    private var step = Step.NOT_ASKED

    /** ⚠️ Set once the one automatic repeat has been arranged, whatever became of it. */
    private var repeated = false

    /**
     * Ask the server to end the carrier leg. ⛔ Fire and forget.
     *
     * ⛔ A FAILED REQUEST IS SENT AGAIN BY THE PERSON ([byPerson]): Hang up, closing the summary, or leaving
     * the screen. What they do while it is on its way counts as well.
     *
     * ⛔ AND ONCE BY ITSELF, WHEN THE CONNECTION IS BACK. A room is most often lost because the device is
     * offline, and then this fails too, while the person may be done with the phone. ⚠️ Only then: a
     * refusal is an answer a second attempt does not change.
     */
    fun request(byPerson: Boolean = false) {
        when (step) {
            Step.NOT_ASKED -> send()
            Step.FAILED -> if (byPerson) send()
            Step.SENDING -> if (byPerson) step = Step.SENDING_ASKED_AGAIN
            Step.SENDING_ASKED_AGAIN, Step.ANSWERED -> Unit
        }
    }

    private fun send() {
        step = Step.SENDING
        scope.launch {
            val outcome = repository.hangUp(workspaceId, callId)
            onOutcome(outcome)
            val askedAgain = step == Step.SENDING_ASKED_AGAIN
            step = if (outcome is HangUpOutcome.NotEnded) Step.FAILED else Step.ANSWERED
            when {
                askedAgain -> request(byPerson = true)
                outcome is HangUpOutcome.NotEnded && outcome.failure is ApiResult.NetworkFailure -> repeatOnReturn()
            }
        }
    }

    private suspend fun repeatOnReturn() {
        if (repeated) return
        repeated = true
        // ⚠️ Not for ever: long after the call, nobody is on the other end either.
        withTimeoutOrNull(RETURN_LIMIT_MILLIS) { network.await() } ?: return
        if (step == Step.FAILED) send()
    }

    private companion object {
        const val RETURN_LIMIT_MILLIS = 10 * 60 * 1000L
    }
}
