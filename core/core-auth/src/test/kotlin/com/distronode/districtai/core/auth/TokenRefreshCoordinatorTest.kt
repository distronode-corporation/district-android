// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.auth

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * These tests are about ONE invariant: a refresh token is never sent twice. The server
 * revokes the entire token family on a replay, so every failure mode below is a real
 * sign-out-all-devices event, not a cosmetic bug.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TokenRefreshCoordinatorTest {

    private val deviceId = "device-under-test"

    private fun session(refreshToken: String, expiresInMs: Long = DAY_MS * 60) =
        PersistedSession(refreshToken, NOW + expiresInMs, deviceId)

    private fun tokens(suffix: String, accessTtlMs: Long = TEN_MINUTES_MS) = NativeTokens(
        accessToken = "access-$suffix",
        accessTokenExpiresAt = NOW + accessTtlMs,
        refreshToken = "refresh-$suffix",
        refreshTokenExpiresAt = NOW + DAY_MS * 60,
    )

    // ── 1. Single flight ─────────────────────────────────────────────────────

    @Test
    fun `concurrent callers trigger exactly one refresh`() = runTest {
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.Success(tokens("r1")) }

        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })

        // Ten callers all discover an absent/stale access token at once — the shape of an
        // app resuming and firing every screen's request simultaneously.
        val results = List(10) { async { coordinator.accessToken() } }
        advanceUntilIdle()
        gate.complete(Unit)
        val resolved = results.awaitAll()

        assertEquals(
            "A refresh token is single-use; a second concurrent refresh would present an " +
                "already-rotated token and revoke the whole family.",
            1,
            api.callCount,
        )
        assertEquals(
            "every caller should receive the SAME newly-minted access token",
            setOf("access-r1"),
            resolved.map { (it as AccessToken.Available).token }.toSet(),
        )
        assertEquals(
            "only the original token should ever have been sent",
            listOf("r0"),
            api.presentedTokens,
        )
    }

    @Test
    fun `a request of a session that is over does not refresh the current one`() = runTest {
        val store = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })
        val over = coordinator.session

        coordinator.adopt(tokens("next", accessTtlMs = 0), deviceId)

        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), coordinator.accessToken(over))
        assertEquals(0, api.callCount)
        assertEquals("access-r1", (coordinator.accessToken() as AccessToken.Available).token)
    }

    @Test
    fun `nor does one whose session ends while it waits for another refresh`() = runTest {
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.Success(tokens("r1")) }
        val coordinator = TokenRefreshCoordinator(
            store,
            api,
            nowMillis = { NOW },
            io = StandardTestDispatcher(testScheduler),
        )

        val first = async { coordinator.accessToken() }
        val waiting = async { coordinator.accessToken(coordinator.session) }
        advanceUntilIdle()
        coordinator.adopt(tokens("next", accessTtlMs = 0), deviceId)
        gate.complete(Unit)

        listOf(first, waiting).awaitAll()
        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), waiting.await())
        assertEquals("only the first caller's", listOf("r0"), api.presentedTokens)
    }

    // ── 2. Persist before use ────────────────────────────────────────────────

    @Test
    fun `rotated refresh token is persisted before its access token is returned`() = runTest {
        val store = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })

        val result = coordinator.accessToken()
        assertTrue(result is AccessToken.Available)

        // The ORDER is the assertion. `markPending` must precede the network call, the
        // successor must be written before the caller can act on it, and only then is the
        // marker cleared.
        assertEquals(
            listOf("markPending(r0)", "write(refresh-r1)", "clearPending"),
            store.operations,
        )
    }

    // ── 3. Process death mid-refresh ─────────────────────────────────────────

    @Test
    fun `process death mid-refresh re-authenticates instead of replaying the token`() = runTest {
        val store = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.TransportFailure }

        // First run: the refresh is sent, the response never arrives.
        val first = TokenRefreshCoordinator(store, api, nowMillis = { NOW }).accessToken()
        assertEquals(
            AccessToken.ReauthRequired(ReauthReason.RefreshUnreachable),
            first,
        )
        assertEquals("the marker must survive to be seen after a restart", "r0", store.pendingRefreshToken())

        // Now the process dies and restarts: durable state survives, memory does not.
        val restarted = store.snapshotForRestart()
        val afterRestartApi = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        val result = TokenRefreshCoordinator(restarted, afterRestartApi, nowMillis = { NOW }).accessToken()

        assertEquals(
            "the stored token is presumed spent, so the only safe action is a clean re-login",
            AccessToken.ReauthRequired(ReauthReason.InterruptedRefresh),
            result,
        )
        assertEquals(
            "⛔ the possibly-rotated token must NOT be sent again — that is the replay the " +
                "server revokes an entire family for",
            0,
            afterRestartApi.callCount,
        )
        assertTrue("the dead session should be cleared", restarted.read() == null)
    }

    @Test
    fun `retrying in the same process after a transport failure does not resend the token`() = runTest {
        val store = FakeTokenStore(session("r0"))
        var response: RefreshResult = RefreshResult.TransportFailure
        val api = CountingRefreshApi(null) { response }
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })

        // The response is lost. The marker stays set on purpose.
        assertEquals(
            AccessToken.ReauthRequired(ReauthReason.RefreshUnreachable),
            coordinator.accessToken(),
        )
        assertEquals(1, api.callCount)

        // The same coordinator instance is asked again — an app retrying without restarting.
        // Even if the server would now answer successfully, the stored token may already
        // have been rotated by the lost request, so it MUST NOT be presented again.
        response = RefreshResult.Success(tokens("r1"))
        val second = coordinator.accessToken()

        assertEquals(
            AccessToken.ReauthRequired(ReauthReason.InterruptedRefresh),
            second,
        )
        assertEquals(
            "⛔ resending here is the replay that revokes the family — the in-flight flag " +
                "must be cleared on the failure path, not merely on success",
            1,
            api.callCount,
        )
        assertEquals(listOf("r0"), api.presentedTokens)
    }

    @Test
    fun `a marker naming an older token than the one on disk is not an interrupted refresh`() = runTest {
        // A refresh that DID land: the rotated token reached disk, and the process died before the
        // marker for the spent one was cleared. The token on disk is fresh, so it is the one to use;
        // treating the stale marker as an interruption would sign a healthy session out.
        val store = FakeTokenStore(session("r1"))
        store.markRefreshPending("r0")
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r2")) }

        val result = TokenRefreshCoordinator(store, api, nowMillis = { NOW }).accessToken()

        assertEquals(AccessToken.Available("access-r2"), result)
        assertEquals("only the token on disk is presented", listOf("r1"), api.presentedTokens)
        assertEquals("refresh-r2", store.read()?.refreshToken)
    }

    // ── 4. Proactive refresh ─────────────────────────────────────────────────

    @Test
    fun `refreshes before expiry rather than waiting for a 401`() = runTest {
        val store = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        var clock = NOW
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { clock })

        coordinator.adopt(tokens("r1", accessTtlMs = TEN_MINUTES_MS), deviceId)

        // Comfortably inside the token's life: no refresh.
        clock = NOW + TEN_MINUTES_MS - TokenRefreshCoordinator.EARLY_MARGIN_MS - 1_000
        assertEquals(AccessToken.Available("access-r1"), coordinator.accessToken())
        assertEquals("should not refresh a token that is still good", 0, api.callCount)

        // Inside the early margin but NOT yet expired: refresh anyway. Waiting for a real
        // 401 would mean every in-flight request fails once at the boundary.
        clock = NOW + TEN_MINUTES_MS - TokenRefreshCoordinator.EARLY_MARGIN_MS + 1
        coordinator.accessToken()
        assertEquals("should refresh pre-emptively inside the margin", 1, api.callCount)
    }

    // ── 5. Terminal failures ─────────────────────────────────────────────────

    @Test
    fun `a rejected refresh clears the session`() = runTest {
        val store = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.Rejected }

        val result = TokenRefreshCoordinator(store, api, nowMillis = { NOW }).accessToken()

        assertEquals(AccessToken.ReauthRequired(ReauthReason.RefreshRejected), result)
        assertTrue("a dead credential must not be retained", store.read() == null)
    }

    @Test
    fun `an expired refresh token never reaches the network`() = runTest {
        // Past the 60-day sliding window.
        val store = FakeTokenStore(session("r0", expiresInMs = -1))
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }

        val result = TokenRefreshCoordinator(store, api, nowMillis = { NOW }).accessToken()

        assertEquals(AccessToken.ReauthRequired(ReauthReason.RefreshTokenExpired), result)
        assertEquals("no point spending a round trip on a token we know is dead", 0, api.callCount)
    }

    @Test
    fun `no stored session reports NoSession without touching the network`() = runTest {
        val store = FakeTokenStore(initial = null)
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }

        val result = TokenRefreshCoordinator(store, api, nowMillis = { NOW }).accessToken()

        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), result)
        assertEquals(0, api.callCount)
    }

    // ── 6. No token is ever presented twice, across a whole sequence ─────────

    @Test
    fun `a long sequence of refreshes never presents the same token twice`() = runTest {
        val store = FakeTokenStore(session("r0"))
        var generation = 0
        val api = CountingRefreshApi(null) {
            generation += 1
            RefreshResult.Success(tokens("r$generation"))
        }
        var clock = NOW
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { clock })

        repeat(25) {
            coordinator.accessToken()
            // Jump past the early-refresh margin so each iteration genuinely refreshes.
            clock += TEN_MINUTES_MS
        }

        assertEquals("each iteration should have refreshed once", 25, api.callCount)
        assertEquals(
            "⛔ a duplicate here means the client would have triggered a family revocation",
            api.presentedTokens.size,
            api.presentedTokens.toSet().size,
        )
        assertEquals(
            "the marker log should likewise contain no duplicates",
            store.markedTokens.size,
            store.markedTokens.toSet().size,
        )
    }

    // ── 6. Rejecting a token the clock still considers fresh ─────────────────

    @Test
    fun `an invalidated access token is re-minted on the next call`() = runTest {
        // ⛔ THE GAP THIS CLOSES. An access token is a stateless JWS, but the server checks
        // revocation on EVERY authenticated request, so a password change or an account
        // deletion makes a signature-valid, unexpired token start answering 401. The fast path
        // only consults the clock, so without invalidation it would keep handing back that dead
        // token for the rest of its 10 minutes and every request would 401 with nothing the
        // user could do about it.
        val store = FakeTokenStore(session("r0"))
        var generation = 0
        val api = CountingRefreshApi(null) {
            generation += 1
            RefreshResult.Success(tokens("r$generation"))
        }
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })

        val first = coordinator.accessToken()
        assertEquals(AccessToken.Available("access-r1"), first)
        // Proves the fast path is real: a second call with the clock unmoved must NOT refresh.
        assertEquals(AccessToken.Available("access-r1"), coordinator.accessToken())
        assertEquals(1, api.callCount)

        assertTrue("the cached token should have been discarded", coordinator.invalidateAccessToken("access-r1"))

        assertEquals(AccessToken.Available("access-r2"), coordinator.accessToken())
        assertEquals(2, api.callCount)
    }

    @Test
    fun `invalidating a token that is no longer cached is a no-op`() = runTest {
        // ⛔ THE CONCURRENCY GUARD. Two requests can 401 together: the first invalidates and
        // refreshes, the second then arrives with the OLD token. Comparing before clearing
        // makes that second call harmless. An unconditional clear would throw away the good
        // token that just replaced it and force an extra refresh — and extra refreshes are what
        // the 429-driven sign-out this class guards against are made of.
        val store = FakeTokenStore(session("r0"))
        var generation = 0
        val api = CountingRefreshApi(null) {
            generation += 1
            RefreshResult.Success(tokens("r$generation"))
        }
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })

        coordinator.accessToken()
        coordinator.invalidateAccessToken("access-r1")
        val replacement = coordinator.accessToken()
        assertEquals(AccessToken.Available("access-r2"), replacement)

        // The straggler, still holding the token that was already replaced.
        assertFalse(
            "a stale token must not evict the successor",
            coordinator.invalidateAccessToken("access-r1"),
        )

        assertEquals(AccessToken.Available("access-r2"), coordinator.accessToken())
        assertEquals("no extra refresh should have been triggered", 2, api.callCount)
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
        const val TEN_MINUTES_MS = 10 * 60 * 1000L
        const val DAY_MS = 24 * 60 * 60 * 1000L

        /** How long the probing caller waits on the lock before the probe records that it waited. */
        const val SECOND_CALLER_WAIT_MS = 200L

        /** The longest the sign-out probe waits for its caller to park on the lock (a ceiling, not a sleep). */
        const val PARK_DEADLINE_NANOS = 10_000_000_000L
    }

    // ── 5. Failures that must not cost the session ───────────────────────────

    @Test
    fun `a caller queued behind a failed refresh does not re-present the same token`() = runTest {
        // ⛔ THE REPLAY THIS WHOLE FILE EXISTS TO PREVENT, VIA THE ONE PATH IT DID NOT COVER.
        // The interrupted-refresh check was skipped whenever `refreshInFlight` was true, which
        // is precisely what a queued caller observes. When the refresh it was waiting on ended
        // in TransportFailure — marker set, store deliberately unchanged — the queued caller
        // re-sent the very token that may already have been spent, and the server answers a
        // second presentation by revoking the entire family.
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.TransportFailure }

        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })

        val first = async { coordinator.accessToken() }
        val second = async { coordinator.accessToken() }
        advanceUntilIdle()

        gate.complete(Unit)
        val results = listOf(first, second).awaitAll()
        advanceUntilIdle()

        assertEquals("r0 must be presented exactly once", 1, api.callCount)
        assertEquals(listOf("r0"), api.presentedTokens)
        // The queued caller is told to re-authenticate rather than being handed a token, and
        // the ambiguous session is cleared exactly once.
        assertTrue(
            results.any {
                it is AccessToken.ReauthRequired && it.reason == ReauthReason.InterruptedRefresh
            },
        )
        assertNull(store.read())
    }

    @Test
    fun `the queued caller is refused by the check under the lock, deterministically`() = runTest {
        // ⛔ THE SAME REPLAY AS THE TEST ABOVE, WITH THE SCHEDULING PINNED. On the real IO
        // dispatcher the second caller can arrive after the first has already finished, and is
        // then refused by the unlocked check instead, so which of the two checks ran is down to
        // thread timing. With `io` on the test scheduler the second caller provably evaluates the
        // unlocked check while the refresh is in flight (and so skips it), queues on the mutex,
        // and is refused by the authoritative check once the failed refresh releases the lock.
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.TransportFailure }
        val coordinator = TokenRefreshCoordinator(
            store,
            api,
            nowMillis = { NOW },
            io = StandardTestDispatcher(testScheduler),
        )

        val first = async { coordinator.accessToken() }
        val second = async { coordinator.accessToken() }
        advanceUntilIdle()
        assertEquals("the second caller is queued, not sending", 1, api.callCount)

        gate.complete(Unit)

        assertEquals(AccessToken.ReauthRequired(ReauthReason.RefreshUnreachable), first.await())
        assertEquals(AccessToken.ReauthRequired(ReauthReason.InterruptedRefresh), second.await())
        assertEquals("r0 must be presented exactly once", listOf("r0"), api.presentedTokens)
        assertNull("the ambiguous session is cleared", store.read())
    }

    @Test
    fun `a caller queued behind a rejected refresh finds no session rather than refreshing again`() = runTest {
        // The second caller passed the unlocked checks while a session still existed, then
        // waited on the mutex while the first caller's refresh was REJECTED and the store was
        // cleared. Under the lock it must re-read the store and stop, not present anything.
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.Rejected }
        val coordinator = TokenRefreshCoordinator(
            store,
            api,
            nowMillis = { NOW },
            io = StandardTestDispatcher(testScheduler),
        )

        val first = async { coordinator.accessToken() }
        val second = async { coordinator.accessToken() }
        advanceUntilIdle()
        assertEquals("the second caller is queued, not sending", 1, api.callCount)

        gate.complete(Unit)

        assertEquals(AccessToken.ReauthRequired(ReauthReason.RefreshRejected), first.await())
        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), second.await())
        assertEquals("the dead token is presented once, by the first caller only", listOf("r0"), api.presentedTokens)
    }

    @Test
    fun `a request that never left the device keeps the session`() = runTest {
        // ⛔ OPENING THE APP OFFLINE USED TO BURN THE SESSION. A connect-phase failure was
        // mapped to TransportFailure, whose contract is "may have rotated", so the marker was
        // left set and the next attempt cleared everything. The token is provably unspent here.
        val store = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.NotSent }

        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW })
        val result = coordinator.accessToken()
        advanceUntilIdle()

        assertEquals("offline is its own retryable outcome, not terminal", AccessToken.Offline, result)
        assertNotNull("the session survives being offline", store.read())
        assertEquals("r0", store.read()?.refreshToken)
        assertNull("the marker must be cleared, the token was never sent", store.pendingRefreshToken())

        // And the retry actually works rather than tripping the interrupted check.
        val online = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        val resumed = TokenRefreshCoordinator(store, online, nowMillis = { NOW })
        val second = resumed.accessToken()
        advanceUntilIdle()

        assertTrue(second is AccessToken.Available)
        assertEquals("refresh-r1", store.read()?.refreshToken)
    }

    @Test
    fun `cancelling the caller does not discard a completed rotation`() = runTest {
        // ⛔ THE ROTATION IS SHARED STATE WITH THE SERVER, SO IT CANNOT BE ABANDONED HALFWAY.
        // performRefresh runs in the caller's job, and the callers are viewModelScope and Paging
        // loads — cancelled by ordinary navigation. Cancelled after the server rotated but before
        // the successor was persisted, the session was unrecoverable: the server had moved on and
        // the only copy of the new token went with the discarded result.
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.Success(tokens("r1")) }

        // ⚠️ `io` IS PINNED TO THE TEST SCHEDULER HERE, unlike the other cases in this file.
        // The coordinator defaults it to the real Dispatchers.IO, which the other tests get away
        // with because they await a result and the resumption pumps the scheduler. This one
        // deliberately CANCELS its caller, so there is nothing left awaiting: the NonCancellable
        // continuation would finish on a real IO thread with no virtual-time task to resume into,
        // and the test would hang rather than fail. Pinning it makes the whole sequence
        // deterministic.
        val coordinator = TokenRefreshCoordinator(
            store,
            api,
            nowMillis = { NOW },
            io = StandardTestDispatcher(testScheduler),
        )

        val job = launch { coordinator.accessToken() }
        advanceUntilIdle()
        assertEquals("the refresh is in flight", 1, api.callCount)

        // The user navigates away mid-refresh.
        job.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("the successor must be persisted", "refresh-r1", store.read()?.refreshToken)
        assertNull("and the marker cleared", store.pendingRefreshToken())
    }

    // ── Sign-out ─────────────────────────────────────────────────────────────

    /**
     * ⚠️ BOTH WAYS OUT OF `withContext(io)`, EACH PINNED BY THE DISPATCHER IT IS GIVEN, AND THAT IS
     * WHAT THESE CASES ARE FOR. `withContext` returns DIRECTLY when the block has already finished
     * by the time the caller would suspend, and through a resumption otherwise. On the real
     * Dispatchers.IO (AppContainer's sign-out, the only other caller) which way it went was a race
     * between threads, so `forget()`'s last line was recorded in some runs and not others and the
     * coverage count moved on an unchanged tree. A sibling test dispatcher always suspends;
     * `Unconfined` runs the block inline and never does.
     */
    @Test
    fun `forget drops the cached token and wipes the store, when the hop suspends`() = runTest {
        forgetsEverything(io = StandardTestDispatcher(testScheduler))
    }

    @Test
    fun `forget drops the cached token and wipes the store, when the hop returns at once`() = runTest {
        forgetsEverything(io = Dispatchers.Unconfined)
    }

    private suspend fun forgetsEverything(io: CoroutineDispatcher) {
        val store = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.Rejected }
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW }, io = io)
        coordinator.adopt(tokens("r1"), deviceId)
        assertEquals(AccessToken.Available("access-r1"), coordinator.accessToken())

        coordinator.forget()

        assertNull("the store is wiped", store.read())
        assertEquals("clear", store.operations.last())
        // The cached access token went with it: the next caller finds no session and sends nothing.
        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), coordinator.accessToken())
        assertEquals(0, api.callCount)
    }

    // ── A refresh never outlives its session ─────────────────────────────────

    @Test
    fun `a sign-out during an in-flight refresh is not undone when the refresh lands`() = runTest {
        // ⛔ THE SUCCESSOR OF A SIGNED-OUT SESSION MUST GO NOWHERE. It used to be written to the
        // freshly wiped store and its access token published, so the app was signed in again.
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.Success(tokens("r1")) }
        val io = StandardTestDispatcher(testScheduler)
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW }, io = io)

        val refreshing = async { coordinator.accessToken() }
        advanceUntilIdle()
        assertEquals("the refresh is in flight", 1, api.callCount)

        coordinator.forget()
        gate.complete(Unit)

        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), refreshing.await())
        assertNull("the store stays wiped", store.read())
        assertNull("no marker is left behind", store.pendingRefreshToken())
        assertEquals("clear", store.operations.last())
        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), coordinator.accessToken())
        assertEquals(1, api.callCount)
    }

    @Test
    fun `a refresh rejected after a new login does not wipe the new session`() = runTest {
        // ⚠️ THE OTHER DIRECTION: the old session's refresh fails after a new account signed in. Its
        // clear would have deleted the session the login just wrote; its caller gets the new token.
        val store = FakeTokenStore(session("r0"))
        val gate = CompletableDeferred<Unit>()
        val api = CountingRefreshApi(gate) { RefreshResult.Rejected }
        val io = StandardTestDispatcher(testScheduler)
        val coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW }, io = io)

        val refreshing = async { coordinator.accessToken() }
        advanceUntilIdle()
        coordinator.forget()
        coordinator.adopt(tokens("new"), deviceId)
        gate.complete(Unit)

        assertEquals(AccessToken.Available("access-new"), refreshing.await())
        assertEquals("refresh-new", store.read()?.refreshToken)
        assertEquals(AccessToken.Available("access-new"), coordinator.accessToken())
    }

    @Test
    fun `a caller arriving while a sign-out is still wiping the store does not refresh the old session`() =
        runTest {
            // ⛔ THE GENERATION AND THE SESSION ARE ONE SNAPSHOT. The sign-out has advanced the
            // generation but not yet cleared the store; a caller reading the two apart paired the
            // new generation with the old session, passed every check and signed the user back in.
            // The caller runs on its own thread and is let in while the wipe is held, until it is
            // parked on the coordinator's lock.
            val backing = FakeTokenStore(session("r0"))
            val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
            lateinit var coordinator: TokenRefreshCoordinator
            var result: AccessToken? = null
            var caller: Thread? = null
            val store = object : TokenStore by backing {
                override fun clear() {
                    if (caller == null) {
                        val thread = Thread { result = runBlocking { coordinator.accessToken() } }
                        caller = thread
                        thread.start()
                        val deadline = System.nanoTime() + PARK_DEADLINE_NANOS
                        // ⚠️ runBlocking parks with parkNanos, so a suspended caller reads TIMED_WAITING.
                        val parked = setOf(Thread.State.WAITING, Thread.State.TIMED_WAITING)
                        while (thread.state !in parked && System.nanoTime() < deadline) {
                            Thread.yield()
                        }
                        assertTrue("the caller is parked on the lock", thread.state in parked)
                    }
                    backing.clear()
                }
            }
            coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW }, io = Dispatchers.Unconfined)

            coordinator.forget()
            checkNotNull(caller).join(PARK_DEADLINE_NANOS / 1_000_000)

            assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), result)
            assertEquals(0, api.callCount)
            assertNull("the store stays wiped", backing.read())
        }

    @Test
    fun `a sign-out between reading the session and sending it sends nothing`() = runTest {
        // ⚠️ THE EARLIEST WINDOW: the session was read, then signed out before the marker was set.
        // The refresh token of a signed-out session must not be presented at all.
        val backing = FakeTokenStore(session("r0"))
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        lateinit var coordinator: TokenRefreshCoordinator
        val store = object : TokenStore by backing {
            override fun pendingRefreshToken(): String? {
                runBlocking { coordinator.forget() }
                return backing.pendingRefreshToken()
            }
        }
        coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW }, io = Dispatchers.Unconfined)

        assertEquals(AccessToken.ReauthRequired(ReauthReason.NoSession), coordinator.accessToken())
        assertEquals(0, api.callCount)
        assertTrue(backing.markedTokens.isEmpty())
        assertNull(backing.read())
    }

    // ── A clear never wipes a session adopted after its read ─────────────────

    @Test
    fun `a login landing between the marker read and its clear keeps its session`() = runTest {
        // ⛔ THE OPEN RACE ON THE INTERRUPTED-REFRESH BRANCH. The marker names the stored token,
        // so the caller is about to clear a presumed-spent session — and the clear ran unlocked,
        // so a login adopting in the gap after the marker was read had its just-persisted
        // session wiped by that very clear. The login survived only in memory and was gone at
        // the next cold start, while the caller was told InterruptedRefresh beside a live
        // session. The clear now runs under the session lock, guarded by the generation
        // captured with the session, so it lands only while the interrupted session is still
        // the current one.
        val backing = FakeTokenStore(session("r0"))
        backing.markRefreshPending("r0")
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        lateinit var coordinator: TokenRefreshCoordinator
        var adopted = false
        val store = object : TokenStore by backing {
            override fun pendingRefreshToken(): String? {
                val pending = backing.pendingRefreshToken()
                if (!adopted && pending != null) {
                    adopted = true
                    // The login lands AFTER the marker was read (its value is already in hand)
                    // and BEFORE the clear: exactly the gap the guard has to close.
                    runBlocking { coordinator.adopt(tokens("new"), deviceId) }
                }
                return pending
            }
        }
        coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW }, io = Dispatchers.Unconfined)

        val result = coordinator.accessToken()

        assertEquals(
            "the caller is handed the session that replaced the interrupted one",
            AccessToken.Available("access-new"),
            result,
        )
        assertEquals("the possibly-spent token is never presented either way", 0, api.callCount)
        assertEquals(
            "⛔ the login's session must survive the clear it raced",
            "refresh-new",
            backing.read()?.refreshToken,
        )
        assertNull(backing.pendingRefreshToken())
    }

    @Test
    fun `a login landing between the expiry read and its clear keeps its session`() = runTest {
        // ⛔ THE SAME RACE ON THE EXPIRY BRANCH, WHICH RUNS OUTSIDE [refreshMutex]. The stored
        // session was read, found past its 60-day window, and the clear ran unlocked — so a
        // login adopting in the gap had its just-persisted session wiped, and the caller was
        // told RefreshTokenExpired beside a live session that survived only in memory. The
        // generation is read BEFORE the session here, so a login landing anywhere in the gap
        // moves it and the clear is refused.
        val backing = FakeTokenStore(session("r0", expiresInMs = -1))
        val api = CountingRefreshApi(null) { RefreshResult.Success(tokens("r1")) }
        lateinit var coordinator: TokenRefreshCoordinator
        var adopted = false
        val store = object : TokenStore by backing {
            override fun read(): PersistedSession? {
                val current = backing.read()
                if (!adopted && current != null) {
                    adopted = true
                    // The login lands AFTER the expired session was read (it is already in
                    // hand) and BEFORE the clear that would have wiped it.
                    runBlocking { coordinator.adopt(tokens("new"), deviceId) }
                }
                return current
            }
        }
        coordinator = TokenRefreshCoordinator(store, api, nowMillis = { NOW }, io = Dispatchers.Unconfined)

        val result = coordinator.accessToken()

        assertEquals(
            "the caller is handed the session that replaced the expired one",
            AccessToken.Available("access-new"),
            result,
        )
        assertEquals("an expired token never reaches the network either way", 0, api.callCount)
        assertEquals(
            "⛔ the login's session must survive the clear it raced",
            "refresh-new",
            backing.read()?.refreshToken,
        )
        assertNull(backing.pendingRefreshToken())
    }

    // ── The marker is read only under the lock ───────────────────────────────

    @Test
    fun `a caller arriving as a refresh lands waits for it instead of signing out`() {
        val probe = secondCallerWhile(RefreshResult.Success(tokens("r1")), at = "write")

        assertNull(
            "the second caller must wait for the lock; answering at once meant it read the marker " +
                "unlocked, took the refresh in progress for an interrupted one and wiped the session",
            probe.second,
        )
        assertEquals(AccessToken.Available("access-r1"), probe.first)
        assertEquals("refresh-r1", probe.store.read()?.refreshToken)
        assertFalse("the session is never cleared", "clear" in probe.store.operations)
    }

    @Test
    fun `a caller arriving as a rate-limited refresh ends keeps the session`() {
        val probe = secondCallerWhile(RefreshResult.RateLimited, at = "clearPending")

        assertNull("the second caller waits for the lock", probe.second)
        assertEquals(AccessToken.RetryLater, probe.first)
        assertEquals("a 429 must never sign anyone out", "r0", probe.store.read()?.refreshToken)
        assertFalse("clear" in probe.store.operations)
    }

    @Test
    fun `a caller arriving as an unsent refresh ends keeps the session`() {
        val probe = secondCallerWhile(RefreshResult.NotSent, at = "clearPending")

        assertNull("the second caller waits for the lock", probe.second)
        assertEquals(AccessToken.Offline, probe.first)
        assertEquals("being offline must never sign anyone out", "r0", probe.store.read()?.refreshToken)
        assertFalse("clear" in probe.store.operations)
    }

    private class Probe(val second: AccessToken?, val first: AccessToken, val store: FakeTokenStore)

    /**
     * Runs one refresh to [outcome] and, just before the store records its result (the store
     * operation named [at]), asks the same coordinator for a token as a second caller.
     *
     * ⚠️ THE SECOND CALLER RUNS INSIDE THE FIRST ONE'S REFRESH, WHICH HOLDS THE MUTEX. With the
     * marker read only under that mutex it can do nothing but wait, and `withTimeoutOrNull` gives
     * up after a short real wait, so [Probe.second] is null. The bug this pins answered at once,
     * with ReauthRequired and a wiped store. Either way the outcome is fixed, not a race: this is
     * the interleaving that `Dispatchers.IO` produced only sometimes.
     */
    private fun secondCallerWhile(outcome: RefreshResult, at: String): Probe = runBlocking {
        val inner = FakeTokenStore(session("r0"))
        lateinit var coordinator: TokenRefreshCoordinator
        var second: AccessToken? = null
        var probed = false
        fun probe(op: String) {
            if (op != at || probed) return
            probed = true
            second = runBlocking { withTimeoutOrNull(SECOND_CALLER_WAIT_MS) { coordinator.accessToken() } }
        }
        val store = object : TokenStore by inner {
            override fun write(session: PersistedSession) {
                probe("write")
                inner.write(session)
            }

            override fun clearRefreshPending() {
                probe("clearPending")
                inner.clearRefreshPending()
            }
        }
        coordinator = TokenRefreshCoordinator(
            store,
            CountingRefreshApi(null) { outcome },
            nowMillis = { NOW },
            io = Dispatchers.Unconfined,
        )
        val first = coordinator.accessToken()
        check(probed) { "the store never reached $at" }
        Probe(second, first, inner)
    }
}

/**
 * Records every token presented, so a test can assert on the SEQUENCE rather than just a
 * count. `gate`, when supplied, holds the first call open so concurrency can be forced
 * deterministically instead of hoped for.
 */
private class CountingRefreshApi(
    private val gate: CompletableDeferred<Unit>?,
    private val respond: () -> RefreshResult,
) : RefreshApi {

    var callCount: Int = 0
        private set

    val presentedTokens: MutableList<String> = mutableListOf()

    override suspend fun refresh(refreshToken: String): RefreshResult {
        callCount += 1
        presentedTokens += refreshToken
        gate?.await()
        return respond()
    }
}
