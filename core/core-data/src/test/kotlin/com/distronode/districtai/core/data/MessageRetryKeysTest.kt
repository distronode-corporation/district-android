// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.data

import com.distronode.districtai.core.model.SendMessageRequest
import com.distronode.districtai.core.model.TimelineEvent
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.RefreshNotSentException
import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The key of a message whose answer was lost: the same one for its retry, and never the same one for
 * another message with the same words.
 */
class MessageRetryKeysTest {

    private val start = Instant.parse("2026-10-02T09:00:00Z")
    private var time = start
    private val keys = MessageRetryKeys { time }

    private val hello = SendMessageRequest(workspaceId = "ws-1", to = TO, body = "Hello", channel = "sms")
    private val lost = ApiResult.NetworkFailure(IOException("x"))
    private val nothing = WentOut(emptySet(), latest = false)

    private fun at(seconds: Long) {
        time = start.plusSeconds(seconds)
    }

    private fun conflict(code: String) = ApiResult.HttpFailure(status = 409, message = "", code = code)

    private fun event(id: String = "m-2", seconds: Long = 1) = TimelineEvent(
        id = id,
        type = "sms",
        timestamp = start.plusSeconds(seconds).toString(),
        direction = "outbound",
        body = "Hello",
        status = "sent",
    )

    /** Sends [message] and fails with [failure]; its key. */
    private fun fail(message: SendMessageRequest = hello, failure: ApiResult.Failure = lost): String? {
        val sent = keys.keyed(message)
        keys.answered(sent, failure)
        return sent.idempotencyKey
    }

    @Test
    fun `a key ends ten minutes after the attempt that failed, and never while it is on its way`() {
        val first = keys.keyed(hello)
        assertEquals(hello, first.copy(idempotencyKey = null))
        at(5_000)
        assertEquals(first, keys.keyed(hello))
        keys.answered(first, lost)
        at(5_600)
        assertEquals(first, keys.keyed(hello))
        keys.answered(first, lost)
        at(6_201)
        assertNotEquals(first, keys.keyed(hello))
    }

    @Test
    fun `an answer ends the key or keeps it, and says whether the message may have gone`() {
        val cases = listOf(
            Triple(conflict("message_send_unconfirmed"), false, true),
            Triple(conflict("message_send_in_progress"), true, true),
            Triple(conflict("whatsapp_window_closed"), true, false),
            Triple(ApiResult.HttpFailure(status = 502, message = ""), true, true),
            Triple(ApiResult.DecodeFailure(IOException("x"), ""), true, true),
            Triple(ApiResult.Forbidden("no"), true, false),
            Triple(ApiResult.RateLimited("later"), true, false),
            Triple(ApiResult.NetworkFailure(RefreshNotSentException()), true, false),
            Triple(lost, true, true),
        )
        for ((failure, isKept, mayHaveGone) in cases) {
            val keys = MessageRetryKeys { time }
            val sent = keys.keyed(hello)
            keys.answered(sent, failure)
            assertEquals("$failure", mayHaveGone, keys.mayHaveGone(TO, failure))
            assertEquals("$failure", isKept, keys.keyed(hello) == sent)
        }
        val sent = keys.keyed(hello)
        keys.answered(sent, ApiResult.Success("m-1"))
        assertNotEquals(sent, keys.keyed(hello))
    }

    @Test
    fun `a refusal after a lost answer leaves the first one unsure`() {
        fail()
        fail(failure = ApiResult.Forbidden("no"))
        assertTrue(keys.mayHaveGone(TO, ApiResult.Forbidden("no")))
        assertFalse("another person's", keys.mayHaveGone(OTHER, ApiResult.Forbidden("no")))
        assertEquals(WentOut(setOf(hello), latest = true), keys.wentOut(TO, listOf(event())))
    }

    @Test
    fun `only the message itself, new in the thread and gone out, ends its key`() {
        keys.wentOut(TO, listOf(event("m-1", seconds = 0)))
        val sent = keys.keyed(hello)
        assertEquals("on its way", nothing, keys.wentOut(TO, listOf(event())))
        // The thread read meanwhile is not what it held when the message went.
        keys.answered(sent, lost)
        val others = listOf(
            event("m-1", seconds = 0),
            event(seconds = -61),
            event().copy(timestamp = "yesterday"),
            event().copy(direction = "inbound"),
            event().copy(type = "whatsapp"),
            event().copy(body = "Hello again"),
            event().copy(mediaUrls = listOf("https://example.com/a.png")),
            event().copy(status = "queued"),
            event().copy(status = "failed"),
            event().copy(status = "undelivered"),
        )
        for (other in others) assertEquals("$other", nothing, keys.wentOut(TO, listOf(other)))
        assertEquals("another thread", nothing, keys.wentOut(OTHER, listOf(event())))
        assertEquals(sent, keys.keyed(hello))
        keys.answered(sent, lost)

        assertEquals(WentOut(setOf(hello), latest = true), keys.wentOut(TO, listOf(event())))
        assertNotEquals(sent, keys.keyed(hello))
    }

    @Test
    fun `an email is told by its subject too`() {
        val mail = hello.copy(channel = "email", subject = "Friday")
        fail(mail)
        val event = event().copy(type = "email", subject = "Monday")
        assertEquals(nothing, keys.wentOut(TO, listOf(event)))
        assertEquals(WentOut(setOf(mail), latest = true), keys.wentOut(TO, listOf(event.copy(subject = "Friday"))))
    }

    @Test
    fun `a message refused outright is not looked for`() {
        fail(failure = ApiResult.Forbidden("no"))
        assertEquals(nothing, keys.wentOut(TO, listOf(event())))
    }

    @Test
    fun `one found after ten minutes is over, but words written since are another message`() {
        val key = fail()
        at(601)
        assertEquals(WentOut(emptySet(), latest = true), keys.wentOut(TO, listOf(event())))
        assertNotEquals(key, keys.keyed(hello).idempotencyKey)
    }

    @Test
    fun `the draft of a message found gone out is known for ten minutes, until something is written`() {
        val media = listOf("https://example.com/a.png")
        fail()
        keys.wentOut(TO, listOf(event()))

        assertTrue(keys.isGoneOut(TO, "${hello.body} ", emptyList()))
        assertFalse(keys.isGoneOut(OTHER, hello.body, emptyList()))
        assertFalse(keys.isGoneOut(TO, "Bye", emptyList()))
        assertFalse(keys.isGoneOut(TO, hello.body, media))
        keys.writtenTo(OTHER)
        at(600)
        assertTrue(keys.isGoneOut(TO, hello.body, emptyList()))
        at(601)
        assertFalse(keys.isGoneOut(TO, hello.body, emptyList()))
        keys.wentOut(TO, emptyList())
        at(0)
        assertFalse("and is forgotten then", keys.isGoneOut(TO, hello.body, emptyList()))

        fail()
        keys.wentOut(TO, listOf(event()))
        keys.writtenTo(TO)
        assertFalse(keys.isGoneOut(TO, hello.body, emptyList()))
    }

    @Test
    fun `a template found gone out is nobody's draft`() {
        val template = hello.copy(templateId = "t-1", templateVariables = listOf("Ada"))
        fail(template)
        keys.wentOut(TO, listOf(event()))
        assertFalse(keys.isGoneOut(TO, hello.body, emptyList()))
    }

    @Test
    fun `an earlier message found does not clear the failure of the latest one`() {
        fail()
        fail(hello.copy(body = "Bye"))
        assertEquals(WentOut(setOf(hello), latest = false), keys.wentOut(TO, listOf(event())))
    }

    @Test
    fun `only the newest sixteen are kept`() {
        val first = fail()
        repeat(16) { fail(hello.copy(body = "$it")) }
        assertNotEquals(first, keys.keyed(hello).idempotencyKey)
    }

    private companion object {
        const val TO = "+14165550142"
        const val OTHER = "+14165550143"
    }
}
