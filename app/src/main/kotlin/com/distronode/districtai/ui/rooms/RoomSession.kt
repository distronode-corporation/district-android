// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.rooms

import com.distronode.districtai.call.MediaSwitch
import com.distronode.districtai.core.media.CallEngine
import com.distronode.districtai.core.media.EngineLifetime
import com.distronode.districtai.core.model.RoomTokenResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * One engine and what belongs to it, from its creation to its end.
 *
 * ⛔ EVERY SUSPENDING CALL ON [engine] BUT THE END'S OWN GOES THROUGH [use], so the engine is not
 * freed under one, and a token that arrives after the user left joins nothing.
 *
 * @param scope outlives the screen by the length of the disconnect. See [ActiveRoomViewModel].
 */
internal class RoomSession(val engine: CallEngine, private val scope: CoroutineScope) {

    private val lifetime = EngineLifetime(engine::release)
    private var disconnected = false
    private var closing: Job? = null

    /** ⛔ ONE-WAY: the person left, or the room ended. Nothing is turned on from here on. */
    var over = false
        private set

    /** Whether the engine was in the room. ⚠️ A join that fails can report a disconnect of its own. */
    var joined = false
        private set

    // ⚠️ A press still waiting its turn when the session ends turns nothing on.
    val microphone = MediaSwitch({ engine.isMicrophoneEnabled.value }) { on ->
        if (!over) engine.setMicrophoneEnabled(on)
    }
    val camera = MediaSwitch({ engine.isCameraEnabled.value }) { on ->
        if (!over) engine.setCameraEnabled(on)
    }

    suspend fun use(block: suspend () -> Unit) = lifetime.use(block)

    /** Join with [token], and answer why it did not. ⚠️ Inside [use]. */
    suspend fun connect(token: RoomTokenResponse): Throwable? {
        // ⛔ `takeIf { isNotBlank() }` IS LOAD-BEARING, NOT DEFENSIVE TIDYING. `E2eeInfo.key`
        // defaults to blank so a `{"e2ee":{}}` body decodes rather than throwing, and an empty
        // passphrase is not "no encryption" — it derives a real AES key that nobody else on the
        // call derives. Forwarding it would join the room and then hear nothing, which reads as a
        // media fault rather than a key fault. A null here joins unencrypted, which is correct for
        // every `call_` room and is the honest answer when the server sent us no usable key.
        val failure = runCatching {
            engine.connect(token.url, token.token, token.e2ee?.key?.takeIf { it.isNotBlank() })
        }.exceptionOrNull()
        // ⛔ LEFT WHILE THE JOIN WAS IN FLIGHT: [disconnect] already ran, but it may have reached the
        // engine BEFORE this connect resolved, and nothing orders the two inside the SDK. So the room
        // could be left joined after the user had left. The same guard `CallSessionCore.connect`
        // carries for a hang-up: a disconnect issued now, after the connect has resolved, whatever it
        // resolved to (a cancellation included). ⚠️ In THIS coroutine and `NonCancellable`, not in
        // [scope]: leaving cancels that scope once its own disconnect finishes, and a disconnect
        // launched into a cancelled scope never runs.
        if (over) withContext(NonCancellable) { engine.disconnect() }
        // ⛔ CANCELLATION IS NOT A FAILED JOIN, AND IT IS RETHROWN. Caught, it painted `Failed` with
        // a coroutine-internals message over a teardown and let the cancelled coroutine carry on.
        if (failure is CancellationException) throw failure
        joined = failure == null
        return failure
    }

    /** From this moment on. The leaving itself is [disconnect] and [close]. */
    fun end() {
        over = true
    }

    /** Leave the room, once. The engine is still there until [close]. */
    suspend fun disconnect() {
        end()
        if (disconnected) return
        disconnected = true
        engine.disconnect()
    }

    /**
     * Leave the room and free the engine, once whatever is still running on it has ended.
     *
     * ⚠️ UNDISPATCHED, so it has begun before the caller can cancel [scope], and what has begun is
     * finished: see [EngineLifetime.release].
     */
    fun close(): Job = closing ?: scope.launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            disconnect()
        } finally {
            lifetime.release()
        }
    }.also { closing = it }
}
