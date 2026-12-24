// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.R
import com.distronode.districtai.push.AndroidPushNotifier
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowService

/**
 * A platform that refuses a `microphone`-typed foreground service and accepts a `phoneCall` one.
 *
 * ⚠️ THAT IS THE SHAPE API 34+ TAKES when the microphone type cannot be backed (a revoked
 * permission, a background start the OS will not extend the type to). Robolectric's own shadow
 * either accepts every type or throws on every call, so neither can show the fallback.
 */
@Implements(Service::class)
class RefusingMicrophoneServiceShadow : ShadowService() {
    @Implementation
    override fun startForeground(id: Int, notification: Notification, foregroundServiceType: Int) {
        if (foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0) {
            throw SecurityException("microphone type refused")
        }
        super.startForeground(id, notification, foregroundServiceType)
    }
}

/**
 * The service that keeps an answered call's process alive, and the host that starts and stops it.
 *
 * ⛔ WHAT MATTERS IS WHAT THE PLATFORM IS TOLD: the notification it shows (the calls channel, a
 * call category, ongoing, no actions), the foreground type it is asked to back, and that a refusal
 * stops the service instead of crashing the process in the middle of a call.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class CallForegroundServiceTest {

    private val application: Application = ApplicationProvider.getApplicationContext()

    private fun grantMicrophone() {
        shadowOf(application).grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private fun start(): Pair<CallForegroundService, Int> {
        val controller = Robolectric.buildService(CallForegroundService::class.java).create()
        val service = controller.get()
        val result = service.onStartCommand(Intent(application, CallForegroundService::class.java), 0, 1)
        return service to result
    }

    @Test
    fun `an answered call is a foreground phone call on the calls channel, with nothing to tap`() {
        grantMicrophone()
        val (service, result) = start()

        val shadow = shadowOf(service)
        val notification = shadow.lastForegroundNotification
        assertEquals(AndroidPushNotifier.NOTIFICATION_ID_ONGOING_CALL, shadow.lastForegroundNotificationId)
        assertEquals(AndroidPushNotifier.CHANNEL_INCOMING_CALLS, notification.channelId)
        assertEquals(Notification.CATEGORY_CALL, notification.category)
        assertTrue(
            "an ongoing call cannot be swiped away",
            notification.flags and Notification.FLAG_ONGOING_EVENT != 0,
        )
        assertNull("hanging up belongs on the in-call screen", notification.actions)
        assertEquals(
            application.getString(R.string.push_ongoing_call_title),
            notification.extras.getString(Notification.EXTRA_TITLE),
        )
        assertEquals(
            application.getString(R.string.push_ongoing_call_body),
            notification.extras.getString(Notification.EXTRA_TEXT),
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            service.foregroundServiceType,
        )
        assertFalse(shadow.isStoppedBySelf)
        // ⛔ Not sticky: a restarted service would show "call in progress" for a call that ended.
        assertEquals(Service.START_NOT_STICKY, result)
        assertNull("nothing binds to it", service.onBind(Intent()))
    }

    @Test
    fun `without the microphone permission the service claims only the phone-call type`() {
        val (service, _) = start()

        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL, service.foregroundServiceType)
        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `a second start command after the microphone is allowed adds the microphone type`() {
        val (service, _) = start()
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL, service.foregroundServiceType)

        grantMicrophone()
        service.onStartCommand(Intent(application, CallForegroundService::class.java), 0, 2)

        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            service.foregroundServiceType,
        )
    }

    @Test
    @Config(shadows = [RefusingMicrophoneServiceShadow::class])
    fun `a refused microphone type falls back to a phone-call service rather than none`() {
        grantMicrophone()
        val (service, _) = start()

        val shadow = shadowOf(service)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL, service.foregroundServiceType)
        assertEquals(AndroidPushNotifier.NOTIFICATION_ID_ONGOING_CALL, shadow.lastForegroundNotificationId)
        assertFalse(shadow.isStoppedBySelf)
    }

    @Test
    fun `a platform that refuses every form stops the service instead of crashing the call`() {
        grantMicrophone()
        val controller = Robolectric.buildService(CallForegroundService::class.java).create()
        val service = controller.get()
        shadowOf(service).setThrowInStartForeground(IllegalStateException("start not allowed"))

        val result = service.onStartCommand(Intent(application, CallForegroundService::class.java), 0, 1)

        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(Service.START_NOT_STICKY, result)
    }

    @Test
    fun `the host starts the service for a live call and stops it when the call ends`() {
        val host = AndroidForegroundCallHost(application)

        host.setCallActive(true)
        val started = shadowOf(application).nextStartedService
        assertEquals(ComponentName(application, CallForegroundService::class.java), started.component)

        host.setCallActive(false)
        val stopped = shadowOf(application).nextStoppedService
        assertEquals(ComponentName(application, CallForegroundService::class.java), stopped.component)
    }

    @Test
    fun `only the first start of a call has to answer with a foreground notification`() {
        val starts = mutableListOf<String>()
        val recording = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this

            override fun startForegroundService(service: Intent?): ComponentName? = null.also { starts += "foreground" }

            override fun startService(service: Intent?): ComponentName? = null.also { starts += "plain" }

            override fun stopService(name: Intent?): Boolean = true.also { starts += "stop" }
        }
        val host = AndroidForegroundCallHost(recording)

        host.setCallActive(true)
        host.setCallActive(true)
        host.setCallActive(false)
        host.setCallActive(true)

        assertEquals(listOf("foreground", "plain", "stop", "foreground"), starts)
    }

    @Test
    fun `a start the platform refuses leaves the call running rather than throwing`() {
        val refusing = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this

            override fun startForegroundService(service: Intent?): ComponentName =
                error("ForegroundServiceStartNotAllowedException")

            override fun stopService(name: Intent?): Boolean = throw SecurityException("not ours")
        }
        val host = AndroidForegroundCallHost(refusing)

        // Neither throw escapes: losing the keep-alive must not end the call.
        host.setCallActive(true)
        host.setCallActive(false)
        assertNull(shadowOf(application).nextStartedService)
    }

    /** A context that hands every start to a real service, the way the platform does. */
    private fun starting(): ContextWrapper {
        val service = Robolectric.buildService(CallForegroundService::class.java).create().get()
        return object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this

            override fun startForegroundService(intent: Intent?): ComponentName? = startService(intent)

            override fun startService(intent: Intent?): ComponentName? =
                null.also { service.onStartCommand(intent, 0, 1) }
        }
    }

    @Test
    fun `the microphone is claimed once the service has its type`() = runTest {
        grantMicrophone()

        assertTrue(AndroidForegroundCallHost(starting()).claimMicrophone())
    }

    @Test
    fun `without the permission there is no microphone type to claim`() = runTest {
        assertFalse(AndroidForegroundCallHost(starting()).claimMicrophone())
    }

    @Test
    @Config(shadows = [RefusingMicrophoneServiceShadow::class])
    fun `a service that fell back to the phone-call type has not claimed the microphone`() = runTest {
        grantMicrophone()

        assertFalse(AndroidForegroundCallHost(starting()).claimMicrophone())
    }

    @Test
    fun `a start that never reaches the service is a no`() = runTest {
        grantMicrophone()

        assertFalse(AndroidForegroundCallHost(application).claimMicrophone())
        assertEquals(CallForegroundService.CLAIM_BUDGET_MILLIS, currentTime)
    }
}
