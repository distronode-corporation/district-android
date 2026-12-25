// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.data

import com.distronode.districtai.core.model.SendMessageRequest
import com.distronode.districtai.core.model.TimelineEvent
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.RefreshNotSentException
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The idempotency keys of the messages that are not known to have gone out.
 *
 * ⛔ ONE KEY PER MESSAGE, HOWEVER MANY ATTEMPTS. When a send reaches the server and its answer is lost,
 * only the same key lets the server see the next attempt as the same message.
 *
 * ⛔ AND THE SAME WORDS ARE NOT ALWAYS THE SAME MESSAGE. "Thanks!" written an hour after one that
 * failed is another one, and with the old key the server would answer as if it were sent. So a key
 * lives for ten minutes after the attempt that failed. It ends at once when the thread, read again,
 * shows the message gone out, and when the server says that the key never sends again.
 *
 * ⛔ ONLY A MESSAGE THAT MAY HAVE GONE OUT IS LOOKED FOR THERE. One the server refused did not, and the
 * same words in the thread are a colleague's.
 *
 * ⚠️ HELD BY THE REPOSITORY, NOT BY A ViewModel: a thread left and opened again has its words back
 * from the draft, and sending them is still the same retry.
 */
internal class MessageRetryKeys(private val now: () -> Instant = Instant::now) {

    /**
     * @param first when the first attempt went.
     * @param seen the ids of the events the thread had then.
     * @param failed when the latest attempt failed, or null while it is on its way.
     * @param maybeSent whether the answer to an attempt was lost.
     */
    private data class Sent(
        val key: String,
        val first: Instant,
        val seen: Set<String>,
        val failed: Instant? = null,
        val maybeSent: Boolean = false,
    )

    /** ⚠️ In the order sent, the latest last. The messages are without their key. */
    private val pending = LinkedHashMap<SendMessageRequest, Sent>()

    /**
     * The messages that went out after all, and when their last attempt failed. ⚠️ A saved draft can
     * still hold their words.
     */
    private val goneOut = mutableMapOf<SendMessageRequest, Instant>()

    /** The thread read last: the address it replies to, and its events. */
    private var shown: Pair<String, Set<String>> = "" to emptySet()

    /** [message] with the key its earlier attempts had, or a new one. */
    @Synchronized
    fun keyed(message: SendMessageRequest): SendMessageRequest {
        val at = now()
        val sent = pending.remove(message)?.takeIf { it.isKept(at) }?.copy(failed = null)
            ?: Sent(
                key = UUID.randomUUID().toString(),
                first = at,
                seen = shown.second.takeIf { shown.first == message.to }.orEmpty(),
            )
        if (pending.size == KEPT) pending -= pending.keys.first()
        pending[message] = sent
        return message.copy(idempotencyKey = sent.key)
    }

    /** What the send of [keyed] came to. */
    @Synchronized
    fun answered(keyed: SendMessageRequest, result: ApiResult<*>) {
        val message = keyed.copy(idempotencyKey = null)
        val sent = pending[message]?.takeIf { it.key == keyed.idempotencyKey } ?: return
        if (result !is ApiResult.Failure || result.code() == UNCONFIRMED) {
            pending -= message
        } else {
            pending[message] =
                sent.copy(failed = now(), maybeSent = sent.maybeSent || result.mayHaveGone())
        }
    }

    /**
     * Whether a message to [to] that failed with [failure] may have gone out all the same, by this
     * attempt or an earlier one. The thread is read again then.
     */
    @Synchronized
    fun mayHaveGone(to: String, failure: ApiResult.Failure): Boolean =
        failure.code() == UNCONFIRMED || failure.mayHaveGone() ||
            pending.entries.lastOrNull { it.key.to == to }?.value?.maybeSent == true

    /**
     * Looks in [events], the thread that reaches [to] read again, for the messages that failed: those
     * in it went out, only their answer was lost, and their keys end. One still on its way is left to
     * its own answer.
     */
    @Synchronized
    fun wentOut(to: String, events: List<TimelineEvent>): WentOut {
        val at = now()
        shown = to to events.mapTo(mutableSetOf()) { it.id }
        val latest = pending.keys.lastOrNull { it.to == to }
        val gone = pending.filter { (message, sent) ->
            message.to == to && sent.failed != null && sent.maybeSent && events.any { it.isIt(message, sent) }
        }
        pending -= gone.keys
        val kept = gone.filterValues { it.isKept(at) }
        goneOut.values.removeAll { !it.isRetry(at) }
        kept.forEach { (message, sent) -> sent.failed?.let { goneOut[message] = it } }
        return WentOut(messages = kept.keys, latest = latest in gone.keys)
    }

    /**
     * Whether the draft of the thread that reaches [to], [body] with [mediaUrls], is a message that went
     * out after all. ⛔ It was saved when the message had failed, and is not there to be sent again.
     */
    @Synchronized
    fun isGoneOut(to: String, body: String, mediaUrls: List<String>): Boolean {
        val at = now()
        return goneOut.any { (message, failed) ->
            message.to == to && message.templateId == null &&
                message.body.trim() == body.trim() && message.mediaUrls == mediaUrls && failed.isRetry(at)
        }
    }

    /**
     * Something is written to [to]: a draft saved from here on is a new message, also with the same
     * words.
     */
    @Synchronized
    fun writtenTo(to: String) {
        goneOut.keys.removeAll { it.to == to }
    }

    /** Whether the same content is still a retry [at] this time. */
    private fun Sent.isKept(at: Instant): Boolean = failed == null || failed.isRetry(at)

    /** Whether the same content is still a retry [at] this time of an attempt that failed now. */
    private fun Instant.isRetry(at: Instant): Boolean = Duration.between(this, at) <= KEPT_FOR

    /** ⚠️ The time as well as the id: the same words from before the attempt may not have been on screen. */
    private fun TimelineEvent.isIt(message: SendMessageRequest, sent: Sent): Boolean {
        val at = runCatching { Instant.parse(timestamp) }.getOrNull() ?: return false
        return hasLeft && type == message.channel && says(message) &&
            id !in sent.seen && at >= sent.first - CLOCK_SLACK
    }

    /** ⚠️ Not one still waiting, which may yet be refused, nor one that was not delivered. */
    private val TimelineEvent.hasLeft: Boolean get() = direction == "outbound" && status !in NOT_LEFT

    /**
     * ⛔ A REFUSAL, AND A REQUEST THAT WAS NEVER SENT, SENT NOTHING. Anything else lost the answer.
     *
     * ⚠️ EXCEPT [IN_PROGRESS]: an earlier attempt is still being sent.
     */
    private fun ApiResult.Failure.mayHaveGone(): Boolean = when (this) {
        is ApiResult.HttpFailure -> status >= SERVER_ERROR || code == IN_PROGRESS
        is ApiResult.NetworkFailure -> cause !is RefreshNotSentException
        is ApiResult.RegionsDegraded, is ApiResult.DecodeFailure -> true
        is ApiResult.Unauthorized, is ApiResult.Forbidden,
        is ApiResult.NotFound, is ApiResult.RateLimited,
        -> false
    }

    private companion object {
        const val SERVER_ERROR = 500
        const val IN_PROGRESS = "message_send_in_progress"
        const val UNCONFIRMED = "message_send_unconfirmed"
        val NOT_LEFT = setOf("queued", "failed", "undelivered")

        /** How many are kept: only the newest are likely to be sent again. */
        const val KEPT = 16
        val KEPT_FOR: Duration = Duration.ofMinutes(10)

        /** How far this device's clock may run ahead of the server's. */
        val CLOCK_SLACK: Duration = Duration.ofMinutes(1)
    }
}

private fun TimelineEvent.says(message: SendMessageRequest): Boolean =
    body.trim() == message.body.trim() &&
        mediaUrls.size == message.mediaUrls.size &&
        (message.subject == null || subject == message.subject)

private fun ApiResult.Failure.code(): String? = (this as? ApiResult.HttpFailure)?.code

/**
 * The messages that failed and that the thread shows gone out.
 *
 * @param messages those that are still a retry, so words of theirs in the box are not to be sent again.
 * @param latest whether the latest one did, which is the one whose failure is on screen.
 */
data class WentOut(val messages: Set<SendMessageRequest>, val latest: Boolean)
