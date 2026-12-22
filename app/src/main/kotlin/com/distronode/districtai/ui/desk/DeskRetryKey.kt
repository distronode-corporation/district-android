// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

import java.util.UUID

/**
 * The idempotency key of a desk write that has not succeeded yet.
 *
 * ⛔ ONE KEY PER CONTENT, HOWEVER MANY ATTEMPTS. When a write reaches the server and its answer is
 * lost, only the same key lets the server see the next attempt as the same write.
 *
 * ⛔ CHANGED CONTENT GETS A NEW KEY, and so does the next write after a success: a key kept for them
 * would make the server drop a different reply or ticket as a repeat.
 *
 * ⚠️ HELD BY THE ViewModel THAT HOLDS THE DRAFT, so it is per workspace and per ticket and lives
 * exactly as long as the words it belongs to: through a rotation, not past leaving the screen.
 */
internal class DeskRetryKey<T : Any> {

    /** ⚠️ Every content that has not succeeded, so words changed and then changed back keep their first key. */
    private val pending = mutableMapOf<T, String>()

    /** The key to send [content] with: the one its earlier attempts used, or a new UUID, which the routes require. */
    fun keyFor(content: T): String = pending.getOrPut(content) { UUID.randomUUID().toString() }

    /**
     * The write sent with [key] succeeded, so the next one is new even when it says the same.
     *
     * ⚠️ THIS WRITE'S KEY ONLY. Another content that failed may have been written too, and still
     * needs its own.
     */
    fun succeeded(key: String) {
        pending.values.remove(key)
    }

    /** The form these writes were typed into is gone, so whatever is written next is new. */
    fun clear() = pending.clear()
}
