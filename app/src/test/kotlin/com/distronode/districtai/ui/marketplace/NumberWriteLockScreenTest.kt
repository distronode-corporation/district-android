// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.marketplace

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.R
import com.distronode.districtai.core.model.ListedNumber
import com.distronode.districtai.core.model.NumberRegistration
import com.distronode.districtai.core.model.RegistrationDocument
import com.distronode.districtai.core.model.SipTrunk
import com.distronode.districtai.str
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** What a running, lost or finished write holds back on the number screens, control by control. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class NumberWriteLockScreenTest : NumberScreenHarness() {

    @Test
    fun `what was lost on the carrier tab is locked beside its own reload, or without one`() {
        val lost = NumberWriteState.Failed(failure, resubmitAllowed = false)
        render(
            NumberProvisioningUiState(
                verify = SectionState.Ready(VerifyService(enabled = false)),
                sip = SectionState.Ready(emptyList()),
                a2pDraft = A2PDraft(businessName = "A", campaignDescription = "d", sampleOne = "1", sampleTwo = "2"),
                tollFreeDraft = TollFreeDraft(phoneNumber = "+1", businessName = "A", optInImageUrl = "u"),
            ).with(NumberWriteTarget.Verify, lost).with(NumberWriteTarget.SipTrunk, lost)
                .with(NumberWriteTarget.A2P, lost).with(NumberWriteTarget.tollFree("+1"), lost),
            MarketplaceTab.CARRIER,
        )
        listOf(VERIFY_TOGGLE_TAG, SIP_CREATE_TAG, A2P_SUBMIT_TAG, TFV_SUBMIT_TAG).forEach {
            composeRule.onNodeWithTag(it).performScrollTo().assertIsNotEnabled()
        }
        tap(numberReloadTag(NumberWriteTarget.Verify))
        tap(numberReloadTag(NumberWriteTarget.SipTrunk))
        assertEquals(listOf<Any>("retryVerify", "retrySip"), asked)
        composeRule.onNodeWithTag(numberReloadTag(NumberWriteTarget.A2P)).assertDoesNotExist()
    }

    @Test
    fun `a lost A2P filing locks the passcode switch, and says why without a reload`() {
        render(
            NumberProvisioningUiState(
                verify = SectionState.Ready(VerifyService(enabled = true)),
                sip = SectionState.Ready(emptyList()),
            ).with(NumberWriteTarget.A2P, NumberWriteState.Failed(failure, resubmitAllowed = false)),
            MarketplaceTab.CARRIER,
        )
        composeRule.onNodeWithTag(VERIFY_TOGGLE_TAG).performScrollTo().assertIsNotEnabled()
        composeRule.onAllNodesWithText(str(R.string.numbers_write_unrepeatable)).assertCountEquals(2)
        composeRule.onNodeWithTag(numberReloadTag(NumberWriteTarget.Verify)).assertDoesNotExist()
    }

    @Test
    fun `a filing whose answer was lost is locked, another draft is not`() {
        val drafts = listOf("BU1", "BU2").map { NumberRegistration(id = it, status = "draft") }
        render(
            NumberProvisioningUiState(
                registrations = SectionState.Ready(Registrations(drafts, emptyList(), emptyList())),
            ).with(
                NumberWriteTarget.Registration("BU1"),
                NumberWriteState.Failed(failure, resubmitAllowed = false),
            ),
            MarketplaceTab.REGISTRATIONS,
        )
        composeRule.onNodeWithTag(registrationSubmitTag("BU1")).performScrollTo().assertIsNotEnabled()
        tap(numberReloadTag(NumberWriteTarget.Registration("BU1")))
        tap(registrationSubmitTag("BU2"))
        assertEquals(2, asked.size)
        assertEquals("retryRegistrations", asked.first())
        assertEquals("BU2", (asked.last() as NumberConfirmation.SubmitRegistration).bundleId)
    }

    @Test
    fun `an invalid number's result stands only under that number`() {
        val invalid = NumberProvisioningUiState(
            lookupNumber = "+14165550142",
            lookupResult = LookupSummary(valid = false, lines = emptyList()),
            lookedUp = NumberWriteTarget.lookup("+14165550143"),
        )
        var shown by mutableStateOf(invalid)
        render({ shown }, MarketplaceTab.CARRIER)
        composeRule.onNodeWithTag(LOOKUP_RESULT_TAG).assertDoesNotExist()

        shown = invalid.copy(lookupNumber = "+1 416 555 0143")
        composeRule.onNodeWithTag(LOOKUP_RESULT_TAG).performScrollTo().assertIsDisplayed()

        // A valid one names its number itself.
        shown = invalid.copy(lookupResult = LookupSummary(valid = true, lines = listOf("+14165550143")))
        composeRule.onNodeWithTag(LOOKUP_RESULT_TAG).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a disarmed number write disables its actions`() {
        render(
            NumberProvisioningUiState(
                selected = ListedNumber(phoneNumber = "+1"),
                numberWrites = mapOf("+1" to NumberWriteState.Running)
            ),
            MarketplaceTab.OWNED,
        )
        composeRule.onNodeWithTag(NUMBER_RELEASE_TAG).assertIsNotEnabled()
        composeRule.onNodeWithTag(NUMBER_CONFIGURE_TAG).assertIsNotEnabled()
    }

    @Test
    fun `ready forms stay disarmed while their write is not, and every SIP field edits the draft`() {
        val lost = NumberWriteState.Failed(failure, resubmitAllowed = false)
        render(
            NumberProvisioningUiState(
                sip = SectionState.Ready(listOf(SipTrunk(id = "T1", domain = "acme", domainSid = "SD1"))),
                sipDraft = SipTrunkDraft(name = "PBX", domain = "acme", ipAddresses = "1.2.3.4"),
                lookupNumber = "+1",
                lookupWrite = NumberWriteState.Running,
                a2pDraft = A2PDraft(businessName = "A", campaignDescription = "d", sampleOne = "1", sampleTwo = "2"),
                tollFreeDraft = TollFreeDraft(phoneNumber = "+1", businessName = "A", optInImageUrl = "u"),
            ).with(NumberWriteTarget.SipTrunk, lost).with(NumberWriteTarget.A2P, lost)
                .with(NumberWriteTarget.tollFree("+1"), lost),
            MarketplaceTab.CARRIER,
        )
        listOf(SIP_CREATE_TAG, LOOKUP_TAG, A2P_SUBMIT_TAG, TFV_SUBMIT_TAG).forEach {
            composeRule.onNodeWithTag(it).performScrollTo().assertIsNotEnabled()
        }
        composeRule.onNodeWithText(str(R.string.numbers_sip_unprovisioned)).assertDoesNotExist()
        composeRule.onNodeWithTag(
            numberFieldTag(R.string.numbers_sip_domain_label)
        ).performScrollTo().performTextInput("x")
        composeRule.onNodeWithTag(numberFieldTag(R.string.numbers_sip_ip_label)).performScrollTo().performTextInput("y")
        assertTrue(asked.any { it is SipTrunkDraft && it.domain == "xacme" })
        assertTrue(asked.any { it is SipTrunkDraft && it.ipAddresses == "y1.2.3.4" })
    }

    @Test
    fun `a trunk with only its address list recorded is provisioned, and a running write freezes the SIP form`() {
        render(
            NumberProvisioningUiState(
                sip = SectionState.Ready(listOf(SipTrunk(id = "T1", domain = "acme", ipAclSid = "AL1"))),
                carrierWrite = NumberWriteState.Running,
            ),
            MarketplaceTab.CARRIER,
        )
        composeRule.onNodeWithText(str(R.string.numbers_sip_unprovisioned)).assertDoesNotExist()
        composeRule.onNodeWithTag(SIP_CREATE_TAG).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `a running filing write disarms the draft's controls`() {
        val draft = NumberRegistration(
            id = "BU1",
            status = "draft",
            documents = listOf(RegistrationDocument(id = "D1"))
        )
        render(
            NumberProvisioningUiState(
                registrations = SectionState.Ready(Registrations(listOf(draft), emptyList(), emptyList())),
                registrationWrite = NumberWriteState.Running,
            ),
            MarketplaceTab.REGISTRATIONS,
        )
        composeRule.onNodeWithTag(documentRemoveTag("D1")).assertDoesNotExist()
        composeRule.onNodeWithTag(registrationSubmitTag("BU1")).performScrollTo().assertIsNotEnabled()
    }
}
