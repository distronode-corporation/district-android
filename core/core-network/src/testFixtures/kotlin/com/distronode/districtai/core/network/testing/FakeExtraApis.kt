// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.core.network.testing

import com.distronode.districtai.core.model.AvailabilityResponse
import com.distronode.districtai.core.model.CallHangUpResponse
import com.distronode.districtai.core.model.CallHandlingResponse
import com.distronode.districtai.core.model.MessageSearchResponse
import com.distronode.districtai.core.model.MessageSenderResponse
import com.distronode.districtai.core.model.MessageThreadResponse
import com.distronode.districtai.core.model.PersonaOptionsResponse
import com.distronode.districtai.core.model.PersonaPreviewForm
import com.distronode.districtai.core.model.PersonaPreviewTokenResponse
import com.distronode.districtai.core.model.VoiceStudioResponse
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.CallControlApi
import com.distronode.districtai.core.network.CallHandlingApi
import com.distronode.districtai.core.network.InboxExtrasApi
import com.distronode.districtai.core.network.PersonaApi
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred

/**
 * Fakes for the four interfaces that sit beside `DistrictApi`.
 *
 * ⛔ SEPARATE FROM [FakeDistrictApi] RATHER THAN FOLDED IN. That class already crossed detekt's
 * `LargeClass` ceiling once and had to delegate a slice out; these four have one to four methods
 * each, and keeping them apart is also what keeps the production split's whole point — that adding
 * an endpoint does not touch a file everyone else is editing — true of the test tier too.
 */
class FakePersonaApi : PersonaApi {

    var optionsResult: ApiResult<PersonaOptionsResponse> =
        ApiResult.Success(PersonaOptionsResponse(success = true))

    var previewResult: ApiResult<PersonaPreviewTokenResponse> =
        ApiResult.Success(PersonaPreviewTokenResponse(success = true))

    /**
     * ⚠️ Every mint, recorded WITH its workspace, because the route is billable and NOT idempotent,
     * and a mint charged to the wrong workspace is a billing error rather than a cosmetic one.
     */
    val previewCalls = mutableListOf<Pair<String, PersonaPreviewForm>>()

    override suspend fun personaOptions(workspaceId: String) = optionsResult

    /** ⚠️ No default success: a Studio read is a large object a test builds on purpose. */
    var voiceStudioResults: ArrayDeque<ApiResult<VoiceStudioResponse>> = ArrayDeque()

    /** Every Studio read, by workspace. */
    val voiceStudioCalls = mutableListOf<String>()

    override suspend fun personaVoiceStudio(workspaceId: String): ApiResult<VoiceStudioResponse> {
        voiceStudioCalls += workspaceId
        return voiceStudioResults.removeFirstOrNull()
            ?: ApiResult.NetworkFailure(IOException("no Studio read queued"))
    }

    /** When set, [personaPreviewToken] waits for it before returning: a mint still in flight. */
    var previewGate: CompletableDeferred<Unit>? = null

    override suspend fun personaPreviewToken(
        workspaceId: String,
        form: PersonaPreviewForm,
    ): ApiResult<PersonaPreviewTokenResponse> {
        previewCalls += workspaceId to form
        previewGate?.await()
        return previewResult
    }
}

class FakeCallHandlingApi : CallHandlingApi {

    var handlingResult: ApiResult<CallHandlingResponse> =
        ApiResult.Success(CallHandlingResponse(success = true))

    var availabilityResult: ApiResult<AvailabilityResponse> =
        ApiResult.Success(AvailabilityResponse(success = true))

    /** ⚠️ The exact pair sent, so "only what changed goes on the wire" is checkable. */
    val handlingWrites = mutableListOf<Pair<String?, Int?>>()
    val availabilityWrites = mutableListOf<Boolean>()

    override suspend fun callHandling(workspaceId: String) = handlingResult

    override suspend fun saveCallHandling(
        workspaceId: String,
        callHandling: String?,
        appRingSeconds: Int?,
    ): ApiResult<CallHandlingResponse> {
        handlingWrites += callHandling to appRingSeconds
        return handlingResult
    }

    override suspend fun availability(workspaceId: String) = availabilityResult

    override suspend fun saveAvailability(
        workspaceId: String,
        availableForCalls: Boolean,
    ): ApiResult<AvailabilityResponse> {
        availabilityWrites += availableForCalls
        return availabilityResult
    }
}

class FakeInboxExtrasApi : InboxExtrasApi {

    var searchResult: ApiResult<MessageSearchResponse> =
        ApiResult.Success(MessageSearchResponse(success = true))

    var threadResult: ApiResult<MessageThreadResponse> =
        ApiResult.Success(MessageThreadResponse(success = true))

    /** ⚠️ Recorded so "a query below the floor sends nothing" is an assertion rather than a hope. */
    val searches = mutableListOf<String>()

    override suspend fun searchMessages(
        workspaceId: String,
        query: String,
    ): ApiResult<MessageSearchResponse> {
        searches += query
        return searchResult
    }

    /** (workspaceId, messageId) pairs: the push resolver must send the PUSH's workspace, not a fallback. */
    val threadRequests = mutableListOf<Pair<String, String>>()

    override suspend fun messageThread(workspaceId: String, messageId: String): ApiResult<MessageThreadResponse> {
        threadRequests += workspaceId to messageId
        return threadResult
    }

    /** ⚠️ No name by default: a test about the named title sets one. */
    var senderResult: ApiResult<MessageSenderResponse> =
        ApiResult.Success(MessageSenderResponse(success = true))

    /** (workspaceId, messageId) pairs, as [threadRequests]. */
    val senderRequests = mutableListOf<Pair<String, String>>()

    /** When set, [messageSender] waits for it: a lookup still in flight, or one that never answers. */
    var senderGate: CompletableDeferred<Unit>? = null

    override suspend fun messageSender(workspaceId: String, messageId: String): ApiResult<MessageSenderResponse> {
        senderRequests += workspaceId to messageId
        senderGate?.await()
        return senderResult
    }
}

class FakeCallControlApi : CallControlApi {

    /** A test changes it to sign out or in. ⚠️ A refresh is no change, as in the real one. */
    override var session: Long = 1L

    /**
     * ⚠️ `ended` LEFT TO ITS WIRE DEFAULT (`false`, "the room was already gone"), which is also a
     * success. A test about which of the two endings was reported sets it explicitly.
     */
    var result: ApiResult<CallHangUpResponse> = ApiResult.Success(CallHangUpResponse(success = true))

    /** ⛔ The count matters as much as the content: nothing may retry a hang-up by itself. */
    val hangUps = mutableListOf<Pair<String, String>>()

    /** When set, [hangUpCall] waits for it before returning: a request still in flight. */
    var gate: CompletableDeferred<Unit>? = null

    override suspend fun hangUpCall(
        workspaceId: String,
        callId: String,
        session: Long?,
    ): ApiResult<CallHangUpResponse> {
        // ⚠️ Not recorded: nothing is sent.
        if (session != null && session != this.session) return ApiResult.Unauthorized(reason = null)
        hangUps += workspaceId to callId
        gate?.await()
        return result
    }
}
