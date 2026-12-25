// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

import com.distronode.districtai.core.model.DeskMessage
import com.distronode.districtai.core.model.DeskMessageAuthor
import java.time.Duration
import java.time.Instant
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
 * ⛔ AND THE SAME WORDS ARE NOT ALWAYS THE SAME REPLY. "Thanks!" written an hour after one that failed
 * is another one, and with the old key the server would drop it and answer as if it were sent. So a
 * key ends ten minutes after the latest failure, and as soon as the thread, read again, shows the reply.
 *
 * ⚠️ HELD BY THE ViewModel THAT HOLDS THE DRAFT, so it is per workspace and per ticket and lives
 * exactly as long as the words it belongs to: through a rotation, not past leaving the screen.
 */
internal class DeskRetryKey<T : Any>(private val now: () -> Instant = Instant::now) {

    /**
     * @param seen the ids of the messages the thread had at the first try.
     * @param failed when the latest try failed, or null while it is on its way.
     */
    private data class Sent(val key: String, val first: Instant, val seen: Set<String>, val failed: Instant? = null)

    /** ⚠️ Every content that has not succeeded, so words changed and then changed back keep their first key. */
    private val pending = mutableMapOf<T, Sent>()

    /**
     * The key to send [content] with: the one its earlier attempts used, or a new UUID, which the
     * routes require.
     *
     * @param thread what the ticket replied to shows now; nothing for a new ticket.
     */
    fun keyFor(content: T, thread: List<DeskMessage> = emptyList()): String {
        val at = now()
        val held = pending[content]?.takeIf { it.failed == null || Duration.between(it.failed, at) <= KEPT_FOR }
        val sent = held?.copy(failed = null)
            ?: Sent(UUID.randomUUID().toString(), first = at, seen = thread.mapTo(mutableSetOf()) { it.id })
        pending[content] = sent
        return sent.key
    }

    /** The write sent with [key] failed: for a while, the same content is its retry. */
    fun failed(key: String) {
        val at = now()
        pending.replaceAll { _, sent -> if (sent.key == key) sent.copy(failed = at) else sent }
    }

    /**
     * The replies that failed and are in [thread], read again: they were posted, only their answer was
     * lost, and their keys end. One still on its way is left to its own answer.
     */
    fun settle(thread: List<DeskMessage>): Set<T> {
        val posted = pending.filter { (content, sent) ->
            sent.failed != null && thread.any { it.isReply(content, sent) }
        }.keys
        pending -= posted
        return posted
    }

    /** ⚠️ The time as well as the id: a colleague's same words from before the try may not have been on screen. */
    private fun DeskMessage.isReply(content: T, sent: Sent): Boolean {
        val at = runCatching { Instant.parse(createdAt) }.getOrNull() ?: return false
        return knownAuthor == DeskMessageAuthor.TEAM &&
            content == body.trim() &&
            id !in sent.seen &&
            at >= sent.first - CLOCK_SLACK
    }

    /**
     * The write sent with [key] succeeded, so the next one is new even when it says the same.
     *
     * ⚠️ THIS WRITE'S KEY ONLY. Another content that failed may have been written too, and still
     * needs its own.
     */
    fun succeeded(key: String) {
        pending.values.removeAll { it.key == key }
    }

    /** The form these writes were typed into is gone, so whatever is written next is new. */
    fun clear() = pending.clear()

    private companion object {
        val KEPT_FOR: Duration = Duration.ofMinutes(10)

        /** How far this device's clock may run ahead of the server's. */
        val CLOCK_SLACK: Duration = Duration.ofMinutes(1)
    }
}
