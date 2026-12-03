package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.Capability
import dev.routerhub.api.InvalidSettingException
import dev.routerhub.api.SettingField
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiPageTest {
    private val form get() = HtmlForm.parse(Fixtures.WLAN, "WLAN")

    @Test
    fun `reads the form as a browser sends it`() {
        val form = form
        assertEquals("/Forms/home_wlan_1", form.action)
        assertEquals("1", form["wlan_APenable"])
        assertEquals("00000000", form["Channel_ID"])
        assertEquals("ExampleNet", form["ESSID"])
        assertEquals("0", form["ESSID_HIDE_Selection"])
        assertEquals("WPA2-PSK", form["WEP_Selection"])
        assertEquals("AES", form["TKIP_Selection"])
        assertEquals("802.11b+g+n", form["WirelessMode"])
        assertEquals("High", form["AdvWlan_slPower"])
        // Disabled in the HTML, and buttons: a browser sends neither.
        assertFalse(form.has("CurrentChannel"))
        assertFalse(form.has("SaveBtn"))
        assertFalse(form.has("StartWPS"))
        // Repeated fields keep every copy, in order.
        assertEquals(4, form.fields.count { it.first == "WDSPeer_MAC" })
        assertEquals(8, form.fields.count { it.first == "WLANFLT_MAC" })
        assertEquals(12, form.options.getValue("Channel_ID").size)
    }

    @Test
    fun `shows the settings but never the password`() {
        val page = WifiPage.read(form)
        val fields = page.fields.associateBy { it.key }
        assertEquals("ExampleNet", (fields.getValue(WifiPage.SSID) as SettingField.Text).value)
        assertEquals(false, (fields.getValue(WifiPage.HIDDEN) as SettingField.Toggle).value)
        val channel = fields.getValue(WifiPage.CHANNEL) as SettingField.Choice
        assertEquals("00000000", channel.value)
        assertEquals(listOf("Auto", "1", "2"), channel.options.take(3).map { it.label })
        assertEquals("0000000b", channel.options.last().value)
        assertEquals(WifiPage.WPA2, (fields.getValue(WifiPage.SECURITY) as SettingField.Choice).value)
        assertTrue(fields.getValue(WifiPage.PASSWORD) is SettingField.Secret)
        assertFalse(page.toString().contains("example-pass-1"))
        assertEquals(WifiPage.RESTART_WARNING, page.applyWarning)
    }

    @Test
    fun `a new name sends the whole form with only the name changed`() = runBlocking {
        val router = FakeW8961n()
        WifiPage.apply(router, mapOf(WifiPage.SSID to "Other Net"))
        val sent = router.submits.single()
        assertEquals("/Forms/home_wlan_1", sent.action)
        assertEquals(WifiPage.PAGE, sent.fromPage)
        val expected = form.fields.filter { it.first != "WLANExtensionChannel" }.map { (name, value) -> name to if (name == "ESSID") "Other Net" else value }
        assertEquals(expected, sent.fields)
        // The current password goes back as the page holds it, untouched.
        assertEquals("example-pass-1", sent.fields.toMap()["PreSharedKey"])
        assertEquals("0", sent.fields.toMap()["wlanWEBFlag"])
    }

    @Test
    fun `the extension channel goes only where the page leaves it enabled`() = runBlocking {
        // Auto and channels 1 to 4 lock it to "above", 8 to 11 to "below"; 5 to 7 let the user pick.
        for ((channel, sends) in listOf("00000001" to false, "00000004" to false, "00000005" to true, "00000007" to true, "00000008" to false)) {
            val router = FakeW8961n()
            WifiPage.apply(router, mapOf(WifiPage.CHANNEL to channel))
            val fields = router.submits.single().fields.toMap()
            assertEquals(channel, fields["Channel_ID"])
            assertEquals("channel $channel", sends, "WLANExtensionChannel" in fields)
        }
    }

    @Test
    fun `changes the password and the security type`() = runBlocking {
        val router = FakeW8961n()
        WifiPage.apply(router, mapOf(WifiPage.SECURITY to WifiPage.WPA_WPA2, WifiPage.PASSWORD to "a better passphrase"))
        val fields = router.submits.single().fields.toMap()
        assertEquals("WPA-PSK/WPA2-PSK", fields["WEP_Selection"])
        assertEquals("TKIP/AES", fields["TKIP_Selection"])
        assertEquals("a better passphrase", fields["PreSharedKey"])
    }

    @Test
    fun `nothing changed sends nothing`() = runBlocking {
        val router = FakeW8961n()
        WifiPage.apply(router, mapOf(WifiPage.SSID to "ExampleNet", WifiPage.ENABLED to "true", WifiPage.SECURITY to WifiPage.WPA2))
        assertTrue(router.submits.isEmpty())
    }

    @Test
    fun `refuses unsafe or invalid changes before sending anything`() {
        val refused = listOf(
            mapOf(WifiPage.SECURITY to WifiPage.OPEN),
            mapOf(WifiPage.PASSWORD to "short"),
            mapOf(WifiPage.PASSWORD to "has \"quotes\" inside"),
            mapOf(WifiPage.SSID to ""),
            mapOf(WifiPage.SSID to "a\\b"),
            mapOf(WifiPage.SSID to "x".repeat(33)),
            mapOf(WifiPage.CHANNEL to "0000000d"),
            mapOf(WifiPage.SECURITY to "WEP-64Bits"),
        )
        for (changes in refused) {
            val router = FakeW8961n()
            assertThrows(changes.toString(), InvalidSettingException::class.java) { runBlocking { WifiPage.apply(router, changes) } }
            assertTrue(router.submits.isEmpty())
        }
    }

    @Test
    fun `an open network can't get a password here`() {
        val router = FakeW8961n().apply { pages[WifiPage.PAGE] = Fixtures.WLAN_OPEN }
        val page = runBlocking { WifiPage.read(router) }
        assertEquals(WifiPage.OPEN, (page.fields.single { it.key == WifiPage.SECURITY } as SettingField.Choice).value)
        for (changes in listOf(mapOf(WifiPage.SECURITY to WifiPage.WPA2, WifiPage.PASSWORD to "a good passphrase"), mapOf(WifiPage.PASSWORD to "a good passphrase"))) {
            assertThrows(InvalidSettingException::class.java) { runBlocking { WifiPage.apply(router, changes) } }
        }
        assertTrue(router.submits.isEmpty())
    }

    @Test
    fun `switching off sends the form with the access flag`() = runBlocking {
        val router = FakeW8961n()
        TpLinkW8961nFirmware(router, setOf(Capability.WIFI_TOGGLE)).setWifiEnabled(null, false)
        val fields = router.submits.single().fields.toMap()
        assertEquals("0", fields["wlan_APenable"])
        assertEquals("1", fields["AccessFlag"])
        assertEquals("ExampleNet", fields["ESSID"])
    }

    @Test
    fun `switching on sends only the switch, as the page does while off`() = runBlocking {
        val router = FakeW8961n().apply { pages[WifiPage.PAGE] = Fixtures.WLAN_OFF }
        TpLinkW8961nFirmware(router, setOf(Capability.WIFI_TOGGLE)).setWifiEnabled(null, true)
        assertEquals(listOf("AccessFlag" to "1", "wlan_APenable" to "1"), router.submits.single().fields)
    }

    @Test
    fun `while off the page offers only the switch`() = runBlocking {
        val router = FakeW8961n().apply { pages[WifiPage.PAGE] = Fixtures.WLAN_OFF }
        val page = WifiPage.read(router)
        assertEquals(listOf(WifiPage.ENABLED, "off"), page.fields.map { it.key })
        assertThrows(InvalidSettingException::class.java) {
            runBlocking { WifiPage.apply(router, mapOf(WifiPage.ENABLED to "true", WifiPage.SSID to "Other Net")) }
        }
        assertTrue(router.submits.isEmpty())
        WifiPage.apply(router, mapOf(WifiPage.ENABLED to "true"))
        assertEquals(listOf("AccessFlag" to "1", "wlan_APenable" to "1"), router.submits.single().fields)
    }

    @Test
    fun `switching to the state it is in sends nothing`() = runBlocking {
        val router = FakeW8961n()
        TpLinkW8961nFirmware(router, setOf(Capability.WIFI_TOGGLE)).setWifiEnabled(null, true)
        assertTrue(router.submits.isEmpty())
    }
}

class TpLinkW8961nFirmwareTest {
    @Test
    fun `reboot restarts and never restores factory defaults`() = runBlocking {
        val router = FakeW8961n()
        TpLinkW8961nFirmware(router, setOf(Capability.REBOOT)).reboot()
        val sent = router.submits.single()
        assertEquals("/Forms/tools_system_1", sent.action)
        assertEquals(listOf("restoreFlag" to "0"), sent.fields)
    }

    @Test
    fun `status combines the status and Wi-Fi pages`() = runBlocking {
        val status = TpLinkW8961nFirmware(FakeW8961n(), emptySet()).getStatus()
        assertEquals("ExampleNet", status.wifiRadios.single().ssid)
        assertEquals("203.0.113.25", status.wanIpv4)
    }

    @Test
    fun `status survives a Wi-Fi page it can't read`() = runBlocking {
        val router = FakeW8961n().apply { pages[WifiPage.PAGE] = "<html></html>" }
        val status = TpLinkW8961nFirmware(router, emptySet()).getStatus()
        assertTrue(status.wifiRadios.isEmpty())
        assertEquals("3.2.0 Build 210914 Rel.24052", status.firmwareVersion)
    }

    @Test
    fun `offers the Wi-Fi page`(): Unit = runBlocking {
        val firmware = TpLinkW8961nFirmware(FakeW8961n(), emptySet())
        assertEquals(listOf("wifi"), firmware.listSettingsPages().map { it.id })
        assertThrows(InvalidSettingException::class.java) { runBlocking { firmware.readSettings("nope") } }
    }

    @Test
    fun `the factory id is stable`() {
        val factory = TpLinkW8961nExtension().factories.single()
        assertEquals("tplink.w8961n.web", factory.id)
        assertNull(factory.capabilities.firstOrNull { it == Capability.CLIENT_ACTIONS })
    }
}
