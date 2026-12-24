// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.hq.voice

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** A voice session frees its engine: once, after the room was left, never under what still uses it. */
@OptIn(ExperimentalCoroutinesApi::class)
class HqVoiceEngineReleaseTest : HqVoiceSessionCase() {

    @Test
    fun `a stopped session frees its engine once`() = runTest {
        val session = session()
        toLive(session)
        assertEquals(0, engine.releases)

        session.stop()
        session.stop()
        session.end()
        runCurrent()

        assertEquals(1, engine.disconnects)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a session stopped during its join frees the engine only once the join has ended`() = runTest {
        val gate = CompletableDeferred<Unit>()
        prepare = { it.connectGate = gate }
        val session = session()
        toLive(session)

        session.stop()
        runCurrent()
        assertEquals(HqVoicePhase.Ended(HqVoiceEndReason.ByMember), session.phase)
        assertEquals("the join is still using it", 0, engine.releases)
        gate.complete(Unit)
        runCurrent()

        assertEquals("left again after the join, then freed", 2, engine.disconnects)
        assertEquals(1, engine.releases)
    }

    @Test
    fun `a session stopped while its microphone opens frees the engine after it`() = runTest {
        val gate = CompletableDeferred<Unit>()
        prepare = { it.microphoneGates += gate }
        val session = session()
        toLive(session)

        session.stop()
        runCurrent()
        assertEquals(0, engine.releases)
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, engine.releases)
    }

    @Test
    fun `a join that failed frees its engine`() = runTest {
        prepare = { it.connectError = IOException("offline") }
        val session = session()
        toLive(session)

        assertEquals(HqVoicePhase.Ended(HqVoiceEndReason.JoinFailed), session.phase)
        assertEquals(1, engine.releases)
    }
}
