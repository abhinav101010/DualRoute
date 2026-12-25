package com.freeutils.dualroute.core.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.freeutils.dualroute.MainActivity
import com.freeutils.dualroute.R
import com.freeutils.dualroute.core.dns.DomainCache
import com.freeutils.dualroute.core.forwarding.ConnectionTracker
import com.freeutils.dualroute.core.forwarding.PacketParser
import com.freeutils.dualroute.core.forwarding.TcpForwarder
import com.freeutils.dualroute.core.forwarding.UdpForwarder
import com.freeutils.dualroute.core.network.NetworkManager
import com.freeutils.dualroute.core.routing.RoutingEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class DualRouteVpnService : VpnService() {

    companion object {
        const val ACTION_START = "com.freeutils.dualroute.action.START"
        const val ACTION_STOP = "com.freeutils.dualroute.action.STOP"
        private const val CHANNEL_ID = "dualroute_vpn"
        private const val NOTIF_ID = 1
        private const val TAG = "DualRouteVpn"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running

        private val _status = MutableStateFlow("Disconnected")
        val status: StateFlow<String> = _status

        val networkManager: NetworkManager get() = DualRouteRuntime.networkManager
        val connectionTracker: ConnectionTracker get() = DualRouteRuntime.connectionTracker
        val domainCache: DomainCache get() = DualRouteRuntime.domainCache
        val routingEngine: RoutingEngine get() = DualRouteRuntime.routingEngine

        val isInitialized: Boolean get() = DualRouteRuntime.initialized
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var inputJob: Job? = null
    private var tunOutput: FileOutputStream? = null
    private var udpForwarder: UdpForwarder? = null
    private var tcpForwarder: TcpForwarder? = null
    private val stopping = AtomicBoolean(false)

    override fun onCreate() {
        super.onCreate()
        DualRouteRuntime.init(applicationContext)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            else -> {
                startVpn()
                return START_STICKY
            }
        }
    }

    private fun startVpn() {
        if (_running.value) return
        stopping.set(false)
        try {
            startForegroundWithNotification("Starting DualRoute VPN...")
            establishInterface()
            val tunIn = FileInputStream(vpnInterface!!.fileDescriptor)
            tunOutput = FileOutputStream(vpnInterface!!.fileDescriptor)

            udpForwarder = UdpForwarder(
                networkManager = networkManager,
                routingEngine = routingEngine,
                domainCache = domainCache,
                tracker = connectionTracker,
                protect = { sock: DatagramSocket -> this.protect(sock) },
                writeToTun = { bytes -> writeToTun(bytes) },
                scope = serviceScope
            )
            tcpForwarder = TcpForwarder(
                networkManager = networkManager,
                routingEngine = routingEngine,
                domainCache = domainCache,
                tracker = connectionTracker,
                protectSocket = { sock: Socket -> this.protect(sock) },
                writeToTun = { bytes -> writeToTun(bytes) },
                scope = serviceScope
            )

            inputJob = serviceScope.launch { readLoop(tunIn) }
            serviceScope.launch {
                while (isActive && _running.value) {
                    delay(30_000)
                    domainCache.prune()
                    connectionTracker.setDnsCacheEntries(domainCache.size())
                    connectionTracker.clearClosed()
                    udpForwarder?.cleanup()
                }
            }

            _running.value = true
            _status.value = "VPN active - routing by rules"
            updateNotification("VPN active - routing by rules")
            Log.i(TAG, "VPN started")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start VPN", e)
            _status.value = "Start failed: ${e.message}"
            stopVpn()
        }
    }

    private fun establishInterface() {
        val settings = DualRouteRuntime.currentSettings
        val dnsServers = resolveDnsServers(settings.dnsProvider)
        val builder = Builder()
            .setSession("DualRoute")
            .addAddress("10.88.0.2", 32)
            .addRoute("0.0.0.0", 0)
            .setMtu(1500)
            .setBlocking(true)
        dnsServers.first.forEach { builder.addDnsServer(it) }

        // Always advertise ::/0 so IPv6 never bypasses the VPN. If IPv6 forwarding is
        // disabled in settings, IPv6 packets are dropped inside the engine (fail-closed).
        runCatching {
            builder.addAddress("fd66:1:1::2", 128)
            builder.addRoute("::", 0)
            dnsServers.second.forEach { builder.addDnsServer(it) }
        }.onFailure { Log.w(TAG, "IPv6 TUN not enabled: ${it.message}") }

        // Prevent routing loop for our own app's traffic. (App's own connections go outside VPN.)
        runCatching { builder.addDisallowedApplication(packageName) }

        vpnInterface = builder.establish() ?: throw IllegalStateException("VpnService.Builder.establish() returned null")
    }

    private fun resolveDnsServers(provider: com.freeutils.dualroute.data.model.DnsProvider): Pair<List<String>, List<String>> =
        when (provider) {
            com.freeutils.dualroute.data.model.DnsProvider.CLOUDFLARE ->
                listOf("1.1.1.1", "1.0.0.1") to listOf("2606:4700:4700::1111", "2606:4700:4700::1001")
            com.freeutils.dualroute.data.model.DnsProvider.GOOGLE ->
                listOf("8.8.8.8", "8.8.4.4") to listOf("2001:4860:4860::8888", "2001:4860:4860::8844")
            com.freeutils.dualroute.data.model.DnsProvider.SYSTEM -> {
                val cm = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val active = cm.activeNetwork
                val servers = active?.let { cm.getLinkProperties(it)?.dnsServers?.mapNotNull { it.hostAddress } }.orEmpty()
                val v4 = servers.filter { it.contains('.') && !it.contains(':') }.takeIf { it.isNotEmpty() } ?: listOf("1.1.1.1")
                val v6 = servers.filter { it.contains(':') }.takeIf { it.isNotEmpty() } ?: listOf("2606:4700:4700::1111")
                v4 to v6
            }
        }

    private suspend fun readLoop(input: FileInputStream) {
        val buffer = ByteArray(32767)
        try {
            while (currentCoroutineContext().isActive && _running.value) {
                val len = input.read(buffer)
                if (len <= 0) {
                    delay(10)
                    continue
                }
                val packet = buffer.copyOf(len)
                handlePacket(packet)
            }
        } catch (e: Exception) {
            if (!stopping.get()) {
                Log.e(TAG, "TUN read loop ended: ${e.message}", e)
                _status.value = "VPN read error: ${e.message}"
            }
        } finally {
            if (!stopping.get()) stopVpn()
        }
    }

    private fun handlePacket(raw: ByteArray) {
        val ip = PacketParser.parse(raw, raw.size) ?: return
        if (ip.isV6 && !DualRouteRuntime.currentSettings.ipv6Enabled) return // fail-closed, never bypass TUN
        Log.d(TAG, "TUN packet: ${ip.srcHost}:${ip.protocol} -> ${ip.dstHost} len=${ip.totalLength}")
        when (ip.protocol) {
            17 -> { // UDP
                val udp = PacketParser.parseUdp(ip) ?: return
                udpForwarder?.handle(ip, udp)
            }
            6 -> { // TCP
                val tcp = PacketParser.parseTcp(ip) ?: return
                tcpForwarder?.handle(ip, tcp)
            }
            else -> {
                // ICMP/others not forwarded in this milestone.
            }
        }
    }

    @Synchronized
    private fun writeToTun(bytes: ByteArray) {
        try {
            tunOutput?.write(bytes)
            tunOutput?.flush()
        } catch (e: Exception) {
            if (_running.value && !stopping.get()) Log.w(TAG, "TUN write failed: ${e.message}")
        }
    }

    private fun stopVpn() {
        if (stopping.getAndSet(true) && !_running.value) return
        _running.value = false
        _status.value = "Disconnected"
        runCatching { inputJob?.cancel() }
        runCatching { udpForwarder?.stop() }
        runCatching { tcpForwarder?.stop() }
        runCatching { tunOutput?.close() }
        runCatching { vpnInterface?.close() }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        inputJob = null
        udpForwarder = null
        tcpForwarder = null
        tunOutput = null
        vpnInterface = null
        stopping.set(false)
        Log.i(TAG, "VPN stopped")
    }

    override fun onDestroy() {
        stopVpn()
        networkManager.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    private fun startForegroundWithNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "DualRoute VPN", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows when DualRoute VPN routing is active"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, DualRouteVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DualRoute")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, DualRouteVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DualRoute")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()
        nm.notify(NOTIF_ID, notification)
    }
}
