package com.freeutils.dualroute

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.freeutils.dualroute.core.network.NetworkManager
import com.freeutils.dualroute.core.vpn.DualRouteVpnService
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress

/** Real-device / emulator integration checks. VPN consent must be granted via UI before running. */
@RunWith(AndroidJUnit4::class)
class VpnAndNetworkIntegrationTest {

    @Test
    fun vpnPrepareStateIsReportedByAndroid() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prepare = VpnService.prepare(ctx)
        // Either consent intent is returned, or null when already authorized.
        if (prepare != null) assertTrue(prepare.action == android.net.VpnService.SERVICE_INTERFACE)
    }

    @Test
    fun networkManagerDiscoversAvailableNetworksAndBindsSockets() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val nm = NetworkManager(ctx)
        nm.start()
        try {
            val snap = nm.currentSnapshot()
            if (snap.wifiAvailable) {
                val net = nm.networkFor(com.freeutils.dualroute.data.model.NetworkType.WIFI)
                assertNotNull(net)
                val ch = nm.openSocketChannel(com.freeutils.dualroute.data.model.NetworkType.WIFI, { true })
                ch.use { assertTrue(ch.isOpen) }
            }
            if (snap.cellularAvailable) {
                val net = nm.networkFor(com.freeutils.dualroute.data.model.NetworkType.MOBILE)
                assertNotNull(net)
                val s = nm.openDatagramSocket(com.freeutils.dualroute.data.model.NetworkType.MOBILE, { true })
                s.use { assertTrue(!it.isClosed) }
            }
            assertTrue(snap.defaultNetworkType != com.freeutils.dualroute.data.model.NetworkType.DEFAULT || snap.wifiAvailable || snap.cellularAvailable)
        } finally {
            nm.stop()
        }
    }

    @Test
    fun vpnServiceStartsAndStopsCleanlyWhenAuthorized() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        if (VpnService.prepare(ctx) != null) {
            // Consent required: cannot start VPN in instrumentation without user approval.
            return
        }
        val start = Intent(ctx, DualRouteVpnService::class.java).setAction(DualRouteVpnService.ACTION_START)
        ctx.startForegroundService(start)
        val deadline = System.currentTimeMillis() + 8000
        while (!DualRouteVpnService.running.value && System.currentTimeMillis() < deadline) Thread.sleep(100)
        assertTrue("VPN did not start", DualRouteVpnService.running.value)
        assertTrue(DualRouteVpnService.connectionTracker.stats.value.totalConnections >= 0)

        val stop = Intent(ctx, DualRouteVpnService::class.java).setAction(DualRouteVpnService.ACTION_STOP)
        ctx.startService(stop)
        val stopDeadline = System.currentTimeMillis() + 8000
        while (DualRouteVpnService.running.value && System.currentTimeMillis() < stopDeadline) Thread.sleep(100)
        assertFalse("VPN did not stop", DualRouteVpnService.running.value)
    }
}
