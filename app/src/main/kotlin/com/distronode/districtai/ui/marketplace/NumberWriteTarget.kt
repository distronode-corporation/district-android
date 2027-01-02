// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.marketplace

// What a once-only write whose answer was lost holds back, and what lets it go again.
//
// ⛔ THE HOLD IS ON THE ONE THING THE WRITE WAS ABOUT, NOT ON ITS WHOLE FAMILY. A passcode switch that
// may have gone through says nothing about a SIP trunk, nor one filing about the others, so those
// stay usable.
//
// ⛔ EXCEPT THE PASSCODE SENDER AND THE A2P FILING, WHICH HOLD EACH OTHER BACK ([isHeldBack]). The
// service keeps both in one record, so neither is changed while the other may still be at work.
//
// ⛔ ONLY A READ ASKED FOR AFTER THE LOSS LETS IT GO, AND ONLY WHEN IT SUCCEEDS. Each read takes the
// state's `stamp` when it is asked for and lets go of nothing newer; a failed read lets go of
// nothing. A filing that still reads `draft` stays held too: the status changes only at the very
// end. An A2P registration, a toll-free verification and a lookup have no read that shows the
// result, so the same filing or number stays held while the screen is open.
//
// ⚠️ AN OWNED NUMBER IS NOT HELD HERE: each has a write of its own, whose state disarms it
// (`NumberProvisioningUiState.numberWrite`).

/** The one thing a write on these screens is about. */
sealed interface NumberWriteTarget {
    /** A number the workspace holds: its routing, its release. */
    data class Number(val phoneNumber: String) : NumberWriteTarget

    /** The form that opens a filing. */
    data object NewRegistration : NumberWriteTarget

    /** One filing. */
    data class Registration(val bundleId: String) : NumberWriteTarget
    data object SipTrunk : NumberWriteTarget
    data object Verify : NumberWriteTarget
    data object A2P : NumberWriteTarget

    /** ⚠️ BY ITS DIGITS ([tollFree], [lookup]): the same number typed another way is the same number. */
    data class TollFree(val digits: String) : NumberWriteTarget
    data class Lookup(val digits: String) : NumberWriteTarget

    companion object {
        fun tollFree(typed: String): NumberWriteTarget = TollFree(digits(typed))

        fun lookup(typed: String): NumberWriteTarget = Lookup(digits(typed))

        private fun digits(typed: String): String = typed.filter { it in '0'..'9' }
    }
}

/** The families of number writes: one of each may run at a time, and one for each owned number. */
sealed interface NumberWriteFamily {
    data class Number(val phoneNumber: String) : NumberWriteFamily
    data object Carrier : NumberWriteFamily
    data object Registration : NumberWriteFamily
    data object Lookup : NumberWriteFamily
}

val NumberWriteTarget.family: NumberWriteFamily
    get() = when (this) {
        is NumberWriteTarget.Number -> NumberWriteFamily.Number(phoneNumber)
        NumberWriteTarget.NewRegistration, is NumberWriteTarget.Registration -> NumberWriteFamily.Registration
        NumberWriteTarget.SipTrunk,
        NumberWriteTarget.Verify,
        NumberWriteTarget.A2P,
        is NumberWriteTarget.TollFree,
        -> NumberWriteFamily.Carrier
        is NumberWriteTarget.Lookup -> NumberWriteFamily.Lookup
    }

/** What a confirmed write is about. */
internal fun NumberProvisioningUiState.target(confirmation: NumberConfirmation): NumberWriteTarget =
    when (confirmation) {
        is NumberConfirmation.Release -> NumberWriteTarget.Number(confirmation.phoneNumber)
        is NumberConfirmation.SubmitRegistration -> NumberWriteTarget.Registration(confirmation.bundleId)
        NumberConfirmation.A2P -> NumberWriteTarget.A2P
        NumberConfirmation.TollFree -> NumberWriteTarget.tollFree(tollFreeDraft.phoneNumber)
        NumberConfirmation.Lookup -> NumberWriteTarget.lookup(lookupNumber)
    }

/**
 * ⛔ WHETHER A WRITE ABOUT [target] MAY BE SENT AT ALL. An owned number's own write says so; for the
 * others, none of the family is running and the target is not held back.
 */
internal fun NumberProvisioningUiState.isArmed(target: NumberWriteTarget): Boolean {
    val write = writeOf(target.family)
    return if (target is NumberWriteTarget.Number) {
        write.isArmed
    } else {
        write != NumberWriteState.Running && !isHeldBack(target)
    }
}

/** Whether a lost answer, about [target] or about what is kept in one record with it, holds it back. */
internal fun NumberProvisioningUiState.isHeldBack(target: NumberWriteTarget): Boolean =
    if (target in ONE_RECORD) ONE_RECORD.any { it in held } else target in held

private val ONE_RECORD: Set<NumberWriteTarget> = setOf(NumberWriteTarget.Verify, NumberWriteTarget.A2P)

/** A family's write as far as it is about [target]: another one's outcome is not shown there. */
internal fun NumberProvisioningUiState.writeAbout(target: NumberWriteTarget): NumberWriteState =
    if (latest[target.family] == target) writeOf(target.family) else NumberWriteState.Idle

/** Adopt a write's new state, and hold its target back when the answer was lost. */
internal fun NumberProvisioningUiState.with(
    target: NumberWriteTarget,
    write: NumberWriteState,
): NumberProvisioningUiState {
    val next = copy(latest = latest + (target.family to target))
    return when (val family = target.family) {
        is NumberWriteFamily.Number -> copy(numberWrites = numberWrites + (family.phoneNumber to write))
        NumberWriteFamily.Carrier -> next.copy(carrierWrite = write).holding(target, write)
        NumberWriteFamily.Registration -> next.copy(registrationWrite = write).holding(target, write)
        NumberWriteFamily.Lookup -> next.copy(lookupWrite = write).holding(target, write)
    }
}

private fun NumberProvisioningUiState.holding(
    target: NumberWriteTarget,
    write: NumberWriteState,
): NumberProvisioningUiState =
    if (write.refusedRepeat) copy(stamp = stamp + 1, heldSince = heldSince + (target to stamp + 1)) else this

/** Let go of what a read asked for at [asked] has settled. ⚠️ What went wrong is still said. */
internal fun NumberProvisioningUiState.lettingGo(
    targets: Set<NumberWriteTarget>,
    asked: Int,
): NumberProvisioningUiState =
    copy(heldSince = heldSince.filterNot { (target, since) -> target in targets && since <= asked })

/**
 * The passcode sender was read again, by a read asked for at [asked]. ⛔ "OFF" PROVES NOTHING AFTER A LOST
 * "ON": the switch may still be at work, and a second one could make a second sender. After a lost
 * "off" either answer settles it, because switching off again changes nothing.
 */
internal fun NumberProvisioningUiState.verifyRead(asked: Int, read: VerifyService): NumberProvisioningUiState =
    if (verifyWanted == true && !read.enabled) this else lettingGo(setOf(NumberWriteTarget.Verify), asked)

/**
 * The filings were read again, by a read asked for at [asked]. ⛔ A `draft` proves nothing, nor does
 * a filing the list leaves out.
 *
 * ⚠️ A FILING THAT IS NO LONGER A DRAFT WAS FILED, so the failure sentence about it goes: the row
 * says where it stands now.
 */
internal fun NumberProvisioningUiState.filingsRead(asked: Int, filings: Registrations): NumberProvisioningUiState {
    val settled = filings.registrations.filter { it.status != REGISTRATION_DRAFT }
        .map { NumberWriteTarget.Registration(it.id) }
    val read = lettingGo(settled.toSet(), asked)
    val filed = latest[NumberWriteFamily.Registration] in held - read.held
    return if (filed) read.copy(registrationWrite = NumberWriteState.Idle) else read
}

private fun NumberProvisioningUiState.writeOf(family: NumberWriteFamily): NumberWriteState = when (family) {
    is NumberWriteFamily.Number -> numberWrite(family.phoneNumber)
    NumberWriteFamily.Carrier -> carrierWrite
    NumberWriteFamily.Registration -> registrationWrite
    NumberWriteFamily.Lookup -> lookupWrite
}
