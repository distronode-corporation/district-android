// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.marketplace

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.R
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.model.ListedNumber
import com.distronode.districtai.core.model.WorkspaceRole
import com.distronode.districtai.ui.FailureText
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import com.distronode.districtai.ui.UiText
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The owned list after a number is released from it. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class NumberReleaseRereadTest {

    @get:Rule
    val composeRule = createComposeRule()

    private var reads = 0
    private val state = mutableStateOf(NumberProvisioningUiState())

    // ⛔ A release without a clear answer may have gone through, and only the list can tell.
    private val unclear = NumberWriteState.Failed(
        FailureText(UiText.Literal("no"), retryable = false),
        resubmitAllowed = false,
    )

    private fun showOwned() {
        composeRule.setContent {
            DistrictTheme {
                MarketplaceScreen(
                    state = MarketplaceUiState(
                        tab = MarketplaceTab.OWNED,
                        owned = OwnedState.Ready(listOf(ListedNumber(phoneNumber = "+1")))
                    ),
                    role = WorkspaceRole.AGENCY,
                    onSelectTab = {},
                    onUpdateForm = {},
                    onSearch = {},
                    onRetryOwned = { reads++ },
                    onOpenWeb = {},
                    onBack = {},
                    provisioning = ProvisioningUi(
                        state = state.value,
                        canProvision = true,
                        handlers = ProvisioningHandlers(),
                        onOpenNumber = {},
                        onCloseNumber = {},
                        onConfigure = {},
                        onConfirm = {},
                        onDismissConfirmation = {},
                    ),
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, reads)
    }

    @Test
    fun `a release that worked or may have worked reads the owned list again, once`() {
        showOwned()
        val refused = NumberWriteState.Failed(
            FailureText(UiText.Literal("no"), retryable = true),
            resubmitAllowed = true,
        )
        state.value = NumberProvisioningUiState(numberWrites = mapOf("+2" to refused))
        composeRule.waitForIdle()
        assertEquals("nothing was released", 0, reads)
        composeRule.onNodeWithTag(MARKETPLACE_OWNED_RELOAD_TAG).assertDoesNotExist()

        val released = NumberWriteState.Done(UiText.Resource(R.string.numbers_release_done), released = true)
        state.value = NumberProvisioningUiState(
            selected = ListedNumber(phoneNumber = "+1"),
            numberWrites = mapOf("+1" to released),
        )
        composeRule.waitForIdle()
        assertEquals(1, reads)
        composeRule.onNodeWithTag(NUMBER_RELEASE_TAG).assertIsNotEnabled()

        state.value = state.value.copy(selected = null)
        composeRule.waitForIdle()
        assertEquals(1, reads)
        composeRule.onNodeWithTag(MARKETPLACE_OWNED_RELOAD_TAG).assertDoesNotExist()

        state.value = state.value.copy(numberWrites = state.value.numberWrites + ("+2" to unclear))
        composeRule.waitForIdle()
        assertEquals(2, reads)
    }

    @Test
    fun `an unclear release can be looked up again as often as the person likes, and says what is reloaded`() {
        showOwned()
        state.value = NumberProvisioningUiState(numberWrites = mapOf("+1" to unclear))
        composeRule.waitForIdle()
        assertEquals("once by itself", 1, reads)

        val reload = composeRule.onNodeWithTag(MARKETPLACE_OWNED_RELOAD_TAG)
        reload.assertContentDescriptionEquals("Reload, My numbers")
        repeat(2) { reload.performClick() }
        composeRule.waitForIdle()
        assertEquals(3, reads)
    }
}
