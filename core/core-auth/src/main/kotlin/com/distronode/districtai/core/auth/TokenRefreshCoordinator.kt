// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.auth

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The single source of a usable access token.
 *
 * ⛔ THE INVARIANT THIS CLASS EXISTS TO PROTECT: A REFRESH TOKEN IS NEVER SENT TWICE.
 * The server's rotation is mandatory — every refresh mints a successor and stamps
 * `rotatedAt` on the presented token — and a token that arrives already-rotated is treated
 * as theft, because the server cannot tell a duplicated credential from a retrying client.
 * Its response is to revoke the entire `familyId` chain and log
 * `[auth] Native refresh replay detected`. So every plausible way of sending the same
 * token twice has to be closed here:
 *
 *   1. TWO CONCURRENT CALLERS. Two requests 401 at once, both refresh, both present the
 *      same token. Closed by the mutex below (single-flight), with a fast path so the
 *      common case does not serialise.
 *   2. REACTING TO EXPIRY INSTEAD OF ANTICIPATING IT. Waiting for a 401 guarantees a
 *      thundering herd at the 10-minute boundary. Closed by refreshing [EARLY_MARGIN_MS]
 *      early.
 *   3. PROCESS DEATH MID-REFRESH. The response is lost, the disk still holds a token the
 *      server has rotated. Closed by the pending marker — see [TokenStore] — which turns
 *      this into a deliberate re-login instead of a false replay alarm.
 *   4. PERSISTING THE SUCCESSOR TOO LATE. Closed by writing the new token to disk BEFORE
 *      returning its access token to any caller.
 *
 * ⚠️ THE SERVER ACCEPTS THAT CASE 3 LOGS THE USER OUT, and so must the UI. There is no
 * recovery: the client does not have the successor token and never will. `native-session.ts`
 * states this tradeoff explicitly — the alternative is being unable to distinguish theft
 * from packet loss and resolving it in the attacker's favour. Design the re-login prompt
 * for it rather than treating it as an error.
 */
class TokenRefreshCoordinator(
    private val store: TokenStore,
    private val refreshApi: RefreshApi,
    /** Injected so tests can drive time without sleeping. */
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /**
     * Where [TokenStore] is touched.
     *
     * ⛔ THE STORE IS NOT CHEAP AND IT IS ON THE PATH OF EVERY SINGLE REQUEST. Production is
     * [KeystoreTokenStore]: a `read()` does `KeyStore.getInstance("AndroidKeystore").load(null)`
     * and then four AES-GCM decrypts, and `write()` persists with `commit()` rather than
     * `apply()` — a synchronous fsync, which is required here (see [TokenStore]: a buffered
     * marker is exactly as lost as the response it exists to detect) and is therefore
     * unavoidably slow. All of that used to run on whatever dispatcher the caller happened to
     * be on, which for a `viewModelScope` request is `Dispatchers.Main.immediate`: disk and
     * crypto on the frame clock, per request, with a StrictMode disk-read violation to match.
     *
     * ⚠️ The FAST PATH IN [accessToken] DELIBERATELY STAYS OFF THIS DISPATCHER. It reads two
     * volatile fields and nothing else, so dispatching for it would add a context switch to the
     * overwhelmingly common case in order to protect main from two field reads.
     *
     * ⚠️ `Dispatchers.IO` rather than `Default`: this is blocking disk I/O plus a Keystore that
     * may block on hardware, and IO is the pool sized for exactly that.
     */
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    /**
     * Serialises refreshes only. Reads of an already-valid token take the fast path and
     * never touch it, so the steady state costs nothing.
     */
    private val refreshMutex = Mutex()

    /**
     * Serialises every change to WHICH session is current: [adopt], [forget], and a refresh's
     * store writes and publication.
     *
     * ⛔ SEPARATE FROM [refreshMutex] SO A SIGN-OUT NEVER WAITS ON THE NETWORK. A refresh holds
     * [refreshMutex] across its request (up to OkHttp's 30s timeout); this one is held only for
     * store writes, so [forget] stays prompt while still being ordered against them.
     */
    private val sessionMutex = Mutex()

    /**
     * Advanced by every [adopt] and [forget], under [sessionMutex].
     *
     * ⛔ A REFRESH STARTED UNDER ONE SESSION MUST NOT LAND IN THE NEXT. A refresh is in flight for
     * up to 30 seconds; if the user signs out meanwhile, its successor used to be written to the
     * freshly wiped store and its access token published, so the "signed out" app was holding a
     * live session again. The refresh captures this before it reads the store and, if it has
     * moved by the time the response is handled, writes, clears and publishes nothing.
     */
    @Volatile
    private var sessionGeneration: Long = 0L

    /** Which session is current. A login or a sign-out changes it; a refresh does not. */
    val session: Long get() = sessionGeneration

    /**
     * The access token, in memory ONLY, deliberately never persisted (see [TokenStore]).
     * Null after a process restart, which simply means the next call refreshes.
     */
    @Volatile
    private var accessToken: String? = null

    @Volatile
    private var accessTokenExpiresAt: Long = 0L

    /**
     * A valid access token, refreshing if necessary.
     *
     * Callers should treat [AccessToken.ReauthRequired] as terminal: clear their state and
     * route to login. Retrying will not help, and on [ReauthReason.InterruptedRefresh] in
     * particular a retry is exactly what would trigger the family revocation this avoided.
     *
     * @param session for a request that belongs to one session: once that one is over the answer is
     *   [ReauthReason.NoSession], whatever is current now. Null for any other request.
     */
    suspend fun accessToken(session: Long? = null): AccessToken {
        // ⛔ BEFORE ANYTHING ELSE. What follows can refresh, and a request of a session that is over must
        // not start one for the session that is current.
        if (session.isOver(sessionGeneration)) return AccessToken.ReauthRequired(ReauthReason.NoSession)

        // ── Fast path ────────────────────────────────────────────────────────
        // Deliberately outside the mutex: the overwhelmingly common case is "the token is
        // still good", and taking a lock for it would serialise every request in the app
        // behind one another for no benefit.
        //
        // ⚠️ ALSO OUTSIDE THE DISPATCHER SWITCH, for the same reason — two volatile reads do
        // not justify a hop. See the note on [io].
        val answer = cachedIfFresh()?.let { AccessToken.Available(it) }
            // Everything past here reads or writes the store, so it moves to [io] as one unit
            // rather than switching per call — a refresh touches it four times.
            ?: withContext(io) { acquireToken(session) }

        // ⚠️ AND COMPARED LAST. The lines above can take a refresh, and the session can end meanwhile.
        return if (session.isOver(sessionGeneration)) AccessToken.ReauthRequired(ReauthReason.NoSession) else answer
    }

    /** @param owner the session the request belongs to; see [accessToken]. */
    private suspend fun acquireToken(owner: Long?): AccessToken {
        // ⛔ THE GENERATION IS READ BEFORE THE SESSION, NOT AFTER. The expired-session clear below
        // may run only while the session this caller read is still the current one, and that proof
        // holds only if no login can adopt between the two reads. Read after the session, a login
        // that landed in that gap would pair its NEW session with the generation that preceded it,
        // pass the check, and be wiped by the clear.
        val generationAtRead = sessionGeneration
        val persisted = store.read() ?: return AccessToken.ReauthRequired(ReauthReason.NoSession)

        // ⛔ NO INTERRUPTED-REFRESH CHECK OUT HERE, ONLY THE ONE UNDER THE MUTEX BELOW. A copy of it
        // used to run here, unlocked, guarded by an in-flight flag. The flag was cleared the moment
        // the network call returned, but the successor is written and the marker cleared only
        // after that, and on a 429 or an unsent request the marker is cleared later still. A
        // caller arriving on another IO thread in that window saw the marker naming the token on
        // disk, read it as an interrupted refresh, wiped the session and was told to
        // re-authenticate, beside a refresh that was succeeding. Holding the mutex is the only
        // proof that no refresh is running, so the check lives only where that proof is held.
        if (nowMillis() >= persisted.refreshTokenExpiresAt) {
            // ⛔ THE CLEAR IS UNDER [sessionMutex], GUARDED BY THE GENERATION READ ABOVE. A login
            // that adopts between the read and the clear has a live session on disk; an unlocked
            // clear wiped it, leaving the caller told RefreshTokenExpired beside a session that
            // survived only in memory and was gone at the next cold start. The generation check
            // is the proof the expired session is still the current one; when it has moved,
            // [sessionMovedOn] answers whatever replaced it and nothing is cleared.
            return sessionMutex.withLock {
                if (generationAtRead != sessionGeneration) {
                    sessionMovedOn()
                } else {
                    store.clear()
                    AccessToken.ReauthRequired(ReauthReason.RefreshTokenExpired)
                }
            }
        }

        return refreshMutex.withLock {
            // ── Double-checked ───────────────────────────────────────────────
            // Another caller may have completed a refresh while this one waited. Without
            // this re-check, every queued caller would fire its own refresh with a token
            // the first caller already spent — which is precisely failure mode 1.
            cachedIfFresh()?.let { return@withLock AccessToken.Available(it) }

            // ⛔ THE GENERATION AND THE SESSION ARE READ TOGETHER, UNDER [sessionMutex]. Read apart,
            // a [forget] that had bumped the generation but not yet wiped the store paired the new
            // generation with the old session, and every later check passed. Under the lock they
            // are one consistent snapshot. (A login that landed meanwhile is simply refreshed once,
            // under this single flight: an ordinary rotation, not a replay. Unless this caller's
            // session is over: the wait for this lock can outlast it.)
            val (generation, current) = sessionMutex.withLock {
                sessionGeneration to if (owner.isOver(sessionGeneration)) null else store.read()
            }
            val session = current ?: return@withLock AccessToken.ReauthRequired(ReauthReason.NoSession)

            // ── The interrupted-refresh check ────────────────────────────────
            // Checked BEFORE any network call. If the marker names the token still on disk, a
            // previous refresh was sent and its response never landed, so this token is
            // already spent server-side. Sending it would revoke the family and produce a
            // security warning describing an attack that did not happen.
            //
            // ⛔ ONLY UNDER THIS MUTEX. Holding it is the proof that no refresh is running,
            // since the only call to performRefresh happens under it, so a marker seen here was
            // left by a refresh that is over: an earlier process, or a TransportFailure that
            // deliberately left it set. Callers queued behind a running refresh reach here
            // after it finished and either take the fresh token above or, if it ended in
            // TransportFailure, stop here instead of re-sending a possibly spent token.
            val pending = store.pendingRefreshToken()
            if (pending != null && pending == session.refreshToken) {
                // ⛔ THE CLEAR IS UNDER [sessionMutex], GUARDED BY THE GENERATION CAPTURED WITH THE
                // SESSION ABOVE. A login that adopts between this marker read and the clear has a
                // live session on disk; an unlocked clear wiped it, leaving the new login
                // surviving only in memory and gone at the next cold start. The generation check
                // is the proof the interrupted session is still the current one; when it has
                // moved, [sessionMovedOn] answers whatever replaced it and nothing is cleared.
                //
                // ⚠️ THE MARKER READ ITSELF STAYS OUTSIDE THE LOCK. A store may re-enter the
                // coordinator from inside a read (the sign-out probe in the tests does exactly
                // this), which a [sessionMutex] held across the read would deadlock.
                return@withLock sessionMutex.withLock {
                    if (generation != sessionGeneration) {
                        sessionMovedOn()
                    } else {
                        store.clear()
                        AccessToken.ReauthRequired(ReauthReason.InterruptedRefresh)
                    }
                }
            }

            performRefresh(session, generation)
        }
    }

    /**
     * Adopt the tokens from a completed login (or an initial code exchange).
     *
     * Persists the refresh token before the access token becomes visible, for the same
     * ordering reason as [performRefresh].
     *
     * ⚠️ SUSPEND BECAUSE IT WRITES TO THE KEYSTORE WITH `commit()`. It is called from
     * [NativeLoginFlow]'s completion, which runs on whatever dispatcher handled the OAuth
     * callback — the main thread, in the deep-link case.
     */
    suspend fun adopt(tokens: NativeTokens, deviceId: String) {
        sessionMutex.withLock {
            // ⛔ A NEW SESSION: a refresh still in flight for the previous one must not overwrite it.
            sessionGeneration += 1
            withContext(io) {
                store.write(
                    PersistedSession(
                        refreshToken = tokens.refreshToken,
                        refreshTokenExpiresAt = tokens.refreshTokenExpiresAt,
                        deviceId = deviceId,
                    ),
                )
                store.clearRefreshPending()
            }
            accessToken = tokens.accessToken
            accessTokenExpiresAt = tokens.accessTokenExpiresAt
        }
    }

    /**
     * Discard the cached access token if it is still the one the caller used.
     *
     * ⛔ WITHOUT THIS, A SERVER-SIDE REVOCATION STRANDS THE APP FOR UP TO THE FULL ACCESS
     * TOKEN TTL. An access token is a stateless JWS, but the server checks revocation on
     * every authenticated request (`requireAuth` → `isSessionRevoked`), so a password change,
     * a password reset or an account deletion makes a signature-valid, unexpired token start
     * answering 401 "Session expired. Please sign in again." The fast path in [accessToken]
     * only consults the clock, so it would keep handing back that same dead token for the
     * remainder of its 10 minutes and every request would 401 with no action the user could
     * take to recover.
     *
     * ⛔ THE TOKEN ARGUMENT IS NOT DECORATION — it makes this safe under concurrency. Two
     * requests can 401 together; the first invalidates and refreshes, the second then calls
     * this with the OLD token and must not wipe the good one that just replaced it. Comparing
     * before clearing turns the second call into a no-op. An unconditional `accessToken =
     * null` would throw away a valid token and force an extra refresh — and extra refreshes
     * are exactly what the 429-driven sign-out this class guards against is made of.
     *
     * @return true if the cached token was actually discarded.
     */
    fun invalidateAccessToken(token: String): Boolean {
        if (accessToken != token) return false
        accessToken = null
        accessTokenExpiresAt = 0L
        return true
    }

    /**
     * Local sign-out. The caller is responsible for `POST /api/auth/native/revoke`.
     *
     * ⛔ THE IN-MEMORY TOKEN IS CLEARED FIRST, BEFORE THE SUSPENDING DISK WIPE. Doing the disk
     * work first would leave a window — however short — in which the coordinator still hands a
     * live access token to a request racing the sign-out. Order matters more here than the
     * dispatcher does.
     */
    suspend fun forget() {
        accessToken = null
        accessTokenExpiresAt = 0L
        // ⛔ ORDERED AGAINST A REFRESH'S WRITES, AND IT ENDS THE SESSION IT RAN UNDER. Without the
        // generation bump, a refresh that was already in flight persisted its successor into the
        // wiped store and republished an access token after this had returned. See
        // [sessionGeneration].
        sessionMutex.withLock {
            sessionGeneration += 1
            withContext(io) { store.clear() }
            accessToken = null
            accessTokenExpiresAt = 0L
        }
    }

    private fun cachedIfFresh(): String? {
        val token = accessToken ?: return null
        return if (needsRefresh(accessTokenExpiresAt)) null else token
    }

    private fun needsRefresh(expiresAt: Long): Boolean = nowMillis() + EARLY_MARGIN_MS >= expiresAt

    /**
     * ⛔ THE WHOLE ROTATION IS [NonCancellable], AND THAT IS NOT DEFENSIVE TIDYING. This runs in
     * the calling coroutine's job, and the callers are `viewModelScope` and Paging loads — both
     * routinely cancelled by ordinary navigation. Cancelled anywhere in the middle, the rotation
     * is not undone, it is merely UNOBSERVED:
     *
     *   - after `markRefreshPending` but before the request: the marker names a token that was
     *     never sent, so the next attempt reads it as an interrupted refresh and signs the user
     *     out for navigating away;
     *   - after the response but before `store.write`: the server HAS rotated, the successor
     *     exists only in the discarded result, and the session is unrecoverable.
     *
     * A refresh is a state transition shared with the server; once begun it has to be carried to
     * a persisted conclusion. Bounded by OkHttp's 30s `callTimeout`, so this cannot hang a
     * cancelled scope indefinitely.
     */
    private suspend fun performRefresh(current: PersistedSession, generation: Long): AccessToken =
        withContext(NonCancellable) {
            // ⛔ MARKER BEFORE NETWORK, AND IT MUST BE DURABLE. If this write is buffered, it
            // is lost in exactly the crash it exists to detect.
            sessionMutex.withLock {
                if (generation != sessionGeneration) return@withContext sessionMovedOn()
                store.markRefreshPending(current.refreshToken)
            }
            val outcome = refreshApi.refresh(current.refreshToken)
            sessionMutex.withLock {
                // ⛔ THE SESSION ENDED (OR WAS REPLACED) WHILE THE REQUEST WAS OUT: touch nothing.
                // Persisting the successor would undo a sign-out; clearing on a rejection would
                // wipe the session a new login just wrote.
                if (generation != sessionGeneration) {
                    sessionMovedOn()
                } else {
                    completeRefresh(current, outcome)
                }
            }
        }

    /**
     * What a caller acting on a session that is no longer current answers, whether a refresh whose
     * request outlived it or a clear a login landed inside: the session that replaced it, if it
     * has a live access token (a login landed meanwhile), else no session at all (a sign-out did).
     */
    private fun sessionMovedOn(): AccessToken =
        cachedIfFresh()?.let { AccessToken.Available(it) } ?: AccessToken.ReauthRequired(ReauthReason.NoSession)

    private fun completeRefresh(current: PersistedSession, outcome: RefreshResult): AccessToken {
        val rotated = when (outcome) {
            is RefreshResult.Success -> outcome.tokens
            RefreshResult.Rejected -> {
                // The server collapses unknown / expired / revoked / replayed into one
                // opaque `invalid_grant`, on purpose, so there is nothing to distinguish
                // here. Any of them means this credential is dead.
                store.clear()
                return AccessToken.ReauthRequired(ReauthReason.RefreshRejected)
            }
            RefreshResult.RateLimited -> {
                // ⛔ The token was NOT consumed — the server rate-limits before rotating — so
                // the marker MUST be cleared. Leaving it set would make the next attempt
                // report InterruptedRefresh and sign the user out over a transient 429.
                store.clearRefreshPending()
                return AccessToken.RetryLater
            }
            RefreshResult.TransportFailure -> {
                // ⚠️ The marker is deliberately LEFT SET. The request may have reached the
                // server and rotated the token even though the response did not arrive —
                // that is indistinguishable from here. Clearing the marker would let a
                // later attempt present the possibly-spent token and revoke the family.
                // Leaving it set costs a re-login in the ambiguous case and prevents a
                // false replay alarm; the next attempt takes the InterruptedRefresh path.
                return AccessToken.ReauthRequired(ReauthReason.RefreshUnreachable)
            }
            RefreshResult.NotSent -> {
                // ⛔ THE REQUEST NEVER LEFT THE DEVICE, so the token is provably unspent and
                // this is handled like the 429 above: clear the marker, keep the session, let the
                // caller retry. Leaving it set is what signed people out for opening the app
                // offline. See RefreshResult.NotSent. ⚠️ Its own outcome rather than RetryLater:
                // the device is offline, which is what a saved read answers.
                store.clearRefreshPending()
                return AccessToken.Offline
            }
        }

        // ⛔ PERSIST THE SUCCESSOR BEFORE ANY CALLER CAN USE ITS ACCESS TOKEN. Returning
        // first and writing after leaves a window where the app is making authenticated
        // requests with a refresh token that only exists in memory; a crash there loses
        // the successor while the server has already rotated the predecessor.
        store.write(
            PersistedSession(
                refreshToken = rotated.refreshToken,
                refreshTokenExpiresAt = rotated.refreshTokenExpiresAt,
                deviceId = current.deviceId,
            ),
        )
        store.clearRefreshPending()

        accessToken = rotated.accessToken
        accessTokenExpiresAt = rotated.accessTokenExpiresAt
        return AccessToken.Available(rotated.accessToken)
    }

    companion object {
        /**
         * Refresh this far before the access token actually expires.
         *
         * 60s against a 10-minute TTL. Sized to cover a slow request plus the server's own
         * 5s clock-skew tolerance, without refreshing so eagerly that the effective token
         * lifetime shrinks meaningfully. Raising it materially would increase refresh
         * traffic sixfold at 10-minute TTLs for no benefit.
         */
        const val EARLY_MARGIN_MS: Long = 60_000
    }
}

/** Whether a request of this session comes too late. Null is a request of whatever session is [current]. */
private fun Long?.isOver(current: Long): Boolean = this != null && this != current

/** Result of asking for an access token. */
sealed interface AccessToken {
    data class Available(val token: String) : AccessToken

    /** Terminal. Route to login; do not retry. */
    data class ReauthRequired(val reason: ReauthReason) : AccessToken

    /**
     * Transient. The session is intact and the stored token is still valid — the refresh was
     * merely rate-limited. Fail the in-flight request, keep the user signed in, try again
     * later.
     *
     * ⛔ Do NOT treat this as a sign-out. That is the entire reason it is a separate case
     * rather than another [ReauthReason].
     */
    data object RetryLater : AccessToken

    /**
     * Transient, like [RetryLater]: the session is intact, but the refresh could not leave the
     * device, so it is offline. Not a sign-out either.
     */
    data object Offline : AccessToken
}

enum class ReauthReason {
    /** Never signed in, or signed out locally. */
    NoSession,

    /**
     * A refresh was in flight when the process died. The stored token is presumed spent.
     * ⚠️ Not a security event — see [TokenStore].
     */
    InterruptedRefresh,

    /** The 60-day sliding window elapsed without the app being opened. */
    RefreshTokenExpired,

    /**
     * The server refused the token: unknown, expired, revoked, or replayed. Indistinguishable
     * by design.
     */
    RefreshRejected,

    /**
     * The refresh could not be delivered or its response was lost. The next attempt will
     * report [InterruptedRefresh] because the marker is intentionally still set.
     */
    RefreshUnreachable,
}

/** The network seam. */
interface RefreshApi {
    suspend fun refresh(refreshToken: String): RefreshResult
}

sealed interface RefreshResult {
    data class Success(val tokens: NativeTokens) : RefreshResult

    /**
     * A definite 401 `invalid_grant`. The credential is dead — unknown, expired, revoked or
     * replayed, indistinguishable by design.
     */
    data object Rejected : RefreshResult

    /**
     * HTTP 429.
     *
     * ⛔ NOT A DEAD CREDENTIAL, AND CONFLATING IT WITH ONE LOGS THE USER OUT FOR NOTHING. The
     * refresh route runs its rate-limit check BEFORE `rotateNativeSession`, so on a 429 the
     * token was provably never consumed and is still perfectly valid. The server's own comment
     * sizes the limit to allow "several devices behind one NAT", which is exactly when this
     * fires in the field — an office where two staff phones share an egress IP.
     *
     * The correct handling is therefore: keep the session, clear the pending marker (the token
     * is known-unspent), and let the caller retry later.
     */
    data object RateLimited : RefreshResult

    /**
     * No usable answer — timeout, 5xx, an unreadable 200. ⚠️ AMBIGUOUS: the server may have
     * processed the rotation anyway, which is why the pending marker is left set.
     */
    data object TransportFailure : RefreshResult

    /**
     * The request PROVABLY never left the device — DNS failure, connection refused, no route,
     * a TLS handshake that never completed.
     *
     * ⛔ DISTINCT FROM [TransportFailure] BECAUSE CONFLATING THEM SIGNED PEOPLE OUT FOR BEING
     * OFFLINE. Both were mapped to [TransportFailure], which leaves the pending marker set
     * because the token *might* have been spent. For a connect-phase failure it provably was
     * not: no byte reached the server. So opening the app in airplane mode — any cold start
     * more than ten minutes after last use, since the access token is memory-only — marked the
     * refresh token pending, failed to send it, and the next attempt saw marker == stored token
     * and cleared the session. One offline app-open cost a re-login.
     *
     * Handled exactly like [RateLimited]: the token is known-unspent, so clear the marker, keep
     * the session, and let the caller retry.
     *
     * ⚠️ A [java.net.SocketTimeoutException] is deliberately NOT in this category. A connect
     * timeout and a read timeout are the same exception type, and a read timeout means the
     * request was already sent — so it stays ambiguous.
     */
    data object NotSent : RefreshResult
}
