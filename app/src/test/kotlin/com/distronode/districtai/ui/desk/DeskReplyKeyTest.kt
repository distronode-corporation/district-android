// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.desk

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
import com.distronode.districtai.core.network.testing.FakeDeskApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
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
import org.junit.Rule
import org.junit.Test

/**
 * The key a reply is sent with, and what becomes of a reply whose answer was lost, or that was sent
 * and could not be read back.
 *
 * The rest of the ticket's state machine is in [DeskTicketViewModelTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeskReplyKeyTest {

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
    fun `a lost reply found in the thread does not say what became of an earlier one's email`() = runTest {
        val earlier = team("m2", "On it.")
        val api = api().apply {
            replyResult = ApiResult.Success(
                DeskReplyResponse(
                    success = true,
                    ticket = DeskTicketSummary(id = "tkt_1", status = "waiting"),
                    message = earlier,
                    notified = true,
                ),
            )
        }
        val model = viewModel(api)
        advanceUntilIdle()
        reply(model, "On it.")
        assertEquals(true, content(model).lastNotified)

        api.replyResult = lost
        api.ticketResult = thread(earlier, team("m3", "Done."))
        reply(model, "Done.")

        assertNull(content(model).sendFailure)
        assertNull(content(model).lastNotified)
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
}
