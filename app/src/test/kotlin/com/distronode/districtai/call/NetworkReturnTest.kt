// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.distronode.districtai.ui.ROBOLECTRIC_SDK
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class NetworkReturnTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val connectivity = shadowOf(context.getSystemService(ConnectivityManager::class.java))

    @Test
    fun `waits for a connection that works, and then stops listening`() = runTest {
        val network = ShadowNetwork.newInstance(7)
        val waiting = launch { AndroidNetworkReturn(context).await() }
        runCurrent()
        val callback = connectivity.networkCallbacks.single()

        val capabilities = ShadowNetworkCapabilities.newInstance()
        callback.onCapabilitiesChanged(network, capabilities)
        runCurrent()
        assertFalse("a network that reaches nothing is not a return", waiting.isCompleted)

        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        callback.onCapabilitiesChanged(network, capabilities)
        runCurrent()
        assertTrue(waiting.isCompleted)
        assertEquals(0, connectivity.networkCallbacks.size)
    }

    @Test
    fun `a wait that is given up stops listening`() = runTest {
        val waiting = launch { AndroidNetworkReturn(context).await() }
        runCurrent()
        assertEquals(1, connectivity.networkCallbacks.size)
        waiting.cancel()
        runCurrent()
        assertEquals(0, connectivity.networkCallbacks.size)
    }
}
