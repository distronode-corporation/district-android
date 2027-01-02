// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.marketplace

import com.distronode.districtai.core.data.NumberProvisioningRepository
import com.distronode.districtai.core.model.VerifyServiceResponse
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.core.network.testing.FakeCarrierAccountApi
import com.distronode.districtai.core.network.testing.FakeNumberProvisioningApi
import com.distronode.districtai.core.network.testing.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The passcode sender and the A2P filing while the answer about one of them is missing. */
@OptIn(ExperimentalCoroutinesApi::class)
class NumberLostAnswerTest {

    private val dispatcher = StandardTestDispatcher()

    @get:Rule
    val main = MainDispatcherRule(dispatcher)

    private val carrier = FakeCarrierAccountApi()

    private fun viewModel() =
        NumberProvisioningViewModel(
            NumberProvisioningRepository(FakeNumberProvisioningApi(), carrier),
            "ws",
            WorkspaceRole.AGENCY,
        )

    private val NumberProvisioningViewModel.now get() = state.value

    @Test
    fun `off is no answer to a lost on, and either is one to a lost off`() = runTest(dispatcher) {
        carrier.setVerifyResult = ApiResult.HttpFailure(502, "carrier down")
        val vm = viewModel()
        fun lostAndRead(asked: Boolean, read: Boolean): Boolean {
            vm.setVerify(asked)
            advanceUntilIdle()
            assertFalse(vm.now.isArmed(NumberWriteTarget.Verify))
            carrier.verifyResult = ApiResult.Success(VerifyServiceResponse(success = true, enabled = read))
            vm.loadVerify()
            advanceUntilIdle()
            return vm.now.isArmed(NumberWriteTarget.Verify)
        }
        assertTrue("still on: it can be switched off again", lostAndRead(asked = false, read = true))
        assertTrue("it is off", lostAndRead(asked = false, read = false))
        assertFalse("the switch may still be at work", lostAndRead(asked = true, read = false))
        assertEquals("the screen still says what it read", SectionState.Ready(VerifyService(false)), vm.now.verify)
    }

    @Test
    fun `a lost A2P filing holds the passcode sender back, and the other way round`() = runTest(dispatcher) {
        carrier.a2pResult = ApiResult.HttpFailure(503, "down")
        val filing = viewModel()
        filing.updateA2PDraft(
            A2PDraft(businessName = "A", campaignDescription = "d", sampleOne = "1", sampleTwo = "2")
        )
        filing.requestConfirmation(NumberConfirmation.A2P)
        filing.confirm()
        advanceUntilIdle()
        filing.loadVerify()
        advanceUntilIdle()
        filing.setVerify(false)
        advanceUntilIdle()
        assertTrue("no switch while the filing may run", carrier.calls.none { it.startsWith("setVerify") })
        assertTrue(filing.now.isArmed(NumberWriteTarget.SipTrunk))

        carrier.setVerifyResult = ApiResult.HttpFailure(502, "carrier down")
        val switched = viewModel()
        switched.setVerify(true)
        advanceUntilIdle()
        switched.requestConfirmation(NumberConfirmation.A2P)
        assertNull(switched.now.confirmation)
    }
}
