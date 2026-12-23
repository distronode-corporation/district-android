// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One media control of a room or a phone call, the microphone or the camera.
 *
 * ⛔ A PRESS TURNS OVER WHAT WAS LAST ASKED FOR, NOT WHAT IS ON. The first publish takes a round trip,
 * and a second press during it that read the engine would ask for the same thing again: two quick
 * presses, on and off, left the camera on. The changes are made one at a time, in order.
 *
 * ⚠️ THE OWNER'S OWN CHANGE ([turnTo]) IS NOT A PRESS. The button says Unmute until a join's publish is
 * done, so a press during it asks for on, as the person read it, and not for the opposite of the join.
 *
 * @param isOn what the engine reports. @param set the engine's own change.
 */
internal class MediaSwitch(private val isOn: () -> Boolean, private val set: suspend (Boolean) -> Unit) {

    private val turn = Mutex()

    /** What the last press asked for, while any press is still waiting or running, or null. */
    private var wanted: Boolean? = null
    private var pending = 0

    /** The owner's own change. ⚠️ Throws what the SDK throws. */
    suspend fun turnTo(on: Boolean) = turn.withLock { set(on) }

    /** The person pressed the button. */
    suspend fun press() {
        val on = !(wanted ?: isOn())
        wanted = on
        pending += 1
        try {
            attemptMedia { turnTo(on) }
        } finally {
            pending -= 1
            if (pending == 0) wanted = null
        }
    }
}

/**
 * Ask the media SDK for a change it may refuse by throwing.
 *
 * ⛔ UNCAUGHT, THAT ENDS THE APP: a ViewModel's scope has no exception handler. The engine's own flag
 * moves only for a change that was made, so the control goes on saying what is so. A cancellation
 * goes on up. ⚠️ An `Error` (a broken native library) is not caught, as in `LiveKitHqVoiceEngine`.
 */
@Suppress("TooGenericExceptionCaught")
internal suspend fun attemptMedia(change: suspend () -> Unit) {
    try {
        change()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // Nothing changed, and the state already says so.
    }
}
