// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.dialer

import com.distronode.districtai.call.NetworkReturn
import com.distronode.districtai.core.data.CallControlRepository
import com.distronode.districtai.core.data.HangUpOutcome
import com.distronode.districtai.core.network.ApiResult
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A call the server has placed. */
internal class PlacedCall(
    val workspaceId: String,
    val callId: String,
    /** The session that placed it. */
    val session: Long,
)

/**
 * The request that ends ONE placed call at the carrier.
 *
 * ⛔ ONE PER CALL, AND IT OUTLIVES THE SCREEN AND THE NEXT CALL. [PlacedCall.callId] is the only name the
 * carrier leg has on this device, so what is still to be sent for it stays with it.
 *
 * ⚠️ ONE ANSWERED REQUEST. The route is idempotent, so a second send would be safe; this exists so that
 * the paths that can reach it — the ordinary hang-up, the dial that comes back after one, and a room
 * that is over — do not each spend a request on a call nobody is on.
 */
internal class CarrierHangUp(
    private val call: PlacedCall,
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

        /** ⛔ The call may still be up at the carrier, and so it may after [LOST]. */
        FAILED,

        /** Failed with the connection: this one is also sent again by itself. */
        LOST,
        ANSWERED,
    }

    private var step = Step.NOT_ASKED

    private var sending: Job? = null

    /** ⚠️ The session at the last press, not when its request goes out: that one can have to wait. */
    private var askedIn = call.session

    /** ⚠️ Set once the automatic repeats have been arranged, whatever became of them. */
    private var repeating = false

    /**
     * Ask the server to end the carrier leg. ⛔ Fire and forget.
     *
     * ⛔ A FAILED REQUEST IS SENT AGAIN BY THE PERSON ([byPerson]): Hang up, closing the summary, or leaving
     * the screen. What they do while it is on its way counts as well.
     *
     * ⛔ AND A FEW TIMES BY ITSELF, WHEN THE CONNECTION IS BACK. A room is most often lost because the
     * device is offline, and then this fails too, while the person may be done with the phone. ⚠️ Only
     * then: a refusal is an answer a second attempt does not change. ⛔ THOSE REPEATS BELONG TO THE
     * SESSION THAT PLACED THE CALL, and end with it.
     */
    fun request(byPerson: Boolean = false) {
        if (byPerson || step == Step.NOT_ASKED) askedIn = repository.session
        when (step) {
            Step.NOT_ASKED -> send(askedIn)
            Step.FAILED, Step.LOST -> if (byPerson) send(askedIn)
            Step.SENDING -> if (byPerson) step = Step.SENDING_ASKED_AGAIN
            Step.SENDING_ASKED_AGAIN, Step.ANSWERED -> Unit
        }
    }

    /** [session]: send only while this one is current. */
    private fun send(session: Long) {
        step = Step.SENDING
        sending = scope.launch {
            val outcome = repository.hangUp(call.workspaceId, call.callId, session)
            onOutcome(outcome)
            val askedAgain = step == Step.SENDING_ASKED_AGAIN
            step = when {
                outcome !is HangUpOutcome.NotEnded -> Step.ANSWERED
                outcome.failure is ApiResult.NetworkFailure -> Step.LOST
                else -> Step.FAILED
            }
            if (askedAgain && step != Step.ANSWERED) send(askedIn)
            if (step == Step.LOST) scope.launch { repeatOnReturn() }
        }
    }

    /**
     * ⚠️ SEVERAL, WITH A PAUSE BEFORE EACH. On a weak signal Android can go on calling the network
     * working for a while after nothing gets through, so the wait can end at once and that repeat fail too.
     */
    private suspend fun repeatOnReturn() {
        if (repeating) return
        repeating = true
        // ⚠️ Not for ever: long after the call, nobody is on the other end either.
        withTimeoutOrNull(RETURN_LIMIT_MILLIS) {
            for (pause in REPEAT_PAUSES_MILLIS) {
                delay(pause)
                if (!connected() || !lostAgain()) break
            }
        }
    }

    /** Sends one repeat. True when that is lost too, which is the only reason for another. */
    private suspend fun lostAgain(): Boolean {
        if (step == Step.LOST) send(call.session)
        // ⚠️ Also one the person sent meanwhile: what it finds decides about the next.
        while (step == Step.SENDING || step == Step.SENDING_ASKED_AGAIN) sending?.join()
        return step == Step.LOST
    }

    /**
     * ⛔ FALSE WHEN THE PLATFORM CANNOT BE ASKED: it refuses the question by throwing, and nothing above
     * here would catch that. The person can still send the request.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun connected(): Boolean = try {
        network.await()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    private companion object {
        const val RETURN_LIMIT_MILLIS = 10 * 60 * 1000L
        val REPEAT_PAUSES_MILLIS = longArrayOf(5_000L, 30_000L, 120_000L)
    }
}
