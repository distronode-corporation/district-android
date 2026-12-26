// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

import com.distronode.districtai.core.model.DeskMessage
import com.distronode.districtai.core.model.DeskMessageAuthor
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.RefreshNotSentException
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
 * key lives while its words stand in the box, where sending them is plainly a retry, and for ten
 * minutes after they left it; back in the box within that time, they stand there as before. It ends
 * at once when the thread, read again, shows the reply.
 *
 * ⛔ ONLY A WRITE THAT MAY HAVE BEEN POSTED IS LOOKED FOR THERE. One the server refused was not, and the
 * same words in the thread are a colleague's.
 *
 * ⚠️ HELD BY THE ViewModel THAT HOLDS THE DRAFT, so it is per workspace and per ticket and lives
 * exactly as long as the words it belongs to: through a rotation, not past leaving the screen.
 */
internal class DeskRetryKey<T : Any>(private val now: () -> Instant = Instant::now) {

    /**
     * @param seen the ids of the messages the thread had at the first try that may have posted it.
     * @param sending whether the latest try is on its way.
     * @param maybePosted whether the answer to a try was lost.
     * @param left when these words left the box after a failure, or null while they stand there.
     */
    private data class Sent(
        val key: String,
        val first: Instant,
        val seen: Set<String>,
        val sending: Boolean = true,
        val maybePosted: Boolean = false,
        val left: Instant? = null,
    )

    /**
     * Which failed replies the thread shows.
     *
     * @param latest the latest one, which is the one whose failure is on screen.
     * @param inBox the one still in the box.
     */
    data class Posted(val latest: Boolean, val inBox: Boolean)

    /** ⚠️ Every content that has not succeeded, so words changed and then changed back keep their first key. */
    private val pending = mutableMapOf<T, Sent>()

    /** The content sent last. */
    private var latest: T? = null

    /**
     * The key to send [content] with: the one its earlier attempts used, or a new UUID, which the
     * routes require.
     *
     * @param thread what the ticket replied to shows now; nothing for a new ticket.
     */
    fun keyFor(content: T, thread: List<DeskMessage> = emptyList()): String {
        val at = now()
        val held = pending[content]?.takeIf { it.isKept(at) }
        val sent = if (held != null && (held.sending || held.maybePosted)) {
            held.copy(sending = true, left = null)
        } else {
            // ⚠️ After a refusal too: nothing was posted yet, so what the thread shows now is not this reply.
            Sent(held?.key ?: UUID.randomUUID().toString(), first = at, seen = thread.mapTo(mutableSetOf()) { it.id })
        }
        pending[content] = sent
        latest = content
        return sent.key
    }

    /** Whether the same content is still a retry [at] this time. */
    private fun Sent.isKept(at: Instant): Boolean = left == null || Duration.between(left, at) <= KEPT_FOR

    /**
     * The write sent with [key] failed, and the box holds [box] now.
     *
     * @return whether it may have been posted all the same, by this try or an earlier one.
     */
    fun failed(key: String, failure: ApiResult.Failure, box: T?): Boolean {
        val content = pending.entries.firstOrNull { it.value.key == key }?.key ?: return false
        val sent = pending.getValue(content)
        val maybePosted = sent.maybePosted || failure.mayHaveLanded()
        pending[content] = sent.copy(sending = false, maybePosted = maybePosted)
        boxHolds(box)
        return maybePosted
    }

    /**
     * The box holds [content] now: every other content that failed has left it. Content that is back
     * while it is still a retry has not; back later, it stays another write.
     */
    fun boxHolds(content: T?) {
        val at = now()
        pending.replaceAll { held, sent ->
            when {
                sent.sending -> sent
                held != content -> sent.copy(left = sent.left ?: at)
                sent.isKept(at) -> sent.copy(left = null)
                else -> sent
            }
        }
    }

    /**
     * Looks in [thread], read again, for the replies that failed: those in it were posted, only their
     * answer was lost, and their keys end. One still on its way is left to its own answer.
     *
     * @param box what the reply box holds.
     */
    fun settle(thread: List<DeskMessage>, box: T): Posted {
        val at = now()
        val posted = pending.filter { (content, sent) ->
            !sent.sending && sent.maybePosted && thread.any { it.isReply(content, sent) }
        }
        pending -= posted.keys
        return Posted(latest = posted.keys.any { it == latest }, inBox = posted[box]?.isKept(at) == true)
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

    /**
     * ⛔ A REFUSAL, AND A REQUEST THAT WAS NEVER SENT, POSTED NOTHING. Anything else lost the answer.
     *
     * ⚠️ EXCEPT [STILL_OPENING]: an earlier try is still being saved, so it may yet be posted.
     */
    private fun ApiResult.Failure.mayHaveLanded(): Boolean = when (this) {
        is ApiResult.HttpFailure -> status >= SERVER_ERROR || code == STILL_OPENING
        is ApiResult.NetworkFailure -> cause !is RefreshNotSentException
        is ApiResult.RegionsDegraded, is ApiResult.DecodeFailure -> true
        is ApiResult.Unauthorized, is ApiResult.Forbidden,
        is ApiResult.NotFound, is ApiResult.RateLimited,
        -> false
    }

    private companion object {
        const val SERVER_ERROR = 500
        const val STILL_OPENING = "ticket_opening"
        val KEPT_FOR: Duration = Duration.ofMinutes(10)

        /** How far this device's clock may run ahead of the server's. */
        val CLOCK_SLACK: Duration = Duration.ofMinutes(1)
    }
}
