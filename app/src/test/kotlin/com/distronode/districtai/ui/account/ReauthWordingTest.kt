// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.account

import com.distronode.districtai.R
import com.distronode.districtai.core.network.ApiErrorEnvelope
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.ui.UiText
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which failures carry the service's code and its sentence, and which carry neither. */
class ReauthWordingTest {

    private val failures: List<ApiResult.Failure> = listOf(
        ApiResult.Forbidden("f", "c-f"),
        ApiResult.NotFound("n", "c-n"),
        ApiResult.RateLimited("r", code = "c-r"),
        ApiResult.HttpFailure(400, "h", "c-h"),
        ApiResult.RegionsDegraded("d", listOf("eu")),
        ApiResult.Unauthorized(null),
        ApiResult.NetworkFailure(IOException("x")),
        ApiResult.DecodeFailure(IllegalStateException(), ""),
    )

    @Test
    fun `the code comes from the four failures that carry one`() {
        assertEquals(listOf("c-f", "c-n", "c-r", "c-h", null, null, null, null), failures.map { it.code })
    }

    @Test
    fun `the service's sentence comes from the five failures that carry one`() {
        assertEquals(listOf("f", "n", "r", "h", "d", null, null, null), failures.map { it.serverMessage })
    }

    @Test
    fun `the client's stand-in is no sentence, so the code or the screen speaks`() {
        val own = R.string.two_step_error_load
        fun said(message: String, code: String?) = serviceSentence(ApiResult.HttpFailure(400, message, code), own)
        val standIn = ApiErrorEnvelope.FALLBACK_MESSAGE

        assertEquals(UiText.Server("Try later.", "conflict", fallback = own), said("Try later.", "conflict"))
        listOf(standIn, "$standIn (JsonDecodingException)", " ").forEach { message ->
            assertEquals(UiText.Resource(own), said(message, null))
        }
        assertEquals(UiText.Resource(own), said(standIn, "a_code_this_build_does_not_know"))
        assertEquals(UiText.Resource(R.string.api_error_not_found), said(standIn, "not_found"))
        assertEquals(
            UiText.Resource(R.string.api_error_invalid_params_without_list),
            said(standIn, "invalid_params"),
        )
        assertEquals("a failure that carries no words", UiText.Resource(own), serviceSentence(failures.last(), own))
    }

    @Test
    fun `a proof says nothing`() {
        assertNull(ssoFailure(SsoReauthOutcome.Proved(300)))
    }
}
