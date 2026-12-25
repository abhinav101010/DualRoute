package com.freeutils.dualroute.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import com.freeutils.dualroute.data.model.NetworkSnapshot
import com.freeutils.dualroute.data.model.NetworkType
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.channels.DatagramChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.atomic.AtomicReference

class NetworkManager(context: Context) : NetworkBinder {
    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val tag = "NetworkManager"

    private val _snapshot = MutableStateFlow(NetworkSnapshot())
    val snapshot: StateFlow<NetworkSnapshot> = _snapshot

    private val wifiNetwork = AtomicReference<Network?>(null)
    private val cellNetwork = AtomicReference<Network?>(null)

    private var cellCallback: ConnectivityManager.NetworkCallback? = null
    private var defaultCallback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        registerDefaultCallback()
        requestCellular()
        refresh()
    }

    fun stop() {
        defaultCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        defaultCallback = null
        releaseCellularRequest()
    }

    fun refresh() {
        val wifi = findNetwork(NetworkCapabilities.TRANSPORT_WIFI)
        val cell = cellNetwork.get()?.takeIf { isValid(it, NetworkCapabilities.TRANSPORT_CELLULAR) }
            ?: findNetwork(NetworkCapabilities.TRANSPORT_CELLULAR)
        wifiNetwork.set(wifi)
        cellNetwork.set(cell)
        val active = cm.activeNetwork
        val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
        val defaultType = when {
            activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> NetworkType.WIFI
            activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> NetworkType.MOBILE
            wifi != null -> NetworkType.WIFI
            cell != null -> NetworkType.MOBILE
            else -> NetworkType.DEFAULT
        }
        _snapshot.value = NetworkSnapshot(
            wifiAvailable = wifi != null,
            cellularAvailable = cell != null,
            wifiName = wifi?.let { networkLabel(it, "Wi-Fi") },
            cellularName = cell?.let { networkLabel(it, "Mobile") },
            defaultNetworkType = defaultType
        )
    }

    fun networkFor(type: NetworkType): Network? = when (type) {
        NetworkType.WIFI -> wifiNetwork.get() ?: findNetwork(NetworkCapabilities.TRANSPORT_WIFI)?.also { wifiNetwork.set(it) }
        NetworkType.MOBILE -> cellNetwork.get() ?: findNetwork(NetworkCapabilities.TRANSPORT_CELLULAR)?.also { cellNetwork.set(it) }
        NetworkType.DEFAULT -> cm.activeNetwork ?: wifiNetwork.get() ?: cellNetwork.get()
    }

    override fun hasNetwork(type: NetworkType): Boolean = networkFor(type) != null

    override fun openSocketChannel(type: NetworkType, protect: (SocketChannel) -> Boolean): SocketChannel {
        val net = networkFor(type)
        if (net == null) {
            Log.e(tag, "No $type network available; socket will use default route (NOT $type)")
        } else {
            Log.d(tag, "Binding TCP socket to ${type.label}: network=$net caps=${cm.getNetworkCapabilities(net)?.toString()}")
        }
        val channel = SocketChannel.open()
        // Protect first so the socket never enters the VPN TUN, then bind to the selected Network.
        if (!protect(channel)) Log.w(tag, "protect(channel) returned false for $type")
        try {
            net?.bindSocket(channel.socket())
            if (net != null) Log.d(tag, "bindSocket(channel) OK for $type -> $net")
        } catch (e: Exception) {
            Log.e(tag, "bindSocket(channel) FAILED for $type on $net: ${e.message}", e)
        }
        return channel
    }

    fun openDatagramChannel(type: NetworkType): DatagramChannel {
        val net = networkFor(type)
        val channel = DatagramChannel.open()
        try {
            net?.bindSocket(channel.socket())
        } catch (e: Exception) {
            Log.w(tag, "bindSocket(datagram) failed for $type: ${e.message}")
        }
        return channel
    }

    fun openProtectedSocket(type: NetworkType, protect: (Socket) -> Boolean): Socket {
        val net = networkFor(type)
        val socket = net?.socketFactory?.createSocket() ?: Socket()
        if (!protect(socket)) {
            // Not fatal for local tests, but unsafe for VPN; caller should handle.
            Log.w(tag, "protect(socket) returned false for $type")
        }
        return socket
    }

    override fun currentSnapshot(): NetworkSnapshot = _snapshot.value

    override fun openDatagramSocket(type: NetworkType, protect: (DatagramSocket) -> Boolean): DatagramSocket {
        val net = networkFor(type)
        if (net == null) {
            Log.e(tag, "No $type network available; datagram socket will use default route (NOT $type)")
        } else {
            Log.d(tag, "Binding UDP socket to ${type.label}: network=$net caps=${cm.getNetworkCapabilities(net)?.toString()}")
        }
        val socket = DatagramSocket()
        if (!protect(socket)) Log.w(tag, "protect(datagram) returned false for $type")
        try {
            net?.bindSocket(socket)
            if (net != null) Log.d(tag, "bindSocket(datagramSocket) OK for $type -> $net")
        } catch (e: Exception) {
            Log.e(tag, "bindSocket(datagramSocket) FAILED for $type on $net: ${e.message}", e)
        }
        return socket
    }

    @Throws(IOException::class)
    fun connect(channel: SocketChannel, address: InetSocketAddress, timeoutMs: Int = 10000) {
        channel.configureBlocking(true)
        channel.socket().connect(address, timeoutMs)
        channel.configureBlocking(false)
    }

    private fun requestCellular() {
        if (cellCallback != null) return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cellNetwork.set(network)
                refresh()
            }
            override fun onLost(network: Network) {
                if (cellNetwork.get() == network) cellNetwork.set(null)
                refresh()
            }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                    cellNetwork.set(network)
                    refresh()
                }
            }
            override fun onUnavailable() {
                refresh()
            }
        }
        try {
            cm.requestNetwork(req, cb)
            cellCallback = cb
        } catch (e: Exception) {
            Log.w(tag, "Cellular request failed: ${e.message}")
            cellCallback = null
            refresh()
        }
    }

    private fun releaseCellularRequest() {
        val cb = cellCallback ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
        cellCallback = null
    }

    private fun registerDefaultCallback() {
        if (defaultCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(cb)
            } else {
                val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
                cm.registerNetworkCallback(req, cb)
            }
            defaultCallback = cb
        } catch (e: Exception) {
            Log.w(tag, "Default callback registration failed: ${e.message}")
        }
    }

    private fun findNetwork(transport: Int): Network? {
        return cm.allNetworks.firstOrNull { isValid(it, transport) }
    }

    private fun isValid(network: Network, transport: Int): Boolean {
        val caps = cm.getNetworkCapabilities(network) ?: return false
        val lp = cm.getLinkProperties(network) ?: return false
        return caps.hasTransport(transport) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && lp.linkAddresses.isNotEmpty()
    }

    private fun networkLabel(network: Network, fallback: String): String {
        val lp = cm.getLinkProperties(network)
        val ifName = lp?.interfaceName
        return if (!ifName.isNullOrBlank()) "$fallback ($ifName)" else fallback
    }

    fun observeSnapshot(): Flow<NetworkSnapshot> = callbackFlow {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { refresh(); trySend(_snapshot.value) }
            override fun onLost(network: Network) { refresh(); trySend(_snapshot.value) }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) { refresh(); trySend(_snapshot.value) }
        }
        val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        trySend(_snapshot.value)
        runCatching { cm.registerNetworkCallback(req, cb) }
        awaitClose { runCatching { cm.unregisterNetworkCallback(cb) } }
    }.distinctUntilChanged()
}
