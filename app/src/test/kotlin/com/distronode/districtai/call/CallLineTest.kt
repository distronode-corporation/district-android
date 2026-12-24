// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** One holder at a time, and only the holder frees it. */
class CallLineTest {

    @Test
    fun `the holder may take it again, and nobody else can take or free it`() {
        val line = CallLine()
        assertTrue(line.take("dialler"))
        assertTrue(line.take("dialler"))
        assertFalse(line.take("ringing"))

        line.free("ringing")
        assertFalse("freed by someone who does not hold it", line.take("ringing"))
        line.free("dialler")
        assertTrue(line.take("ringing"))
    }
}
