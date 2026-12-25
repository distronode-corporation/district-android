// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.workflows

import com.distronode.districtai.core.network.ApiResult

private const val HTTP_CLIENT_ERROR = 400
private const val HTTP_REQUEST_TIMEOUT = 408
private const val HTTP_SERVER_ERROR = 500

/**
 * Which answer to a read may still be shown.
 *
 * ⛔ ONLY THE NEWEST READ LANDS. Two reads of one thing can answer in either order, and the older
 * answer is from before whatever made the newer read necessary.
 *
 * ⛔ AND A WRITE WHOSE ANSWER WAS LOST LEAVES THE READ RIGHT AFTER IT UNPROVEN: the service may
 * still be making the change, so that read (the "check") can be the state from before it. What it
 * returns is shown, and the failure stays beside it until a later read lands.
 */
internal class ReadOrder {
    private var issued = 0
    private var answered = 0
    private var check: Int? = null

    /** A lost answer is not settled by a later read yet. */
    val isOpen: Boolean get() = check != null

    val isReading: Boolean get() = issued > answered

    /**
     * Starts a read.
     *
     * ⚠️ ONE THAT REPLACES A CHECK STILL ON ITS WAY TAKES ITS PLACE: it starts as soon after the
     * lost answer and proves no more than that one would have.
     */
    fun begin(): Int {
        if (check == issued && isReading) check = issued + 1
        issued += 1
        return issued
    }

    /** Whether the answer to [read] may be shown. */
    fun accept(read: Int): Boolean {
        if (read != issued || !isReading) return false
        answered = read
        return true
    }

    /**
     * The service answered a write with the state itself, so a read already on its way, which may
     * be from before that write, lands no more.
     */
    fun dropReads() {
        answered = issued
    }

    /** A write's answer was lost: the next read is the check. */
    fun answerLost() {
        check = issued + 1
    }

    /** The person moved on: dismissed the failure, or changed the thing again. */
    fun settle() {
        check = null
    }

    /**
     * [read] answered: whether it came after the check, and so settled what the lost answer left
     * open.
     */
    fun settledBy(read: Int): Boolean {
        val settled = check?.let { read > it } ?: false
        if (settled) check = null
        return settled
    }
}

/**
 * Whether a change answered with this may have been made all the same: lost in transport,
 * unreadable, or failed on the service's side. Any other answer is a refusal.
 */
internal val ApiResult.Failure.leavesTheChangeOpen: Boolean
    get() = when (this) {
        is ApiResult.NetworkFailure, is ApiResult.DecodeFailure, is ApiResult.RegionsDegraded -> true
        is ApiResult.HttpFailure ->
            status >= HTTP_SERVER_ERROR || status < HTTP_CLIENT_ERROR || status == HTTP_REQUEST_TIMEOUT
        is ApiResult.Unauthorized, is ApiResult.Forbidden, is ApiResult.NotFound, is ApiResult.RateLimited -> false
    }
