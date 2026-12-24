// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai.call

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first

/** Waits for a working connection. */
fun interface NetworkReturn {

    /** Returns once the device has a connection Android has checked, at once if it has one already. */
    suspend fun await()
}

internal class AndroidNetworkReturn(context: Context) : NetworkReturn {

    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override suspend fun await() = callbackFlow {
        val callback = object : ConnectivityManager.NetworkCallback() {
            // ⚠️ `onAvailable` comes before Android knows whether the network reaches anything.
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) trySend(Unit)
            }
        }
        connectivity.registerDefaultNetworkCallback(callback)
        awaitClose { connectivity.unregisterNetworkCallback(callback) }
    }.first()
}
