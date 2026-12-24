// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.marketplace

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.str
import com.distronode.districtai.ui.FailureText
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import com.distronode.districtai.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The Carrier tab's forms while the state they show moves, as it does under the ViewModel. ⚠️ EVERY
 * FIELD COPIES THE CURRENT DRAFT: one that held the draft it was first drawn with would silently drop
 * what was typed in the others since.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class CarrierFormsLiveTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var state by mutableStateOf(
        NumberProvisioningUiState(
            verify = SectionState.Ready(VerifyService(enabled = false)),
            sip = SectionState.Ready(emptyList()),
        ),
    )
    private val asked = mutableListOf<Any>()

    private val handlers = ProvisioningHandlers(
        onSetVerify = { asked += it },
        onSipDraft = { state = state.copy(sipDraft = it) },
        onCreateSip = { asked += "createSip" },
        onA2PDraft = { state = state.copy(a2pDraft = it) },
        onTollFreeDraft = { state = state.copy(tollFreeDraft = it) },
    )

    private fun render() = composeRule.setContent {
        DistrictTheme {
            MarketplaceScreen(
                state = MarketplaceUiState(tab = MarketplaceTab.CARRIER),
                role = WorkspaceRole.AGENCY,
                onSelectTab = {},
                onUpdateForm = {},
                onSearch = {},
                onRetryOwned = {},
                onOpenWeb = {},
                onBack = {},
                provisioning = ProvisioningUi(
                    state = state,
                    canProvision = true,
                    handlers = handlers,
                    onOpenNumber = {},
                    onCloseNumber = {},
                    onConfigure = {},
                    onConfirm = {},
                    onDismissConfirmation = {},
                ),
            )
        }
    }

    private fun node(tag: String) = composeRule.onNodeWithTag(tag).performScrollTo()

    private fun type(label: Int, text: String) = node(numberFieldTag(label)).performTextInput(text)

    @Test
    fun `a trunk typed field by field keeps every field, and is offered once all are filled`() {
        render()

        type(R.string.numbers_sip_ip_label, "192.0.2.10")
        type(R.string.numbers_sip_name_label, "Office")
        node(SIP_CREATE_TAG).assertIsNotEnabled()
        type(R.string.numbers_sip_domain_label, "office")

        assertEquals(SipTrunkDraft(name = "Office", domain = "office", ipAddresses = "192.0.2.10"), state.sipDraft)
        node(SIP_CREATE_TAG).assertIsEnabled().performClick()
        assertEquals(listOf<Any>("createSip"), asked)
    }

    @Test
    fun `a refused trunk leaves what was typed, open for a correction`() {
        state = state.copy(sipDraft = SipTrunkDraft(name = "Office", domain = "taken", ipAddresses = "192.0.2.10"))
        render()

        state = state.copy(carrierWrite = NumberWriteState.Running)
        node(numberFieldTag(R.string.numbers_sip_domain_label)).assertIsNotEnabled()
        node(SIP_CREATE_TAG).assertIsNotEnabled()

        val refusal = FailureText(UiText.Literal("That domain is taken."))
        state = state.copy(carrierWrite = NumberWriteState.Failed(refusal, resubmitAllowed = true))
        node(numberFieldTag(R.string.numbers_sip_domain_label)).assertIsEnabled().assertTextContains("taken")
        type(R.string.numbers_sip_domain_label, "not-")

        assertEquals(SipTrunkDraft("Office", "not-taken", "192.0.2.10"), state.sipDraft)
        node(SIP_CREATE_TAG).assertIsEnabled()
    }

    @Test
    fun `a choice made after typing keeps the text on both registration forms`() {
        state = state.copy(
            a2pDraft = A2PDraft(businessName = "Acme"),
            tollFreeDraft = TollFreeDraft(phoneNumber = "+18005550142"),
        )
        render()
        state = state.copy(
            a2pDraft = state.a2pDraft.copy(campaignDescription = "Reminders"),
            tollFreeDraft = state.tollFreeDraft.copy(businessName = "Acme"),
        )
        composeRule.waitForIdle()

        // ⚠️ THE CHOICES SCROLL SIDEWAYS, so a later one can sit off-screen: clicked by its action.
        composeRule.onNodeWithTag(choiceTag("MARKETING")).performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag(choiceTag("Notifications")).performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(
            A2PDraft(businessName = "Acme", campaignDescription = "Reminders", campaignType = "MARKETING"),
            state.a2pDraft,
        )
        assertEquals(
            TollFreeDraft(phoneNumber = "+18005550142", businessName = "Acme", useCase = "Notifications"),
            state.tollFreeDraft,
        )
    }

    @Test
    fun `the sender's button asks for the opposite of what the last read said`() {
        render()
        node(VERIFY_TOGGLE_TAG).assertTextContains(str(R.string.numbers_verify_enable_action)).performClick()

        state = state.copy(verify = SectionState.Ready(VerifyService(enabled = true)))
        node(VERIFY_TOGGLE_TAG).assertTextContains(str(R.string.numbers_verify_disable_action)).performClick()

        assertEquals(listOf<Any>(true, false), asked)
    }
}
