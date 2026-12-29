package com.example.gallery.server

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TetherAddressTest {
    private fun a(name: String, ip: String, up: Boolean = true, loop: Boolean = false) =
        IfaceAddress(name, up, loop, InetAddress.getByName(ip))

    @Test
    fun `a hotspot interface address is found`() {
        assertEquals("192.168.43.1", TetherAddress.pick(listOf(a("lo", "127.0.0.1", loop = true), a("ap0", "192.168.43.1"))))
        assertEquals("172.20.243.5", TetherAddress.pick(listOf(a("swlan0", "172.20.243.5"))))
        assertEquals("192.168.49.1", TetherAddress.pick(listOf(a("rndis0", "192.168.49.1"))))
    }

    @Test
    fun `mobile data vpn and carrier addresses are never picked`() {
        assertNull(TetherAddress.pick(listOf(a("rmnet_data1", "10.20.30.40"), a("ccmni0", "10.1.2.3"), a("tun0", "10.8.0.2"))))
        assertNull(TetherAddress.pick(listOf(a("wlan0", "100.72.1.9")))) // carrier-grade NAT, not a private address
        assertNull(TetherAddress.pick(listOf(a("ap0", "8.8.8.8"))))
    }

    @Test
    fun `down interfaces, loopback, link local and ipv6 are ignored`() {
        assertNull(TetherAddress.pick(listOf(a("ap0", "192.168.43.1", up = false))))
        assertNull(TetherAddress.pick(listOf(a("ap0", "169.254.3.4"))))
        assertNull(TetherAddress.pick(listOf(a("ap0", "fe80::1"), a("lo", "127.0.0.1", loop = true))))
    }

    @Test
    fun `a hotspot interface wins over other tether interfaces`() {
        assertEquals("192.168.43.1", TetherAddress.pick(listOf(a("rndis0", "192.168.42.129"), a("ap0", "192.168.43.1"))))
    }
}
