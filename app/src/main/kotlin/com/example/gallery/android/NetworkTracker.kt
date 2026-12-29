package com.example.gallery.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import com.example.gallery.server.IfaceAddress
import com.example.gallery.server.TetherAddress
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Watches Wi-Fi networks and reports the phone's current LAN IPv4 address (or null when there is none). When the
 * phone is the hotspot it has no Wi-Fi network, so its hotspot interface address is used instead.
 * [onChange] is called from a binder thread; callers should hop to the thread they need.
 */
class NetworkTracker(context: Context, private val onChange: (String?) -> Unit) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val ips = LinkedHashMap<Network, String?>()
    private var reported = false
    private var last: String? = null
    private var registered = false
    private var tether: String? = null
    private val handler = Handler(Looper.getMainLooper())

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            synchronized(this@NetworkTracker) { ips[network] = ipv4(linkProperties) }
            publish()
        }

        override fun onLost(network: Network) {
            synchronized(this@NetworkTracker) { ips.remove(network) }
            publish()
        }
    }

    fun start() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        cm.registerNetworkCallback(request, callback)
        registered = true
        // With no Wi-Fi at all the callback never fires, so look for a hotspot address after a short grace period,
        // and keep looking: nothing tells us when the hotspot is switched on or off.
        handler.postDelayed(rescan, INITIAL_GRACE_MS)
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        if (registered) {
            try { cm.unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) {}
            registered = false
        }
    }

    private val rescan = object : Runnable {
        override fun run() {
            val found = tetherIpv4()
            synchronized(this@NetworkTracker) { tether = found }
            publish()
            handler.postDelayed(this, RESCAN_MS)
        }
    }

    private fun tetherIpv4(): String? = try {
        val all = ArrayList<IfaceAddress>()
        for (nif in NetworkInterface.getNetworkInterfaces()) {
            val up = try { nif.isUp } catch (_: Exception) { false }
            for (a in nif.inetAddresses) all.add(IfaceAddress(nif.name, up, nif.isLoopback, a))
        }
        TetherAddress.pick(all)
    } catch (_: Exception) {
        null
    }

    private fun publish() {
        val ip = synchronized(this) {
            val current = ips.values.firstOrNull { it != null } ?: tether
            if (reported && current == last) return
            reported = true
            last = current
            current
        }
        onChange(ip)
    }

    private fun ipv4(lp: LinkProperties): String? =
        lp.linkAddresses
            .map { it.address }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ?.hostAddress

    private companion object {
        const val INITIAL_GRACE_MS = 1500L
        const val RESCAN_MS = 3000L
    }
}
