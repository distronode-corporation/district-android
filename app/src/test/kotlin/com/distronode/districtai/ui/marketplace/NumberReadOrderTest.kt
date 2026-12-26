// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.marketplace

import com.distronode.districtai.core.data.NumberProvisioningRepository
import com.distronode.districtai.core.model.NumberRegistration
import com.distronode.districtai.core.model.NumberRegistrationsResponse
import com.distronode.districtai.core.model.SipTrunk
import com.distronode.districtai.core.model.SipTrunksResponse
import com.distronode.districtai.core.model.VerifyServiceResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.CarrierAccountApi
import com.distronode.districtai.core.network.NumberProvisioningApi
import com.distronode.districtai.core.network.testing.FakeCarrierAccountApi
import com.distronode.districtai.core.network.testing.FakeNumberProvisioningApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Two reads of one section that answer in the other order: the newer one's answer stays. */
@OptIn(ExperimentalCoroutinesApi::class)
class NumberReadOrderTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val main = MainDispatcherRule(dispatcher)

    private val filings = mutableListOf<CompletableDeferred<ApiResult<NumberRegistrationsResponse>>>()
    private val passcode = mutableListOf<CompletableDeferred<ApiResult<VerifyServiceResponse>>>()
    private val trunks = mutableListOf<CompletableDeferred<ApiResult<SipTrunksResponse>>>()

    private val numbers = object : NumberProvisioningApi by FakeNumberProvisioningApi() {
        override suspend fun numberRegistrations(workspaceId: String) =
            CompletableDeferred<ApiResult<NumberRegistrationsResponse>>().also { filings += it }.await()
    }

    private val carrier = object : CarrierAccountApi by FakeCarrierAccountApi() {
        override suspend fun verifyService(workspaceId: String) =
            CompletableDeferred<ApiResult<VerifyServiceResponse>>().also { passcode += it }.await()

        override suspend fun sipTrunks(workspaceId: String) =
            CompletableDeferred<ApiResult<SipTrunksResponse>>().also { trunks += it }.await()
    }

    private val vm by lazy {
        NumberProvisioningViewModel(NumberProvisioningRepository(numbers, carrier), "ws", WorkspaceRole.AGENCY)
    }

    @Test
    fun `an older list of filings does not bring a draft back`() = runTest(dispatcher) {
        repeat(2) {
            vm.loadRegistrations()
            advanceUntilIdle()
        }
        fun listed(status: String) = ApiResult.Success(
            NumberRegistrationsResponse(true, listOf(NumberRegistration(id = "BU1", status = status))),
        )
        filings[1].complete(listed("pending-review"))
        advanceUntilIdle()
        val newer = vm.state.value.registrations
        filings[0].complete(listed("draft"))
        advanceUntilIdle()
        assertEquals(newer, vm.state.value.registrations)
    }

    @Test
    fun `an older read of the passcode sender does not turn it off again`() = runTest(dispatcher) {
        repeat(3) {
            vm.loadVerify()
            advanceUntilIdle()
        }
        val on = SectionState.Ready(VerifyService(enabled = true))
        passcode[1].complete(ApiResult.Success(VerifyServiceResponse(success = true, enabled = false)))
        advanceUntilIdle()
        assertEquals("a newer one is on its way", SectionState.Loading, vm.state.value.verify)
        passcode[2].complete(ApiResult.Success(VerifyServiceResponse(success = true, enabled = true)))
        advanceUntilIdle()
        passcode[0].complete(ApiResult.Success(VerifyServiceResponse(success = true, enabled = false)))
        advanceUntilIdle()
        assertEquals(on, vm.state.value.verify)

        // Nor does one from before the switch was answered.
        vm.loadVerify()
        advanceUntilIdle()
        vm.setVerify(true)
        advanceUntilIdle()
        passcode[3].complete(ApiResult.Success(VerifyServiceResponse(success = true, enabled = false)))
        advanceUntilIdle()
        assertEquals(on, vm.state.value.verify)
    }

    @Test
    fun `an older list of trunks does not take a new one away`() = runTest(dispatcher) {
        repeat(2) {
            vm.loadSip()
            advanceUntilIdle()
        }
        val trunk = SipTrunk(id = "T1")
        trunks[1].complete(ApiResult.Success(SipTrunksResponse(success = true, trunks = listOf(trunk))))
        advanceUntilIdle()
        trunks[0].complete(ApiResult.Success(SipTrunksResponse(success = true)))
        advanceUntilIdle()
        assertEquals(SectionState.Ready(listOf(trunk)), vm.state.value.sip)
    }
}
