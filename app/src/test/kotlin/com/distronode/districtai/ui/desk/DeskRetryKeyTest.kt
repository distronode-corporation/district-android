// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

import com.distronode.districtai.core.model.DeskMessage
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.RefreshNotSentException
import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** How long a key is kept, and which message in the thread ends it. */
class DeskRetryKeyTest {

    private val start: Instant = Instant.parse("2026-12-24T12:00:00Z")
    private var now = start
    private val keys = DeskRetryKey<String> { now }

    private fun at(seconds: Long) {
        now = start.plusSeconds(seconds)
    }

    private fun message(id: String, author: String = "team", body: String = "Thanks!", seconds: Long = 1) =
        DeskMessage(id = id, authorType = author, body = body, createdAt = start.plusSeconds(seconds).toString())

    private val lost = ApiResult.NetworkFailure(IOException("the answer was lost"))
    private val refused = ApiResult.RateLimited("Too many replies")

    @Test
    fun `a key ends ten minutes after its words left the box`() {
        val first = keys.keyFor("Thanks!")
        keys.boxHolds("")
        at(5_000)
        assertEquals("one still on its way keeps its key", first, keys.keyFor("Thanks!"))
        keys.failed(first, lost, box = "Thanks!")
        at(50_000)
        assertEquals("standing in the box it is a retry", first, keys.keyFor("Thanks!"))
        keys.failed(first, lost, box = "")
        at(50_600)
        keys.boxHolds("Thanks!")
        at(60_000)
        assertEquals("back within ten minutes it stands there again", first, keys.keyFor("Thanks!"))
        keys.failed(first, lost, box = "Thanks!")
        keys.boxHolds("Thank you")
        at(60_500)
        // ⚠️ Typing goes on: the time is from when it left.
        keys.boxHolds("Thank you!")
        at(60_601)
        keys.boxHolds("Thanks!")
        assertNotEquals(first, keys.keyFor("Thanks!"))
        assertFalse("a key that is gone", keys.failed(first, lost, box = ""))
    }

    @Test
    fun `only the reply itself ends its key`() {
        val old = message("m1", seconds = -5)
        val key = keys.keyFor("Thanks!", listOf(old))
        val posted = message("m2", seconds = -30)
        val none = DeskRetryKey.Posted(latest = false, inBox = false)
        assertEquals("on its way", none, keys.settle(listOf(posted), "Thanks!"))

        keys.failed(key, lost, box = "Thanks!")
        val others = listOf(
            old,
            message("m3", author = "customer"),
            message("m4", body = "Thanks"),
            message("m5", seconds = -61),
            message("m6").copy(createdAt = "today"),
        )
        assertEquals(none, keys.settle(others, "Thanks!"))
        assertEquals(DeskRetryKey.Posted(latest = true, inBox = true), keys.settle(others + posted, "Thanks!"))
        assertNotEquals(key, keys.keyFor("Thanks!"))
    }

    @Test
    fun `a refused reply is not looked for, unless an earlier try may have been posted`() {
        // ⛔ THE SAME WORDS IN THE THREAD ARE A COLLEAGUE'S.
        val thread = listOf(message("m2"))
        val key = keys.keyFor("Thanks!")
        assertFalse(keys.failed(key, refused, box = "Thanks!"))
        assertFalse(keys.settle(thread, "Thanks!").latest)

        assertEquals("the same key is still safe", key, keys.keyFor("Thanks!"))
        assertTrue(keys.failed(key, lost, box = "Thanks!"))
        keys.keyFor("Thanks!")
        assertTrue(keys.failed(key, refused, box = "Thanks!"))
        assertTrue(keys.settle(thread, "Thanks!").latest)
    }

    @Test
    fun `a colleague's same words from after a refusal are not the retry that was lost`() {
        val key = keys.keyFor("Thanks!")
        keys.failed(key, refused, box = "Thanks!")
        val colleague = message("m1", seconds = 10)
        at(20)
        assertEquals("still a retry", key, keys.keyFor("Thanks!", listOf(colleague)))
        assertTrue(keys.failed(key, lost, box = "Thanks!"))
        assertFalse(keys.settle(listOf(colleague), "Thanks!").inBox)
        assertTrue(keys.settle(listOf(colleague, message("m2", seconds = 21)), "Thanks!").inBox)
    }

    @Test
    fun `a new reply with the words of an old one stays in the box`() {
        keys.failed(keys.keyFor("Thanks!"), lost, box = "")
        at(601)
        assertEquals(
            DeskRetryKey.Posted(latest = true, inBox = false),
            keys.settle(listOf(message("m2")), "Thanks!"),
        )
    }

    @Test
    fun `a lost answer is told from a refusal`() {
        fun maybePosted(failure: ApiResult.Failure): Boolean {
            val keys = DeskRetryKey<String>()
            return keys.failed(keys.keyFor("Thanks!"), failure, box = "Thanks!")
        }
        listOf(
            ApiResult.HttpFailure(500, "The reply could not be saved."),
            ApiResult.HttpFailure(409, "Still being saved.", code = "ticket_opening"),
            ApiResult.RegionsDegraded("Try again", listOf("eu")),
            ApiResult.DecodeFailure(IllegalStateException(), "{}"),
            lost,
        ).forEach { assertTrue("$it", maybePosted(it)) }
        listOf(
            ApiResult.HttpFailure(400, "A message is required."),
            ApiResult.HttpFailure(409, "The Desk is off.", code = "desk_disabled"),
            ApiResult.Unauthorized(null),
            ApiResult.Forbidden("Not your role"),
            ApiResult.NotFound("Ticket not found"),
            ApiResult.NetworkFailure(RefreshNotSentException()),
            refused,
        ).forEach { assertFalse("$it", maybePosted(it)) }
    }
}
