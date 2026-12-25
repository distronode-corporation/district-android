// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

import com.distronode.districtai.core.model.DeskMessage
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

    @Test
    fun `a key ends ten minutes after the latest failure`() {
        val first = keys.keyFor("Thanks!")
        at(5_000)
        assertEquals("one still on its way keeps its key", first, keys.keyFor("Thanks!"))
        keys.failed(first)
        at(5_600)
        assertEquals(first, keys.keyFor("Thanks!"))
        keys.failed(first)
        at(6_201)
        assertNotEquals(first, keys.keyFor("Thanks!"))
    }

    @Test
    fun `only the reply itself ends its key`() {
        val old = message("m1", seconds = -5)
        val key = keys.keyFor("Thanks!", listOf(old))
        val posted = message("m2", seconds = -30)
        assertEquals("on its way", emptySet<String>(), keys.settle(listOf(posted)))

        keys.failed(key)
        val others = listOf(
            old,
            message("m3", author = "customer"),
            message("m4", body = "Thanks"),
            message("m5", seconds = -61),
            message("m6").copy(createdAt = "today"),
        )
        assertEquals(emptySet<String>(), keys.settle(others))
        assertEquals(key, keys.keyFor("Thanks!"))

        keys.failed(key)
        assertEquals(setOf("Thanks!"), keys.settle(others + posted))
        assertNotEquals(key, keys.keyFor("Thanks!"))
    }
}
