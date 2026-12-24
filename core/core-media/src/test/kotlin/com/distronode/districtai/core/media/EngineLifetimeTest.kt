// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.media

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EngineLifetimeTest {

    private var freed = 0
    private val lifetime = EngineLifetime { freed += 1 }

    @Test
    fun `an engine nothing runs on is freed at once, and only once`() = runTest {
        lifetime.release()
        lifetime.release()

        assertEquals(1, freed)
    }

    @Test
    fun `the engine is freed after the last thing running on it, not the first`() = runTest {
        val join = CompletableDeferred<Unit>()
        val microphone = CompletableDeferred<Unit>()
        launch { lifetime.use { join.await() } }
        launch { lifetime.use { microphone.await() } }
        runCurrent()

        launch { lifetime.release() }
        runCurrent()
        assertEquals(0, freed)
        microphone.complete(Unit)
        runCurrent()
        assertEquals("a join is still running", 0, freed)
        join.complete(Unit)
        runCurrent()

        assertEquals(1, freed)
    }

    @Test
    fun `nothing runs on an engine that is being freed`() = runTest {
        val join = CompletableDeferred<Unit>()
        launch { lifetime.use { join.await() } }
        runCurrent()
        launch { lifetime.release() }
        runCurrent()

        var ran = false
        lifetime.use { ran = true }
        join.complete(Unit)
        runCurrent()
        lifetime.use { ran = true }

        assertEquals(false, ran)
        assertEquals(1, freed)
    }

    @Test
    fun `work that fails or is cancelled is over, so it does not keep the engine`() = runTest {
        val failure = runCatching { lifetime.use { error("the publish was refused") } }.exceptionOrNull()
        val cancelled = launch { lifetime.use { awaitCancellation() } }
        runCurrent()
        cancelled.cancel()
        runCurrent()

        lifetime.release()

        assertTrue("the failure still reaches the caller", failure is IllegalStateException)
        assertEquals(1, freed)
    }

    @Test
    fun `a cancelled owner still frees the engine`() = runTest {
        val join = CompletableDeferred<Unit>()
        launch { lifetime.use { join.await() } }
        runCurrent()
        val releasing = launch { lifetime.release() }
        runCurrent()

        releasing.cancel()
        join.complete(Unit)
        runCurrent()

        assertEquals(1, freed)
    }
}
