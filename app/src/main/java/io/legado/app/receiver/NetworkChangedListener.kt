package io.legado.app.receiver

import android.annotation.SuppressLint
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import splitties.systemservices.connectivityManager

/**
 * 监测网络变化
 */
class NetworkChangedListener {

    var onNetworkChanged: (() -> Unit)? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            onNetworkChanged?.invoke()
        }
    }

    @SuppressLint("MissingPermission")
    fun register() {
        connectivityManager.registerNetworkCallback(
            NetworkRequest.Builder().build(),
            networkCallback
        )
    }

    fun unRegister() {
        connectivityManager.unregisterNetworkCallback(networkCallback)
    }
}