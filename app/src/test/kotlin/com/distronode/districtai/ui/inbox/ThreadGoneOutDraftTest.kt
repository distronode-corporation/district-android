// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.inbox

import androidx.lifecycle.SavedStateHandle
import com.distronode.districtai.core.data.ComposerRepository
import com.distronode.districtai.core.data.InboxRepository
import com.distronode.districtai.core.data.WhatsAppRepository
import com.distronode.districtai.core.model.CHANNEL_SMS
import com.distronode.districtai.core.model.DraftResponse
import com.distronode.districtai.core.model.MessageDraft
import com.distronode.districtai.core.model.ReplyTarget
import com.distronode.districtai.core.model.TimelineEvent
import com.distronode.districtai.core.model.TimelineResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.testing.FakeDistrictApi
import com.distronode.districtai.core.network.testing.FakeWhatsAppApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The saved draft of a reply whose answer was lost and that went out after all: the thread was left
 * while the reply was not in it, and shows it when it is opened again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThreadGoneOutDraftTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val mainDispatcher = MainDispatcherRule(dispatcher)

    private val api = FakeDistrictApi().apply {
        timelineResult = ApiResult.Success(TimelineResponse(success = true))
        sendResult = ApiResult.HttpFailure(status = 502, message = "")
    }

    /** ⚠️ One for both visits, as in the app: it is what remembers the reply. */
    private val services =
        ThreadServices(InboxRepository(api), ComposerRepository(api), WhatsAppRepository(FakeWhatsAppApi()))

    private fun open(workspaceId: String = "ws-1") = ThreadViewModel(
        services = services,
        target = ThreadTarget(
            workspaceId = workspaceId,
            contactId = "c1",
            address = TO,
            threadKey = "contact:c1",
            replyTarget = ReplyTarget(TO, CHANNEL_SMS),
        ),
        role = WorkspaceRole.CLIENT,
        attachmentReader = AttachmentReader { null },
        savedState = SavedStateHandle(),
    )

    /** Sends [WORDS] and loses the answer; from then on the thread shows them sent. */
    private fun TestScope.loseReply() {
        val vm = open()
        advanceUntilIdle()
        vm.onComposerChange(WORDS)
        vm.send(WORDS)
        advanceUntilIdle()
        assertEquals("not in the thread yet", WORDS, vm.composerText.value)
        val sent = TimelineEvent(
            id = "m9",
            type = CHANNEL_SMS,
            timestamp = Instant.now().toString(),
            direction = "outbound",
            body = WORDS,
            status = "sent",
        )
        api.timelineResult = ApiResult.Success(TimelineResponse(success = true, timeline = listOf(sent)))
        api.draftResult = ApiResult.Success(DraftResponse(success = true, draft = MessageDraft(body = WORDS)))
    }

    @Test
    fun `it is not put back when the thread was read first, and is deleted`() = runTest(dispatcher) {
        loseReply()

        val vm = open()
        advanceUntilIdle()

        assertEquals("", vm.composerText.value)
        assertEquals(listOf("contact:c1"), api.draftDeletes)
    }

    @Test
    fun `it leaves the box when the draft was read first`() = runTest(dispatcher) {
        loseReply()
        val thread = CompletableDeferred<Unit>()
        api.timelineGate = thread

        val vm = open()
        advanceUntilIdle()
        assertEquals(WORDS, vm.composerText.value)
        thread.complete(Unit)
        advanceUntilIdle()

        assertEquals("", vm.composerText.value)
        assertEquals(listOf("contact:c1"), api.draftDeletes)
    }

    @Test
    fun `the same words written again on purpose are kept`() = runTest(dispatcher) {
        loseReply()
        val vm = open()
        advanceUntilIdle()
        api.draftDeletes.clear()

        vm.onComposerChange(WORDS)
        advanceUntilIdle()
        assertEquals(WORDS, open().also { advanceUntilIdle() }.composerText.value)
        assertTrue(api.draftDeletes.isEmpty())
    }

    /** ⛔ Two workspaces can have the same customer, and only one of the two replies went out. */
    @Test
    fun `the same words to the same customer in another workspace are kept`() = runTest(dispatcher) {
        loseReply()
        open()
        advanceUntilIdle()
        api.draftDeletes.clear()

        val vm = open("ws-2")
        advanceUntilIdle()

        assertEquals(WORDS, vm.composerText.value)
        assertTrue(api.draftDeletes.isEmpty())
    }

    private companion object {
        const val TO = "+14165550142"
        const val WORDS = "on our way"
    }
}
