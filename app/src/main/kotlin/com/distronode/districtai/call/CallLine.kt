// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

/**
 * The one telephone call this device may be on, whichever way it goes.
 *
 * ⛔ INBOUND AND OUTBOUND CALLS HAVE DIFFERENT OWNERS, AND EACH ONLY KNEW ABOUT ITS OWN.
 * [IncomingCallController] checked its own state and `DialerViewModel` its own, so a ring during an
 * outbound call was taken: Telecom ended the live connection to make room for it, and an answer put
 * the same microphone in two rooms. Both take this before they touch anything, and whoever comes
 * second is dropped.
 *
 * ⛔ NOT READ FROM `DistrictCallRegistry`, WHICH IS TELECOM'S VIEW. There is no connection there while
 * a dial is in flight, before the framework has built one, or on a device whose Telecom refused the
 * call, and in each of those the call is as real as any other.
 *
 * ⛔ WHOEVER TAKES IT FREES IT ON EVERY WAY OUT. A line left taken drops every later ring for the life
 * of the process. [free] by anyone but the holder does nothing, so a late teardown of one call can
 * never free the next one's.
 *
 * ⚠️ MAIN THREAD ONLY, like both of its users, so it carries no lock.
 */
class CallLine {

    private var holder: Any? = null

    /** Take the line for [caller]'s call. False when someone else is on it. */
    fun take(caller: Any): Boolean {
        if (holder != null && holder !== caller) return false
        holder = caller
        return true
    }

    /** [caller]'s call is over. ⚠️ Idempotent, and nothing at all when [caller] does not hold it. */
    fun free(caller: Any) {
        if (holder === caller) holder = null
    }
}
