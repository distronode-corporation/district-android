// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

import androidx.lifecycle.viewmodel.CreationExtras
import com.distronode.districtai.core.data.DeskRepository
import com.distronode.districtai.core.model.DeskMessage
import com.distronode.districtai.core.model.DeskReplyResponse
import com.distronode.districtai.core.model.DeskTicketDetail
import com.distronode.districtai.core.model.DeskTicketResponse
import com.distronode.districtai.core.model.DeskTicketStatus
import com.distronode.districtai.core.model.DeskTicketStatusResponse
import com.distronode.districtai.core.model.DeskTicketSummary
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.DeskApi
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.distronode.districtai.core.network.testing.FakeDeskApi
import org.junit.Rule
import com.distronode.districtai.core.network.testing.MainDispatcherRule

/**
 * One ticket's state machine.
 *
 * ⛔ WHAT THIS FILE PROTECTS IS THE ECHO. Both writes here change fields the client did not ask
 * about — a reply auto-sets `waiting` UNLESS the ticket is resolved, and a status change stamps or
 * clears `resolvedAt` — so a screen that adopted the value it SENT would be confidently wrong in
 * exactly the cases that matter, and every figure derived from `resolvedAt` would be plausible and
 * false.
 *
 * ⛔ AND THAT A FAILED WRITE NEVER DESTROYS THE THREAD. The correspondence already on screen is
 * still true and is the thing an operator needs in order to try again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeskTicketViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    private val detail = DeskTicketDetail(
        id = "tkt_1",
        displayReference = "T-1",
        subject = "Leaking tap",
        status = "open",
        messageCount = 1,
        messages = listOf(DeskMessage(id = "m1", authorType = "customer", body = "It drips.")),
    )

    private fun api() = FakeDeskApi().apply {
        ticketResult = ApiResult.Success(DeskTicketResponse(success = true, ticket = detail))
    }

    private fun viewModel(
        api: FakeDeskApi,
        role: WorkspaceRole? = WorkspaceRole.CLIENT,
        ticketId: String = "tkt_1",
    ) = DeskTicketViewModel(
        DeskRepository(api),
        workspaceId = "ws-1",
        ticketId = ticketId,
        role = role,
    )

    @Test
    fun `a viewer sends no read at all`() = runTest {
        val api = api()

        val model = viewModel(api, role = WorkspaceRole.VIEWER)
        advanceUntilIdle()

        assertFalse(model.canUse)
        assertEquals(0, api.ticketDetailReads)
    }

    @Test
    fun `the thread loads`() = runTest {
        val model = viewModel(api())
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertEquals("T-1", state.ticket.displayReference)
        assertEquals(listOf("m1"), state.messages.map { it.id })
    }

    // ── The reply ────────────────────────────────────────────────────────────

    @Test
    fun `a reply adopts the echoed STATUS rather than assuming waiting`() = runTest {
        // ⛔ THE SERVER LEAVES A RESOLVED TICKET ALONE. A client that assumed `waiting` would be
        // wrong for exactly the ticket an operator is most likely answering as a courtesy.
        val api = api().apply {
            replyResult = ApiResult.Success(
                DeskReplyResponse(
                    success = true,
                    ticket = DeskTicketSummary(id = "tkt_1", status = "resolved"),
                    message = DeskMessage(id = "m2", authorType = "team", body = "Done."),
                    notified = true,
                ),
            )
        }
        val model = viewModel(api)
        advanceUntilIdle()

        model.editDraft("Done.")
        model.send()
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertEquals(DeskTicketStatus.RESOLVED, state.ticket.knownStatus)
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertEquals(true, state.lastNotified)
        // ⚠️ The draft is cleared only on success.
        assertEquals("", model.draft.value)
    }

    @Test
    fun `a degraded replay re-reads rather than guessing a status`() = runTest {
        // ⛔ THE REPLY LANDED AND THE SERVER CANNOT SAY WHICH ONE. Re-reading is the only way to
        // show the truth; inventing `waiting` here is exactly the mistake this class exists to
        // prevent.
        val api = api().apply {
            replyResult = ApiResult.Success(DeskReplyResponse(success = true, deduplicated = true))
        }
        val model = viewModel(api)
        advanceUntilIdle()
        val before = api.ticketDetailReads

        model.editDraft("Done.")
        model.send()
        advanceUntilIdle()

        assertTrue("the thread must be re-read", api.ticketDetailReads > before)
    }

    @Test
    fun `a replayed reply re-reads rather than bringing back the first write's status`() = runTest {
        // ⛔ THE TICKET MAY HAVE BEEN RESOLVED SINCE. The replay carries it as it was at the first
        // write, so adopting that status would show it as waiting again.
        val api = api().apply {
            replyResult = ApiResult.Success(
                DeskReplyResponse(
                    success = true,
                    ticket = DeskTicketSummary(id = "tkt_1", status = "waiting"),
                    deduplicated = true,
                ),
            )
        }
        val model = viewModel(api)
        advanceUntilIdle()
        val before = api.ticketDetailReads
        val status = detail.status

        model.editDraft("Done.")
        model.send()
        advanceUntilIdle()

        assertTrue("the thread must be re-read", api.ticketDetailReads > before)
        assertEquals(status, (model.state.value as DeskTicketUiState.Content).ticket.status)
        assertEquals("", model.draft.value)
    }

    @Test
    fun `a status changed while the thread is read again is kept, with the messages that were read`() = runTest {
        // ⛔ THE READ MAY BE FROM BEFORE THE STATUS CHANGE. Shown as it came, it would undo on screen
        // what the operator just did.
        val api = api().apply {
            replyResult = ApiResult.Success(DeskReplyResponse(success = true, deduplicated = true))
            statusResult = ApiResult.Success(
                DeskTicketStatusResponse(
                    success = true,
                    ticket = DeskTicketSummary(
                        id = "tkt_1",
                        status = "resolved",
                        resolvedAt = "2026-09-03T09:00:00.000Z",
                    ),
                ),
            )
        }
        var held: CompletableDeferred<Unit>? = null
        val slowRead = object : DeskApi by api {
            override suspend fun deskTicket(workspaceId: String, ticketId: String) =
                api.deskTicket(workspaceId, ticketId).also { held?.await() }
        }
        val model = DeskTicketViewModel(DeskRepository(slowRead), "ws-1", "tkt_1", WorkspaceRole.CLIENT)
        advanceUntilIdle()
        val posted = DeskMessage(id = "m2", authorType = "team", body = "Done.")
        api.ticketResult = ApiResult.Success(
            DeskTicketResponse(success = true, ticket = detail.copy(messages = detail.messages + posted)),
        )
        val gate = CompletableDeferred<Unit>().also { held = it }

        reply(model, "Done.")
        model.setStatus(DeskTicketStatus.RESOLVED)
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertEquals(DeskTicketStatus.RESOLVED, state.ticket.knownStatus)
        assertEquals("2026-09-03T09:00:00.000Z", state.ticket.resolvedAt)
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertFalse(state.sending)
    }

    @Test
    fun `a replayed reply whose thread cannot be read again keeps the thread on screen`() = runTest {
        // ⛔ THE REPLY IS POSTED WHATEVER THE NEXT READ SAYS. A failure screen would read as if it was
        // not, and it would be typed again under a new key.
        val api = api().apply {
            replyResult = ApiResult.Success(
                DeskReplyResponse(success = true, deduplicated = true, notified = true),
            )
        }
        val model = viewModel(api)
        advanceUntilIdle()
        api.ticketResult = ApiResult.NetworkFailure(java.io.IOException())

        model.editDraft("Done.")
        model.send()
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertEquals(listOf("m1"), state.messages.map { it.id })
        assertFalse(state.sending)
        assertNull(state.sendFailure)
        assertEquals(true, state.lastNotified)
        assertEquals("", model.draft.value)
    }

    @Test
    fun `a failed reply keeps the thread AND the draft`() = runTest {
        val api = api().apply {
            replyResult = ApiResult.RateLimited("Too many replies in the last hour.")
        }
        val model = viewModel(api)
        advanceUntilIdle()

        model.editDraft("We will come Tuesday.")
        model.send()
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        // ⛔ THE CORRESPONDENCE ALREADY ON SCREEN IS STILL TRUE. Replacing it with a failure screen
        // would take away the thing the operator needs in order to try again.
        assertEquals(listOf("m1"), state.messages.map { it.id })
        assertEquals("We will come Tuesday.", model.draft.value)
        assertFalse(state.sending)
        assertTrue(state.sendFailure != null)
    }

    @Test
    fun `a blank draft sends nothing`() = runTest {
        val api = api()
        val model = viewModel(api)
        advanceUntilIdle()

        model.editDraft("   ")
        model.send()
        advanceUntilIdle()

        assertTrue(api.replyBodies.isEmpty())
    }

    @Test
    fun `a viewer's reply sends nothing`() = runTest {
        val api = api()
        val model = viewModel(api, role = WorkspaceRole.VIEWER)
        advanceUntilIdle()

        model.editDraft("Hello")
        model.send()
        advanceUntilIdle()

        assertTrue(api.replyBodies.isEmpty())
    }

    // ── The reply's idempotency key ──────────────────────────────────────────

    private val lost = ApiResult.NetworkFailure(java.io.IOException("the answer was lost"))

    /** Types [body] and sends it, to its end. */
    private fun TestScope.reply(model: DeskTicketViewModel, body: String) {
        model.editDraft(body)
        model.send()
        advanceUntilIdle()
    }

    @Test
    fun `the same words keep their key after a lost answer`() = runTest {
        // ⛔ THE REPLY MAY BE IN THE CUSTOMER'S THREAD ALREADY. Only the same key lets the server see
        // the second attempt as the first one's repeat; a new key posts the reply twice.
        val api = api().apply { replyResult = lost }
        val model = viewModel(api)
        advanceUntilIdle()

        reply(model, "On it.")
        // ⚠️ What is SENT is the same: the repository trims it.
        reply(model, "On it. ")
        api.replyResult = ApiResult.Success(DeskReplyResponse(success = true, deduplicated = true))
        reply(model, "On it.")

        assertEquals(3, api.replyKeys.size)
        assertEquals("one reply, one key", 1, api.replyKeys.distinct().size)
        // ⚠️ The route's schema is `z.string().uuid()`: any other string is a 400 for every reply.
        assertEquals(api.replyKeys.first(), UUID.fromString(api.replyKeys.first()).toString())
        assertEquals("", model.draft.value)
    }

    private fun thread(vararg more: DeskMessage) = ApiResult.Success(
        DeskTicketResponse(success = true, ticket = detail.copy(messages = detail.messages + more)),
    )

    private fun team(id: String, body: String) =
        DeskMessage(id = id, authorType = "team", body = body, createdAt = Instant.now().toString())

    @Test
    fun `a lost reply found in the thread is sent, and the same words later are a new one`() = runTest {
        // ⛔ WITH THE OLD KEY THE SERVER WOULD DROP THE LATER REPLY and answer as if it were sent.
        val api = api().apply { replyResult = lost }
        val model = viewModel(api)
        advanceUntilIdle()
        api.ticketResult = thread(team("m2", "Thanks!"))

        reply(model, " Thanks! ")
        assertEquals("", model.draft.value)
        assertNull(content(model).sendFailure)
        assertFalse(content(model).sending)
        assertEquals(listOf("m1", "m2"), content(model).messages.map { it.id })

        reply(model, "Thanks!")
        assertEquals(2, api.replyKeys.distinct().size)
        assertEquals("the reply before this one is not it", "Thanks!", model.draft.value)
        assertTrue(content(model).sendFailure != null)
    }

    @Test
    fun `a lost reply whose thread cannot be read says only that it failed`() = runTest {
        val api = api().apply { replyResult = lost }
        val model = viewModel(api)
        advanceUntilIdle()
        api.ticketResult = lost

        reply(model, "Thanks!")

        assertEquals("Thanks!", model.draft.value)
        assertTrue(content(model).sendFailure != null)
        assertFalse(content(model).replyNotShown)
        assertEquals(listOf("m1"), content(model).messages.map { it.id })
    }

    @Test
    fun `a refused reply is not looked for`() = runTest {
        // ⛔ IT WAS NOT POSTED. The same words in the thread are a colleague's.
        val api = api().apply { replyResult = ApiResult.RateLimited("Too many replies") }
        val model = viewModel(api)
        advanceUntilIdle()
        api.ticketResult = thread(team("m2", "Thanks!"))
        val reads = api.ticketDetailReads

        reply(model, "Thanks!")

        assertEquals(reads, api.ticketDetailReads)
        assertEquals("Thanks!", model.draft.value)
        assertTrue(content(model).sendFailure != null)
        assertFalse(content(model).sending)
    }

    @Test
    fun `a reload that shows a lost reply takes it out of the box`() = runTest {
        // ⛔ LEFT THERE, IT WOULD BE SENT AGAIN UNDER A NEW KEY, and the customer gets it twice.
        val api = api()
        val model = notShown(api)
        api.replyResult = lost
        reply(model, "Anything else?")
        assertEquals("Anything else?", model.draft.value)

        api.ticketResult = thread(team("m2", "Done."), team("m3", "Anything else?"))
        model.reload()
        advanceUntilIdle()

        assertEquals("", model.draft.value)
        assertNull(content(model).sendFailure)
        assertFalse(content(model).replyNotShown)
    }

    @Test
    fun `what is typed while a lost reply is looked for is kept`() = runTest {
        val api = api().apply { replyResult = lost }
        val gate = CompletableDeferred<Unit>()
        var held = false
        val slowRead = object : DeskApi by api {
            override suspend fun deskTicket(workspaceId: String, ticketId: String) =
                api.deskTicket(workspaceId, ticketId).also { if (held) gate.await() }
        }
        val model = DeskTicketViewModel(DeskRepository(slowRead), "ws-1", "tkt_1", WorkspaceRole.CLIENT)
        advanceUntilIdle()
        api.ticketResult = thread(team("m2", "Thanks!"))
        held = true

        reply(model, "Thanks!")
        assertTrue("nothing is sent until it is known", content(model).sending)
        assertTrue("the failure is said at once", content(model).sendFailure != null)
        model.editDraft("And Tuesday?")
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("And Tuesday?", model.draft.value)
        assertNull(content(model).sendFailure)
    }

    @Test
    fun `changed words get a new key`() = runTest {
        val api = api().apply { replyResult = lost }
        val model = viewModel(api)
        advanceUntilIdle()

        reply(model, "On it.")
        reply(model, "On it today.")

        assertEquals(2, api.replyKeys.distinct().size)
    }

    @Test
    fun `words changed and changed back keep their first key`() = runTest {
        // ⛔ THE FIRST TRY MAY HAVE BEEN POSTED. What was tried in between does not change that.
        val api = api().apply { replyResult = lost }
        val model = viewModel(api)
        advanceUntilIdle()

        reply(model, "On it.")
        reply(model, "On it today.")
        reply(model, "On it.")

        assertEquals(3, api.replyKeys.size)
        assertEquals(api.replyKeys[0], api.replyKeys[2])
        assertEquals(2, api.replyKeys.distinct().size)
    }

    @Test
    fun `the same words after a success are a new reply`() = runTest {
        // ⛔ "OK" TWICE IS TWO REPLIES. A key kept past a success would drop the second one.
        val api = api()
        val model = viewModel(api)
        advanceUntilIdle()

        reply(model, "OK")
        reply(model, "OK")

        assertEquals(listOf("OK", "OK"), api.replyBodies)
        assertEquals(2, api.replyKeys.distinct().size)
    }

    @Test
    fun `two tickets never share a key, even for the same words`() = runTest {
        val api = api().apply { replyResult = lost }
        val first = viewModel(api)
        val second = viewModel(api, ticketId = "tkt_2")
        advanceUntilIdle()

        reply(first, "On it.")
        reply(second, "On it.")

        assertEquals(2, api.replyKeys.distinct().size)
    }

    // ── A reply that was sent and is not shown ───────────────────────────────

    private val posted = DeskMessage(id = "m2", authorType = "team", body = "Done.")
    private val replayed = ApiResult.Success(DeskReplyResponse(success = true, deduplicated = true))
    private val withReply = ApiResult.Success(
        DeskTicketResponse(success = true, ticket = detail.copy(messages = detail.messages + posted)),
    )

    private fun content(model: DeskTicketViewModel) = model.state.value as DeskTicketUiState.Content

    /** A thread whose last reply was sent and could not be read back. Every later read fails too. */
    private fun TestScope.notShown(api: FakeDeskApi, over: DeskApi = api): DeskTicketViewModel {
        val model = DeskTicketViewModel(DeskRepository(over), "ws-1", "tkt_1", WorkspaceRole.CLIENT)
        advanceUntilIdle()
        api.replyResult = replayed
        api.ticketResult = lost
        reply(model, "Done.")
        return model
    }

    @Test
    fun `a sent reply that cannot be read back is said to be sent and not shown`() = runTest {
        // ⛔ THE DRAFT IS GONE AND THE THREAD DOES NOT HAVE THE REPLY. With nothing said, it is typed
        // again under a new key and the customer gets it twice.
        val state = content(notShown(api()))

        assertTrue(state.replyNotShown)
        assertNull("the send did not fail", state.sendFailure)
        assertEquals(listOf("m1"), state.messages.map { it.id })
    }

    @Test
    fun `a reload shows the reply and sends nothing`() = runTest {
        val api = api()
        val model = notShown(api)
        api.ticketResult = withReply

        model.reload()
        assertTrue(content(model).reloading)
        assertEquals("the thread stays on screen", listOf("m1"), content(model).messages.map { it.id })
        advanceUntilIdle()

        val state = content(model)
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertFalse(state.replyNotShown)
        assertFalse(state.reloading)
        assertEquals(listOf("Done."), api.replyBodies)
    }

    @Test
    fun `a reload that fails keeps the thread, the notice and the next draft`() = runTest {
        val api = api()
        val model = notShown(api)
        val reads = api.ticketDetailReads
        model.editDraft("Anything else?")

        model.reload()
        advanceUntilIdle()

        val state = content(model)
        assertEquals(reads + 1, api.ticketDetailReads)
        assertTrue(state.replyNotShown)
        assertFalse(state.reloading)
        assertNull(state.sendFailure)
        assertEquals(listOf("m1"), state.messages.map { it.id })
        assertEquals("Anything else?", model.draft.value)
    }

    @Test
    fun `a second reload while the first is in flight reads nothing more, and nothing is sent under it`() = runTest {
        // ⛔ A REPLY SENT UNDER THE READ would be dropped from the thread by an answer older than it.
        val api = api()
        val model = notShown(api)
        val reads = api.ticketDetailReads
        model.editDraft("Anything else?")

        model.reload()
        model.reload()
        model.send()
        advanceUntilIdle()

        assertEquals(reads + 1, api.ticketDetailReads)
        assertEquals(listOf("Done."), api.replyBodies)
        assertEquals("Anything else?", model.draft.value)
    }

    @Test
    fun `there is nothing to reload before the thread loads, while it shows every reply or during a send`() =
        runTest {
            val api = api()
            val model = viewModel(api)
            model.reload()
            advanceUntilIdle()
            assertEquals("the first load only", 1, api.ticketDetailReads)

            model.reload()
            advanceUntilIdle()
            assertEquals(1, api.ticketDetailReads)

            val stuck = notShown(api)
            val reads = api.ticketDetailReads
            api.replyResult = lost
            stuck.editDraft("Anything else?")
            stuck.send()
            stuck.reload()
            advanceUntilIdle()
            assertEquals("the failed reply's own read only", reads + 1, api.ticketDetailReads)
        }

    @Test
    fun `a status changed during a reload is kept, and does not clear the notice`() = runTest {
        val api = api().apply {
            statusResult = ApiResult.Success(
                DeskTicketStatusResponse(success = true, ticket = DeskTicketSummary(id = "tkt_1", status = "resolved")),
            )
        }
        var held: CompletableDeferred<Unit>? = null
        val slowRead = object : DeskApi by api {
            override suspend fun deskTicket(workspaceId: String, ticketId: String) =
                api.deskTicket(workspaceId, ticketId).also { held?.await() }
        }
        val model = notShown(api, over = slowRead)
        api.ticketResult = withReply
        val gate = CompletableDeferred<Unit>().also { held = it }

        model.reload()
        model.setStatus(DeskTicketStatus.RESOLVED)
        advanceUntilIdle()
        // ⚠️ The echo carries no messages, so the reply is still missing from the thread.
        assertTrue(content(model).replyNotShown)
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(DeskTicketStatus.RESOLVED, content(model).ticket.knownStatus)
        assertEquals(listOf("m1", "m2"), content(model).messages.map { it.id })
        assertFalse(content(model).replyNotShown)
    }

    @Test
    fun `a later reply that is shown keeps the notice for the one that is not, until a reload shows it`() = runTest {
        // ⛔ THE LATER REPLY'S ANSWER BRINGS ONLY ITSELF. With the notice gone the first reply is
        // missing with nothing said, and is typed again.
        val api = api()
        val model = notShown(api)

        api.replyResult = lost
        reply(model, "Anything else?")
        assertTrue(content(model).replyNotShown)

        api.replyResult = ApiResult.Success(
            DeskReplyResponse(
                success = true,
                ticket = DeskTicketSummary(id = "tkt_1", status = "waiting"),
                message = DeskMessage(id = "m3", authorType = "team", body = "Anything else?"),
            ),
        )
        reply(model, "Anything else?")
        assertEquals(listOf("m1", "m3"), content(model).messages.map { it.id })
        assertTrue(content(model).replyNotShown)

        api.ticketResult = withReply
        model.reload()
        advanceUntilIdle()
        assertFalse(content(model).replyNotShown)
    }

    @Test
    fun `a sent reply answered without its message is read back, and said to be missing if it cannot be`() = runTest {
        // ⛔ ADOPTING SUCH AN ANSWER would leave the reply out of the thread with nothing said.
        val api = api()
        val model = viewModel(api)
        advanceUntilIdle()
        api.replyResult = ApiResult.Success(
            DeskReplyResponse(success = true, ticket = DeskTicketSummary(id = "tkt_1", status = "waiting")),
        )

        api.ticketResult = withReply
        reply(model, "Done.")
        assertEquals(listOf("m1", "m2"), content(model).messages.map { it.id })
        assertFalse(content(model).replyNotShown)

        api.ticketResult = lost
        reply(model, "Anything else?")
        assertTrue(content(model).replyNotShown)
    }

    // ── The status change ────────────────────────────────────────────────────

    @Test
    fun `a status change adopts the echoed resolvedAt`() = runTest {
        // ⛔ RESOLVING STAMPS IT AND ANYTHING ELSE CLEARS IT, both server-side. A screen holding its
        // own copy would show a resolution time for a ticket that has since been reopened.
        val api = api().apply {
            statusResult = ApiResult.Success(
                DeskTicketStatusResponse(
                    success = true,
                    ticket = DeskTicketSummary(
                        id = "tkt_1",
                        status = "resolved",
                        resolvedAt = "2026-09-03T09:00:00.000Z",
                    ),
                ),
            )
        }
        val model = viewModel(api)
        advanceUntilIdle()

        model.setStatus(DeskTicketStatus.RESOLVED)
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertEquals("2026-09-03T09:00:00.000Z", state.ticket.resolvedAt)
        // ⚠️ The thread survives a status change untouched.
        assertEquals(listOf("m1"), state.messages.map { it.id })
    }

    @Test
    fun `setting the status a ticket already has sends nothing`() = runTest {
        val api = api()
        val model = viewModel(api)
        advanceUntilIdle()

        model.setStatus(DeskTicketStatus.OPEN)
        advanceUntilIdle()

        assertTrue(api.statuses.isEmpty())
    }

    @Test
    fun `a failed status change keeps the thread and the old status`() = runTest {
        val api = api().apply { statusResult = ApiResult.Forbidden("Forbidden") }
        val model = viewModel(api)
        advanceUntilIdle()

        model.setStatus(DeskTicketStatus.RESOLVED)
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertEquals(DeskTicketStatus.OPEN, state.ticket.knownStatus)
        assertEquals(listOf("m1"), state.messages.map { it.id })
        assertTrue(state.statusFailure != null)
        assertFalse(state.statusChanging)
    }

    @Test
    fun `a reply in flight does not disable the status controls`() = runTest {
        // ⚠️ TWO FLAGS, NOT ONE. They are separate controls and an operator may reasonably use one
        // while the other is in flight; a shared "busy" would grey out the reply box because
        // someone tapped Resolve.
        val model = viewModel(api())
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertFalse(state.sending)
        assertFalse(state.statusChanging)
    }

    @Test
    fun `retryOrNoop replays the READ and never a write`() = runTest {
        val api = api().apply { ticketResult = ApiResult.NetworkFailure(java.io.IOException()) }
        val model = viewModel(api)
        advanceUntilIdle()
        val afterFailure = api.ticketDetailReads

        model.retryOrNoop()
        advanceUntilIdle()

        assertTrue(api.ticketDetailReads > afterFailure)
        // ⛔ A REPLY MAY ALREADY HAVE BEEN POSTED when the session expired. Replaying it would put a
        // second message in the customer's thread.
        assertTrue(api.replyBodies.isEmpty())
        assertTrue(api.statuses.isEmpty())
    }

    @Test
    fun `retryOrNoop on a loaded thread re-reads nothing`() = runTest {
        val api = api()
        val model = viewModel(api)
        advanceUntilIdle()
        val reads = api.ticketDetailReads

        model.retryOrNoop()
        advanceUntilIdle()

        assertEquals(reads, api.ticketDetailReads)
    }

    @Test
    fun `a ticket that decodes to drift is a failure rather than an empty thread`() = runTest {
        val api = api().apply {
            ticketResult = ApiResult.Success(DeskTicketResponse(success = true))
        }
        val model = viewModel(api)
        advanceUntilIdle()

        assertTrue(model.state.value is DeskTicketUiState.Failed)
        assertNull((model.state.value as? DeskTicketUiState.Content)?.ticket)
    }

    // ── Guards: nothing is sent from a state that cannot use it ─────────────

    @Test
    fun `a reply or a status change before the thread has loaded sends nothing`() = runTest {
        val api = api().apply { ticketResult = ApiResult.NetworkFailure(java.io.IOException()) }
        val model = viewModel(api)
        advanceUntilIdle()
        assertTrue(model.state.value is DeskTicketUiState.Failed)

        model.editDraft("Hello")
        model.send()
        model.setStatus(DeskTicketStatus.RESOLVED)
        advanceUntilIdle()

        assertTrue(api.replyBodies.isEmpty())
        assertTrue(api.statuses.isEmpty())
    }

    @Test
    fun `a second send while the first is in flight sends nothing more`() = runTest {
        val api = api().apply {
            replyResult = ApiResult.Success(
                DeskReplyResponse(
                    success = true,
                    ticket = DeskTicketSummary(id = "tkt_1", status = "waiting"),
                    message = DeskMessage(id = "m2", authorType = "team", body = "Coming."),
                    notified = true,
                ),
            )
        }
        val model = viewModel(api)
        advanceUntilIdle()

        model.editDraft("Coming.")
        model.send()
        model.send()
        advanceUntilIdle()

        assertEquals(listOf("Coming."), api.replyBodies)
    }

    @Test
    fun `a second status change while the first is in flight sends nothing more`() = runTest {
        val api = api().apply {
            statusResult = ApiResult.Success(
                DeskTicketStatusResponse(
                    success = true,
                    ticket = DeskTicketSummary(id = "tkt_1", status = "resolved"),
                ),
            )
        }
        val model = viewModel(api)
        advanceUntilIdle()

        model.setStatus(DeskTicketStatus.RESOLVED)
        model.setStatus(DeskTicketStatus.WAITING)
        advanceUntilIdle()

        assertEquals(listOf(DeskTicketStatus.RESOLVED), api.statuses)
    }

    @Test
    fun `a viewer's status change sends nothing`() = runTest {
        val api = api()
        val model = viewModel(api, role = WorkspaceRole.VIEWER)
        advanceUntilIdle()

        model.setStatus(DeskTicketStatus.RESOLVED)
        advanceUntilIdle()

        assertTrue(api.statuses.isEmpty())
    }

    @Test
    fun `the factory builds a model for the ticket it was given`() = runTest {
        val api = api()
        val model = DeskTicketViewModel.factory(DeskRepository(api), "ws-1", "tkt_1", WorkspaceRole.CLIENT)
            .create(DeskTicketViewModel::class.java, CreationExtras.Empty)
        advanceUntilIdle()

        assertEquals("tkt_1", model.ticketId)
        assertEquals(1, api.ticketDetailReads)
    }

    @Test
    fun `a status change during a send keeps the delivered reply and stops both spinners`() = runTest {
        // ⛔ THE CHIPS STAY TAPPABLE WHILE A REPLY SENDS. Before the fix the reply landed on its
        // tap-time snapshot and the status change then landed on ITS snapshot (taken with
        // sending = true), so Send spun forever and the delivered reply vanished from the thread.
        val api = api().apply {
            replyResult = ApiResult.Success(
                DeskReplyResponse(
                    success = true,
                    ticket = DeskTicketSummary(id = "tkt_1", status = "waiting"),
                    message = DeskMessage(id = "m2", authorType = "team", body = "On our way."),
                    notified = true,
                ),
            )
            statusResult = ApiResult.Success(
                DeskTicketStatusResponse(
                    success = true,
                    ticket = DeskTicketSummary(id = "tkt_1", status = "resolved"),
                ),
            )
        }
        val replyGate = CompletableDeferred<Unit>()
        val statusGate = CompletableDeferred<Unit>()
        val gated = object : DeskApi by api {
            override suspend fun replyToDeskTicket(
                workspaceId: String,
                ticketId: String,
                message: String,
                idempotencyKey: String?,
            ): ApiResult<DeskReplyResponse> {
                replyGate.await()
                return api.replyToDeskTicket(workspaceId, ticketId, message, idempotencyKey)
            }

            override suspend fun setDeskTicketStatus(
                workspaceId: String,
                ticketId: String,
                status: DeskTicketStatus,
            ): ApiResult<DeskTicketStatusResponse> {
                statusGate.await()
                return api.setDeskTicketStatus(workspaceId, ticketId, status)
            }
        }
        val model = DeskTicketViewModel(
            DeskRepository(gated),
            workspaceId = "ws-1",
            ticketId = "tkt_1",
            role = WorkspaceRole.CLIENT,
        )
        advanceUntilIdle()

        model.editDraft("On our way.")
        model.send()
        model.setStatus(DeskTicketStatus.RESOLVED)
        advanceUntilIdle()
        replyGate.complete(Unit)
        advanceUntilIdle()
        statusGate.complete(Unit)
        advanceUntilIdle()

        val state = model.state.value as DeskTicketUiState.Content
        assertFalse(state.sending)
        assertFalse(state.statusChanging)
        assertEquals(listOf("m1", "m2"), state.messages.map { it.id })
        assertEquals("resolved", state.ticket.status)
        assertEquals(true, state.lastNotified)
    }
}
