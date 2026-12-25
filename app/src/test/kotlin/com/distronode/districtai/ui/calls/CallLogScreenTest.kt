// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.calls

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.core.data.PagedLoadException
import com.distronode.districtai.core.designsystem.TOP_BAR_BACK_DESCRIPTION
import com.distronode.districtai.core.model.CallSummary
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.R
import com.distronode.districtai.str
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import com.distronode.districtai.ui.ThemeFlip
import com.distronode.districtai.core.designsystem.DistrictTheme
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import com.distronode.districtai.core.network.testing.testCall

/**
 * How the call log renders Paging's load states.
 *
 * ⛔ THE DISTINCTION UNDER TEST: a REFRESH failure owns the whole screen, an APPEND failure owns only
 * a footer. Conflating them replaces a populated, scrolled list with a full-screen error because one
 * extra page failed — which is both jarring and destroys the user's position. And the empty state
 * must only be reachable once refresh has SUCCEEDED, so "we could not load your calls" can never be
 * drawn as "you have no calls".
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class CallLogScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun states(
        refresh: LoadState = LoadState.NotLoading(endOfPaginationReached = true),
        append: LoadState = LoadState.NotLoading(endOfPaginationReached = true),
    ) = LoadStates(
        refresh = refresh,
        prepend = LoadState.NotLoading(endOfPaginationReached = true),
        append = append,
    )

    private fun render(
        items: List<CallSummary>,
        loadStates: LoadStates = states(),
        onOpenCall: (String) -> Unit = {},
        onSignIn: () -> Unit = {},
    ) {
        composeRule.setContent {
            DistrictTheme {
                Log(items, loadStates, onOpenCall, onSignIn)
            }
        }
    }

    @Composable
    private fun Log(
        items: List<CallSummary>,
        loadStates: LoadStates,
        onOpenCall: (String) -> Unit,
        onSignIn: () -> Unit,
    ) {
        val paging = flowOf(
            PagingData.from(items, sourceLoadStates = loadStates),
        ).collectAsLazyPagingItems()

        CallLogScreen(calls = paging, onOpenCall = onOpenCall, onSignIn = onSignIn, onBack = {})
    }

    private fun degraded() = PagedLoadException(
        ApiResult.RegionsDegraded("A region is unreachable. Your account has not changed.", listOf("eu")),
    )

    @Test
    fun `renders rows`() {
        // ⚠️ Distinct names on purpose: two rows sharing one caller name make onNodeWithText
        // ambiguous and the assertion fails with "found 2 nodes" rather than telling you anything
        // about the screen.
        render(
            listOf(
                testCall(id = "c1").copy(number = "Ada Lovelace"),
                testCall(id = "c2").copy(number = "Bob Barker"),
            ),
        )

        composeRule.onNodeWithTag(CALL_LOG_ROOT_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithText("Ada Lovelace").assertIsDisplayed()
        composeRule.onNodeWithText("Bob Barker").assertIsDisplayed()
    }

    @Test
    fun `shows the empty state only after refresh succeeded`() {
        // ⚠️ Reachable only from NotLoading, which is what makes "no calls yet" honest here.
        render(emptyList())

        composeRule.onNodeWithTag(CALL_LOG_EMPTY_DESCRIPTION).assertIsDisplayed()
        // Named as the other lists' empty states are (visual QA AC11).
        composeRule.onNodeWithText(str(R.string.call_log_empty_title)).assertIsDisplayed()
    }

    @Test
    fun `shows a labelled spinner while refreshing`() {
        render(emptyList(), states(refresh = LoadState.Loading))

        composeRule.onNodeWithTag(CALL_LOG_LOADING_DESCRIPTION).assertIsDisplayed()
        // ⛔ NOT the empty state. An in-flight load is not an absence of calls.
        composeRule.onNodeWithTag(CALL_LOG_EMPTY_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a refresh failure is a full-screen failure, never the empty state`() {
        // ⛔ THE INCIDENT SHAPE. Rendering this as "no calls yet" is indistinguishable from data
        // loss to the person holding the phone.
        render(emptyList(), states(refresh = LoadState.Error(degraded())))

        composeRule.onNodeWithTag(CALL_LOG_FAILURE_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_EMPTY_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.overview_degraded_regions, "eu")).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.overview_retry)).assertIsDisplayed()
    }

    @Test
    fun `a refresh failure offers sign-in rather than retry when the session is gone`() {
        // Retrying a dead session just fails again; the only way forward is signing in.
        render(
            emptyList(),
            states(refresh = LoadState.Error(PagedLoadException(ApiResult.Unauthorized(reason = null)))),
        )

        composeRule.onNodeWithText(str(R.string.overview_sign_in_again)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.overview_retry)).assertDoesNotExist()
    }

    @Test
    fun `a refresh failure offers no retry for contract drift`() {
        // ⛔ Retrying cannot fix a response shape this build cannot parse, so a button would be a
        // button that can only fail.
        render(
            emptyList(),
            states(
                refresh = LoadState.Error(
                    PagedLoadException(ApiResult.DecodeFailure(RuntimeException("nope"), "{}")),
                ),
            ),
        )

        composeRule.onNodeWithTag(CALL_LOG_FAILURE_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.overview_retry)).assertDoesNotExist()
        composeRule.onNodeWithText(str(R.string.overview_sign_in_again)).assertDoesNotExist()
    }

    @Test
    fun `a re-read in flight keeps the rows`() {
        render(listOf(testCall(id = "c1")), states(refresh = LoadState.Loading))

        composeRule.onNodeWithText("Ada").assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_LOADING_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a failed re-read keeps the rows and says so above them`() {
        render(listOf(testCall(id = "c1")), states(refresh = LoadState.Error(degraded())))

        composeRule.onNodeWithText("Ada").assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_REREAD_FAILURE_DESCRIPTION).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.overview_retry)).assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_FAILURE_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an append failure keeps the rows and reports only in the footer`() {
        // ⛔ THE OTHER HALF. One failed extra page must not destroy a list the user has scrolled.
        render(
            listOf(
                testCall(id = "c1").copy(number = "Ada Lovelace"),
                testCall(id = "c2").copy(number = "Bob Barker"),
            ),
            states(append = LoadState.Error(degraded())),
        )

        composeRule.onNodeWithText("Ada Lovelace").assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_APPEND_FAILURE_DESCRIPTION).assertIsDisplayed()
        // Emphatically NOT the full-screen treatment.
        composeRule.onNodeWithTag(CALL_LOG_FAILURE_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an append in flight shows a footer spinner and keeps the rows`() {
        render(listOf(testCall(id = "c1")), states(append = LoadState.Loading))

        composeRule.onNodeWithText("Ada").assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_APPENDING_DESCRIPTION).assertIsDisplayed()
    }

    @Test
    fun `renders a placeholder rather than the literal Unknown`() {
        render(listOf(testCall(id = "c1").copy(number = "Unknown")))

        composeRule.onNodeWithText(str(R.string.overview_no_caller_id)).assertIsDisplayed()
        composeRule.onNodeWithText("Unknown").assertDoesNotExist()
    }

    @Test
    fun `renders the placeholder for a caller without a number`() {
        val texts = listOf("Inbound SIP Caller", "Outbound Campaign Caller", "anonymous", " Blocked ")
        render(texts.map { testCall(id = it).copy(number = it, from = it, callerName = "Unknown") })

        composeRule.onAllNodesWithText(str(R.string.overview_no_caller_id)).assertCountEquals(texts.size)
        texts.forEach { composeRule.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test
    fun `a contact named like a caller without a number still shows`() {
        render(listOf(testCall(id = "c1").copy(number = "Inbound SIP Caller", callerName = "Inbound SIP Caller")))

        composeRule.onNodeWithText("Inbound SIP Caller").assertIsDisplayed()
    }

    @Test
    fun `a contact named like a withheld number still shows`() {
        render(listOf(testCall(id = "c1").copy(number = "Private", callerName = "Private")))

        composeRule.onNodeWithText("Private").assertIsDisplayed()
    }

    @Test
    fun `flags a live call and shows a stale one by its display status`() {
        // The server has already downgraded a stale in-progress call, so a day-old row cannot read
        // as Live here.
        render(
            listOf(
                testCall(id = "live", status = "in-progress"),
                testCall(id = "stale", status = "no-answer"),
            ),
        )

        composeRule.onNodeWithText(str(R.string.overview_status_live)).assertIsDisplayed()
        composeRule.onNodeWithText("No answer").assertIsDisplayed()
    }

    @Test
    fun `a failed transfer is flagged on its row, and a completed one is marked transferred`() {
        // A transfer that failed means the caller never reached the human they were handed to,
        // which is the single most actionable thing in the log, so it must be on the row itself.
        render(
            listOf(
                testCall(id = "handed").copy(number = "Ada Lovelace", transferStatus = "success"),
                testCall(id = "dropped").copy(number = "Bob Barker", transferStatus = "failed"),
            ),
        )

        composeRule.onNodeWithText(str(R.string.overview_badge_transferred)).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.overview_badge_transfer_failed)).assertIsDisplayed()
    }

    @Test
    fun `an outbound call says so, and an inbound one says inbound`() {
        render(
            listOf(
                testCall(id = "out").copy(number = "Ada Lovelace", direction = "outbound"),
                testCall(id = "in").copy(number = "Bob Barker"),
            ),
        )

        composeRule.onNodeWithText(str(R.string.overview_direction_outbound), substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.overview_direction_inbound), substring = true).assertIsDisplayed()
    }

    @Test
    fun `a ringing call is flagged live like one in progress`() {
        render(listOf(testCall(id = "ringing", status = "ringing")))

        composeRule.onNodeWithText(str(R.string.overview_status_live)).assertIsDisplayed()
    }

    @Test
    fun `a call that never connected, or has no measured length, shows no duration`() {
        // ⚠️ The server formats a duration string even for a zero-second call; "0s" on a missed
        // call would read as a call that connected and hung up at once.
        render(
            listOf(
                testCall(id = "missed").copy(number = "Ada Lovelace", durationRaw = 0),
                testCall(id = "unmeasured").copy(number = "Bob Barker", durationRaw = null),
            ),
        )

        composeRule.onAllNodesWithText("1m 5s", substring = true).assertCountEquals(0)
        composeRule.onNodeWithText("Ada Lovelace").assertIsDisplayed()
    }

    @Test
    fun `a theme change redraws the rows and each still opens its own call`() {
        val opened = mutableListOf<String>()
        val theme = ThemeFlip(composeRule)
        val rows = listOf(
            testCall(id = "c1").copy(number = "Ada Lovelace"),
            testCall(id = "c2").copy(number = "Bob Barker"),
        )
        // ⚠️ One flow for the whole test, so the redraw reads the same paged list rather than a new one.
        val flow = flowOf(PagingData.from(rows, sourceLoadStates = states()))
        theme.setContent {
            CallLogScreen(
                calls = flow.collectAsLazyPagingItems(),
                onOpenCall = { opened += it },
                onSignIn = {},
                onBack = {},
            )
        }

        theme.flip()

        composeRule.onNodeWithText("Bob Barker").performClick()
        assertEquals(listOf("c2"), opened)
    }

    @Test
    fun `the log's back action reaches the host`() {
        var backs = 0
        composeRule.setContent {
            DistrictTheme {
                val paging = flowOf(PagingData.from(emptyList<CallSummary>(), sourceLoadStates = states()))
                    .collectAsLazyPagingItems()
                CallLogScreen(calls = paging, onOpenCall = {}, onSignIn = {}, onBack = { backs += 1 })
            }
        }

        composeRule.onNodeWithTag(TOP_BAR_BACK_DESCRIPTION).performClick()
        assertEquals(1, backs)
    }

    @Test
    fun `rows reach the handler the host holds now, not the first one`() {
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        var onOpen by mutableStateOf<(String) -> Unit>({ first += it })
        var onSignIn by mutableStateOf({ first += "sign-in" })
        val flow = flowOf(PagingData.from(listOf(testCall(id = "c1").copy(number = "Ada Lovelace")), states()))
        composeRule.setContent {
            DistrictTheme {
                CallLogScreen(
                    calls = flow.collectAsLazyPagingItems(),
                    onOpenCall = onOpen,
                    onSignIn = onSignIn,
                    onBack = {},
                )
            }
        }

        onSignIn = { second += "sign-in" }
        composeRule.waitForIdle()
        onOpen = { second += it }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Ada Lovelace").performClick()

        assertEquals(emptyList<String>(), first)
        assertEquals(listOf("c1"), second)
    }
}
