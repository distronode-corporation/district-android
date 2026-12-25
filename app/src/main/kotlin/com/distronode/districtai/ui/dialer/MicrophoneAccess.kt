// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.ui.dialer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DontMemoize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.distronode.districtai.R

/**
 * What to say, and what to offer, on a live call whose microphone is not on.
 *
 * ⛔ ONLY ANDROID'S OWN ANSWER ABOUT THE PERMISSION NAMES THE PERMISSION. The microphone can also stay off
 * with it allowed (the connection dropped under the publish, the call service refused the track), and
 * then a person sent to the settings finds nothing to change there. [RETRY] names no cause, as the app
 * has none to name.
 */
enum class MicrophoneStep(@param:StringRes val message: Int, @param:StringRes val button: Int) {
    /** The app may not use the microphone, and can ask. */
    ASK(R.string.call_microphone_not_allowed, R.string.call_microphone_allow),

    /** The app may not use the microphone, and the person said no when asked during a call. */
    SETTINGS(R.string.call_microphone_blocked, R.string.call_microphone_settings),

    /** The app may use the microphone, and it did not turn on. */
    RETRY(R.string.call_microphone_not_on, R.string.call_microphone_turn_on),
}

/** The way back to a microphone a live call does not have. */
data class MicrophoneAccess(val step: MicrophoneStep = MicrophoneStep.RETRY, val onPress: () -> Unit)

/**
 * Asks for the microphone again during a call, and calls [onAllowed] once the app may use it.
 *
 * ⛔ REMEMBERED BY THE HOST, NOT BY [InCallScreen], AND ON EVERY COMPOSITION: a launcher needs a result
 * registry, which a plain screen test has not got, and a question can outlive the call it was asked in.
 * ⚠️ [onAllowed] can therefore arrive after the call has ended, and must do nothing then.
 *
 * ⚠️ ANDROID STOPS SHOWING THE QUESTION AFTER TWO REFUSALS and answers no at once. So after any no the
 * button opens the app's settings. Coming back with the microphone allowed is enough, however the person
 * got to the settings, and every return asks again for a microphone that is still off. ⚠️ [onAllowed]
 * therefore also arrives with no call, and on a call the person has muted, and must leave both so.
 */
@Composable
internal fun rememberMicrophoneAccess(onAllowed: () -> Unit): MicrophoneAccess {
    val context = LocalContext.current
    var denied by rememberSaveable { mutableStateOf(false) }
    // ⚠️ A second question while one is open is answered no by Android, over the first one's dialog.
    var asking by remember { mutableStateOf(false) }
    // ⚠️ Read again at every return: Android changes the permission only from its own dialog or settings.
    // ⛔ SAVED, so that a screen built again meanwhile still sees that the answer has changed.
    var allowed by rememberSaveable { mutableStateOf(context.mayRecord()) }
    val question = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
        @DontMemoize { granted ->
            asking = false
            allowed = granted
            denied = !granted
            if (granted) onAllowed()
        },
    )
    LifecycleEventEffect(
        Lifecycle.Event.ON_RESUME,
        onEvent = @DontMemoize {
            allowed = context.mayRecord()
            if (allowed) {
                denied = false
                onAllowed()
            }
        },
    )
    val step = when {
        allowed -> MicrophoneStep.RETRY
        denied -> MicrophoneStep.SETTINGS
        else -> MicrophoneStep.ASK
    }
    return MicrophoneAccess(
        step,
        onPress = @DontMemoize {
            when {
                allowed -> onAllowed()
                denied -> context.openAppSettings()
                !asking -> {
                    asking = true
                    question.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
        },
    )
}

private fun Context.mayRecord(): Boolean =
    checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** ⚠️ A device without the screen keeps the call rather than crashing it. */
private fun Context.openAppSettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
