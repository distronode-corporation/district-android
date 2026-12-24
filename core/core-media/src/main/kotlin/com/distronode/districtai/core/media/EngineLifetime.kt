// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.media

import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * When one engine may be freed: once, and after the last thing running on it has ended.
 *
 * ⛔ LEAVING A ROOM IS NOT ENOUGH AND FREEING IT AT ONCE IS TOO MUCH. A room that was only left keeps
 * its WebRTC factory and threads, its audio module and its graphics context for the life of the
 * process, one set per call. Freed under a join or a microphone still being published, those are
 * native objects taken away from code that is using them. A hang-up lands during either, so the owner
 * runs its work through [use] and ends with [release], which waits for it.
 *
 * ⚠️ MAIN THREAD ONLY, like the owners: nothing here orders a [use] against a [release] on another.
 *
 * @param free the engine's own `release`.
 */
class EngineLifetime(private val free: () -> Unit) {

    private val uses = Job()
    private var ending = false

    /** Run [block] on the engine. ⛔ Nothing runs once [release] has begun: there may be no engine left. */
    suspend fun use(block: suspend () -> Unit) {
        if (ending) return
        val running = Job(uses)
        try {
            block()
        } finally {
            running.complete()
        }
    }

    /**
     * Free the engine once every [use] has ended.
     *
     * ⚠️ AFTER THE OWNER'S DISCONNECT, which is what makes a join in flight end. Idempotent, and a
     * cancelled caller still frees it. ⛔ Never from inside a [use]: it would wait for itself.
     */
    suspend fun release() {
        if (ending) return
        ending = true
        withContext(NonCancellable) {
            uses.complete()
            uses.join()
            free()
        }
    }
}
