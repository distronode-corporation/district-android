// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.calls

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.core.data.PagedLoadException
import com.distronode.districtai.core.designsystem.DistrictTheme
import com.distronode.districtai.core.model.CallSummary
import com.distronode.districtai.core.network.ApiResult
import com.distronode.districtai.R
import com.distronode.districtai.str
import com.distronode.districtai.ui.MainLooperDrain
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import com.distronode.districtai.core.network.testing.testCall

/**
 * The call log fed by a real `Pager`, for what a static `PagingData` cannot produce: slots counted
 * ahead of the loaded rows, and a log that is read again.
 *
 * ⚠️ The production source disables placeholders (the feed has no total), but the screen takes any
 * paged list, and a slot with no item yet must neither crash it nor draw a blank row.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class CallLogScreenPagingTest {

    private val composeRule = createComposeRule()

    /** ⚠️ The drain is OUTER, so it runs after the activity has closed; see [MainLooperDrain]. */
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(MainLooperDrain()).around(composeRule)

    /** One page of [rows], with [placeholdersAfter] empty slots counted after it. */
    private class CountedAheadSource(
        private val rows: List<CallSummary>,
        private val placeholdersAfter: Int,
    ) : PagingSource<Int, CallSummary>() {
        override fun getRefreshKey(state: PagingState<Int, CallSummary>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, CallSummary> =
            LoadResult.Page(
                data = rows,
                prevKey = null,
                nextKey = null,
                itemsBefore = 0,
                itemsAfter = placeholdersAfter,
            )
    }

    @Test
    fun `placeholder slots draw nothing, and the loaded row still does`() {
        val flow = Pager(
            config = PagingConfig(pageSize = PAGE_SIZE, enablePlaceholders = true),
            pagingSourceFactory = { CountedAheadSource(listOf(testCall(id = "c1")), placeholdersAfter = 3) },
        ).flow
        composeRule.setContent {
            DistrictTheme {
                CallLogScreen(
                    calls = flow.collectAsLazyPagingItems(),
                    onOpenCall = {},
                    onSignIn = {},
                    onBack = {},
                )
            }
        }

        composeRule.onNodeWithText("Ada").assertIsDisplayed()
        composeRule.onNodeWithText(str(R.string.overview_no_caller_id)).assertDoesNotExist()
        composeRule.onNodeWithTag(CALL_LOG_EMPTY_DESCRIPTION, useUnmergedTree = true).assertDoesNotExist()
    }

    /** What the log answers next; null is a failed read. */
    private var answer: List<CallSummary>? = emptyList()
    private var reads = 0

    private inner class AnswerSource : PagingSource<Int, CallSummary>() {
        override fun getRefreshKey(state: PagingState<Int, CallSummary>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, CallSummary> {
            reads += 1
            return answer?.let { LoadResult.Page(data = it, prevKey = null, nextKey = null) }
                ?: LoadResult.Error(PagedLoadException(ApiResult.HttpFailure(503, "Not now.")))
        }
    }

    private fun renderAnswers() {
        val flow = Pager(PagingConfig(pageSize = PAGE_SIZE)) { AnswerSource() }.flow
        composeRule.setContent {
            DistrictTheme {
                CallLogScreen(
                    calls = flow.collectAsLazyPagingItems(),
                    onOpenCall = {},
                    onSignIn = {},
                    onBack = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun pullDown() {
        composeRule.onNodeWithTag(CALL_LOG_PULL_TAG).performTouchInput { swipeDown() }
        composeRule.waitForIdle()
    }

    private fun named(name: String) = testCall(id = name).copy(number = name)

    @Test
    fun `pulling down reads the log again and shows the new call at the top`() {
        // ⚠️ MORE ROWS THAN FIT, or a call hidden above the first row would still be on screen.
        val earlier = (1..EARLIER_CALLS).map { named("Earlier $it") }
        answer = earlier
        renderAnswers()
        val before = reads

        answer = listOf(named("Just now")) + earlier
        pullDown()

        assertEquals(before + 1, reads)
        composeRule.onNodeWithText("Just now").assertIsDisplayed()
    }

    @Test
    fun `pulling down an empty log reads it again`() {
        renderAnswers()
        composeRule.onNodeWithTag(CALL_LOG_EMPTY_DESCRIPTION, useUnmergedTree = true).assertIsDisplayed()
        val before = reads

        answer = listOf(named("First"))
        pullDown()

        assertEquals(before + 1, reads)
        composeRule.onNodeWithText("First").assertIsDisplayed()
    }

    @Test
    fun `a failed pull keeps the rows, and trying again reads the log`() {
        answer = listOf(named("Earlier"))
        renderAnswers()

        answer = null
        pullDown()
        composeRule.onNodeWithText("Earlier").assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_REREAD_FAILURE_DESCRIPTION).assertIsDisplayed()

        answer = listOf(named("Just now"), named("Earlier"))
        composeRule.onNodeWithText(str(R.string.overview_retry)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Just now").assertIsDisplayed()
        composeRule.onNodeWithTag(CALL_LOG_REREAD_FAILURE_DESCRIPTION).assertDoesNotExist()
    }

    private companion object {
        const val EARLIER_CALLS = 40
        const val PAGE_SIZE = 10
    }
}
