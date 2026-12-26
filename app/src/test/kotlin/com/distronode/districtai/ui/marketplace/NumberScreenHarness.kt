// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.marketplace

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.model.ListedNumber
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.ui.FailureText
import com.distronode.districtai.ui.UiText
import org.junit.Rule

/** The marketplace drawn with a given number state, and what was asked of it. */
open class NumberScreenHarness {

    @get:Rule
    val composeRule = createComposeRule()

    protected val asked = mutableListOf<Any>()
    protected val failure = FailureText(UiText.Literal("Could not read it."))

    protected val handlers = ProvisioningHandlers(
        onRetryCarrier = { asked += "retryCarrier" },
        onRetryVerify = { asked += "retryVerify" },
        onRetrySip = { asked += "retrySip" },
        onSetVerify = { asked += "verify:$it" },
        onSipDraft = { asked += it },
        onCreateSip = { asked += "createSip" },
        onLookupNumber = { asked += "lookup:$it" },
        onRequestConfirmation = { asked += it },
        onA2PDraft = { asked += it },
        onTollFreeDraft = { asked += it },
        onRegistrationDraft = { asked += it },
        onCheckRequirements = { asked += "requirements" },
        onStartRegistration = { asked += "start" },
        onRetryRegistrations = { asked += "retryRegistrations" },
        onRemoveDocument = { bundle, document -> asked += "remove:$bundle:$document" },
    )

    protected fun render(
        state: NumberProvisioningUiState,
        tab: MarketplaceTab,
        canProvision: Boolean = true,
    ) = render({ state }, tab, canProvision)

    /** [state] is read as the screen is drawn, so a change of it is too. */
    protected fun render(
        state: () -> NumberProvisioningUiState,
        tab: MarketplaceTab,
        canProvision: Boolean = true,
    ) {
        composeRule.setContent {
            DistrictTheme {
                MarketplaceScreen(
                    state = MarketplaceUiState(
                        tab = tab,
                        owned = OwnedState.Ready(listOf(ListedNumber(phoneNumber = "+14165550142")))
                    ),
                    role = if (canProvision) WorkspaceRole.AGENCY else WorkspaceRole.VIEWER,
                    onSelectTab = { asked += it },
                    onUpdateForm = {},
                    onSearch = {},
                    onRetryOwned = {},
                    onOpenWeb = {},
                    onBack = {},
                    provisioning = ProvisioningUi(
                        state = state(),
                        canProvision = canProvision,
                        handlers = handlers,
                        onOpenNumber = { asked += "open:${it.phoneNumber}" },
                        onCloseNumber = { asked += "close" },
                        onConfigure = { asked += "configure:$it" },
                        onConfirm = { asked += "confirm" },
                        onDismissConfirmation = { asked += "dismiss" },
                    ),
                )
            }
        }
    }

    protected fun tap(tag: String) = composeRule.onNodeWithTag(tag).performScrollTo().performClick()

    protected fun shows(text: String) = composeRule.onNodeWithText(text).performScrollTo().assertIsDisplayed()
}
