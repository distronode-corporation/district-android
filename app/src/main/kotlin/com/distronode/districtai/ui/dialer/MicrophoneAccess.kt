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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/**
 * The way back to a microphone a live call does not have.
 *
 * @param inSettings the person said no when asked, so the phone's settings are where to allow it now.
 */
data class MicrophoneAccess(val inSettings: Boolean, val onPress: () -> Unit)

/**
 * Asks for the microphone again during a call, and calls [onAllowed] once the app may use it.
 *
 * ⛔ REMEMBERED BY THE HOST, NOT BY [InCallScreen], AND ON EVERY COMPOSITION: a launcher needs a result
 * registry, which a plain screen test has not got, and a question can outlive the call it was asked in.
 * ⚠️ [onAllowed] can therefore arrive after the call has ended, and must do nothing then.
 *
 * ⚠️ ANDROID STOPS SHOWING THE QUESTION AFTER TWO REFUSALS and answers no at once. So after any no the
 * button opens the app's settings, and coming back from them with the microphone allowed is enough.
 *
 * @param unheard the call is live and its microphone is not on ([ActiveCallUiState.unheard]).
 */
@Composable
internal fun rememberMicrophoneAccess(unheard: Boolean, onAllowed: () -> Unit): MicrophoneAccess {
    val context = LocalContext.current
    var denied by rememberSaveable(unheard) { mutableStateOf(false) }
    // ⚠️ A second question while one is open is answered no by Android, over the first one's dialog.
    var asking by remember { mutableStateOf(false) }
    val question = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        asking = false
        denied = !granted
        if (granted) onAllowed()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (denied && context.mayRecord()) {
            denied = false
            onAllowed()
        }
    }
    return MicrophoneAccess(inSettings = denied) {
        when {
            denied -> context.openAppSettings()
            !asking -> {
                asking = true
                question.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }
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
