// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [CallSummary.hasNoCallerNumber] against the server's own list of values that are no number. */
class CallerNumberTest {

    private fun call(from: String?) = CallSummary(
        id = "c1",
        type = "inbound",
        number = from ?: "Unknown",
        status = "completed",
        duration = "0s",
        time = "t",
        aiSummary = "",
        callerName = "Unknown",
        from = from,
        summary = "",
        createdAt = "2026-08-15T00:00:00.000Z",
    )

    @Test
    fun `every word the server takes for no number is none, whatever its case and padding`() {
        val words = listOf(
            "anonymous",
            "restricted",
            "unknown",
            "private",
            "unavailable",
            "withheld",
            "blocked",
            "Inbound SIP Caller",
            "Outbound Campaign Caller",
        )
        for (word in words) {
            assertTrue(word, call(word).hasNoCallerNumber)
            assertTrue(word, call(" ${word.uppercase()} ").hasNoCallerNumber)
        }
        assertTrue(call(null).hasNoCallerNumber)
        assertTrue(call("  ").hasNoCallerNumber)
    }

    @Test
    fun `anything else is a number`() {
        assertFalse(call("+14165550100").hasNoCallerNumber)
        assertFalse(call("Private Bank").hasNoCallerNumber)
    }
}
