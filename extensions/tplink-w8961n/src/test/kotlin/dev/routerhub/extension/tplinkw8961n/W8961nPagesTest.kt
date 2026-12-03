package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.ConnectionMedium
import dev.routerhub.api.DslLineState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class W8961nPagesTest {
    @Test
    fun `reads the status page`() {
        val status = W8961nPages.status(Fixtures.STATUS, WifiState(enabled = true, ssid = "ExampleNet"))
        assertEquals("TD-W8961N", status.model)
        assertEquals("3.2.0 Build 210914 Rel.24052", status.firmwareVersion)
        assertEquals("203.0.113.25", status.wanIpv4)
        assertEquals(true, status.wanConnected)
        assertEquals("192.168.1.1", status.extras["LAN address"])
        assertEquals("Enabled", status.extras["DHCP server"])
        assertEquals("PPPoE on PVC2 (0/35)", status.extras["Connection"])
        assertEquals("198.51.100.1", status.extras["Gateway"])
        assertEquals("198.51.100.53", status.extras["DNS servers"])
        assertEquals("Showtime", status.extras["DSL line"])
        val radio = status.wifiRadios.single()
        assertTrue(radio.enabled)
        assertEquals("ExampleNet", radio.ssid)
    }

    @Test
    fun `the internet connection is the PVC with an address`() {
        val wans = W8961nPages.wans(Fixtures.STATUS)
        assertEquals(7, wans.size)
        assertEquals(listOf("PVC2"), wans.filter { it.ip != null }.map { it.name })
        assertTrue(wans.all { it.up })
    }

    @Test
    fun `without an address the internet is down`() {
        val status = W8961nPages.status(Fixtures.STATUS.replace("203.0.113.25", "N/A"), null)
        assertNull(status.wanIpv4)
        assertEquals(false, status.wanConnected)
        assertTrue(status.wifiRadios.isEmpty())
    }

    @Test
    fun `reads the DSL line`() {
        val dsl = W8961nPages.dsl(Fixtures.STATUS)
        assertEquals(DslLineState.SHOWTIME, dsl.lineState)
        assertEquals(18463, dsl.downstreamKbps)
        assertEquals(1027, dsl.upstreamKbps)
        assertEquals(20056, dsl.attainableDownstreamKbps)
        assertEquals(1376, dsl.attainableUpstreamKbps)
        assertEquals(6.0, dsl.snrMarginDownDb!!, 0.01)
        assertEquals(10.8, dsl.snrMarginUpDb!!, 0.01)
        assertEquals(19.6, dsl.attenuationDownDb!!, 0.01)
        assertEquals(10.5, dsl.attenuationUpDb!!, 0.01)
        assertEquals("ADSL2+", dsl.modulation)
    }

    @Test
    fun `line states`() {
        assertEquals(DslLineState.SHOWTIME, W8961nPages.lineState("Showtime"))
        assertEquals(DslLineState.DOWN, W8961nPages.lineState("Down"))
        assertEquals(DslLineState.TRAINING, W8961nPages.lineState("Initializing"))
        assertEquals(DslLineState.TRAINING, W8961nPages.lineState("Handshake"))
        assertEquals(DslLineState.UNKNOWN, W8961nPages.lineState("?"))
    }

    @Test
    fun `lists the clients, wired or Wi-Fi`() {
        val clients = W8961nPages.clients(Fixtures.DHCP, Fixtures.STATUS).associateBy { it.macAddress }
        assertEquals(5, clients.size)
        val wired = clients.getValue("02:00:00:00:00:10")
        assertEquals("192.168.1.100", wired.ipAddress)
        assertNull(wired.hostname)
        assertEquals(ConnectionMedium.WIRED, wired.medium)
        val phone = clients.getValue("02:00:00:00:00:11")
        assertEquals("phone-a", phone.hostname)
        assertEquals("192.168.1.101", phone.ipAddress)
        assertEquals(ConnectionMedium.WIRELESS, phone.medium)
        assertEquals(4, clients.values.count { it.medium == ConnectionMedium.WIRELESS })
    }

    @Test
    fun `the router's own MAC is not a Wi-Fi client`() {
        assertFalse("02:00:00:00:00:01" in W8961nPages.wirelessMacs(Fixtures.STATUS))
        assertEquals(4, W8961nPages.wirelessMacs(Fixtures.STATUS).size)
    }

    @Test
    fun `a Wi-Fi device without a lease is still listed`() {
        val status = Fixtures.STATUS.replace("02:00:00:00:00:14", "02:00:00:00:00:99")
        val clients = W8961nPages.clients(Fixtures.DHCP, status)
        val away = clients.single { it.macAddress == "02:00:00:00:00:99" }
        assertNull(away.ipAddress)
        assertEquals(ConnectionMedium.WIRELESS, away.medium)
        assertEquals(ConnectionMedium.WIRED, clients.single { it.macAddress == "02:00:00:00:00:14" }.medium)
    }

    @Test
    fun `without the status page the medium is unknown`() {
        assertTrue(W8961nPages.clients(Fixtures.DHCP, null).all { it.medium == ConnectionMedium.UNKNOWN })
    }

    @Test
    fun `notices a locked login`() {
        assertNull(W8961nPages.loginLockSeconds(Fixtures.LOGIN))
        val locked = Fixtures.LOGIN.replace("""NAME="tipsFlag" VALUE="0"""", """NAME="tipsFlag" VALUE="2"""")
            .replace("""NAME="timevalue" VALUE="0"""", """NAME="timevalue" VALUE="57"""")
        assertEquals(57, W8961nPages.loginLockSeconds(locked))
    }
}
