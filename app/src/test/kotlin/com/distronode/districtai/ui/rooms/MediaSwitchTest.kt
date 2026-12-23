// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.rooms

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** What `ActiveRoomViewModelTest` cannot see from outside: the cancellation, and what one leaves behind. */
@OptIn(ExperimentalCoroutinesApi::class)
class MediaSwitchTest {

    @Test
    fun `a cancellation goes on up, any other exception does not`() = runTest {
        val cancelled = CancellationException("left")

        assertSame(cancelled, runCatching { attemptMedia { throw cancelled } }.exceptionOrNull())
        attemptMedia { error("refused") }
    }

    @Test
    fun `a press cancelled while it waits is forgotten`() = runTest {
        // ⚠️ Left as what was last asked for, it would turn the next press the wrong way round.
        val gate = CompletableDeferred<Unit>()
        val asked = mutableListOf<Boolean>()
        var on = false
        val switch = MediaSwitch({ on }) {
            asked += it
            gate.await()
            on = it
        }
        val first = launch { switch.press() }
        val second = launch { switch.press() }
        runCurrent()

        second.cancel()
        first.cancel()
        runCurrent()
        gate.complete(Unit)
        switch.press()

        assertEquals("nothing had been turned on, so this press turns it on", listOf(true, true), asked)
    }
}
