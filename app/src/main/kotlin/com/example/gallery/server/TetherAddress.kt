package com.example.gallery.server

import java.net.Inet4Address
import java.net.InetAddress

/** One address on one network interface, as read from the phone. */
data class IfaceAddress(val name: String, val up: Boolean, val loopback: Boolean, val address: InetAddress)

/**
 * Finds the phone's own address when it is the hotspot (or USB / Bluetooth tethering). In that case the phone is not
 * joined to any Wi-Fi network, so Android reports no Wi-Fi network at all, yet the computer can reach the phone on the
 * address of its hotspot interface. Only private IPv4 addresses on Wi-Fi, hotspot and tether interfaces are used, so
 * mobile data (rmnet, ccmni, ...) and VPN (tun) addresses are never picked.
 */
object TetherAddress {
    private val HOTSPOT = listOf("ap", "swlan", "softap")
    private val OTHER = listOf("wlan", "rndis", "usb", "bt-pan", "eth")

    fun pick(items: List<IfaceAddress>): String? =
        items
            .filter { it.up && !it.loopback && it.address is Inet4Address && it.address.isSiteLocalAddress }
            .filter { item -> (HOTSPOT + OTHER).any { item.name.startsWith(it) } }
            .minWithOrNull(compareBy<IfaceAddress>({ if (HOTSPOT.any { p -> it.name.startsWith(p) }) 0 else 1 }, { it.name }))
            ?.address?.hostAddress
}
