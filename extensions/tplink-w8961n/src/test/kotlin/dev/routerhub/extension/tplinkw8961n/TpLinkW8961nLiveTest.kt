package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.ConnectionConfig
import dev.routerhub.api.SettingField
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Reads a real router; changes nothing. Skipped unless ROUTERHUB_LIVE_HOST is set:
 *
 *     ROUTERHUB_LIVE_HOST=192.168.1.1 ROUTERHUB_LIVE_PASS=... ./gradlew :extensions:tplink-w8961n:testDebugUnitTest --tests '*LiveTest*'
 *
 * A wrong password counts toward the router's five-attempt lock. Prints no names or addresses.
 */
class TpLinkW8961nLiveTest {
    private val host: String? = System.getenv("ROUTERHUB_LIVE_HOST")
    private val user = System.getenv("ROUTERHUB_LIVE_USER") ?: "admin"
    private val pass = System.getenv("ROUTERHUB_LIVE_PASS").orEmpty()

    @Test
    fun `reads everything the extension shows`() = runBlocking {
        assumeTrue("ROUTERHUB_LIVE_HOST not set", !host.isNullOrBlank())
        val firmware = TpLinkW8961nFactory().create(ConnectionConfig.Web(host!!, user, pass))
        try {
            firmware.login()
            val status = firmware.getStatus()
            assertNotNull(status.firmwareVersion)
            val dsl = firmware.getDslStats()
            val clients = firmware.getConnectedClients()
            assertTrue(clients.all { it.macAddress.matches(Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}")) })
            val wifi = firmware.readSettings("wifi").fields.associateBy { it.key }
            val channel = wifi[WifiPage.CHANNEL] as? SettingField.Choice
            channel?.let { assertTrue(it.value in it.options.map { option -> option.value }) }
            // The form a save would send back unchanged holds every field the router's own form sends.
            val api = W8961nHttpClient(ConnectionConfig.Web(host, user, pass))
            try {
                api.login()
                val form = WifiPage.form(api)
                assertEquals("/Forms/home_wlan_1", form.action)
                assertTrue(form.has("ESSID") && form.has("wlan_APenable"))
            } finally {
                api.close()
            }
            println("LIVE    ${status.model}, firmware ${status.firmwareVersion}, internet ${status.wanConnected}, Wi-Fi on ${status.wifiRadios.map { it.enabled }}")
            println("LIVE    DSL ${dsl.lineState} ${dsl.downstreamKbps}/${dsl.upstreamKbps} kbps (max ${dsl.attainableDownstreamKbps}/${dsl.attainableUpstreamKbps}), SNR ${dsl.snrMarginDownDb}/${dsl.snrMarginUpDb}")
            println("LIVE    clients ${clients.size}, by medium ${clients.groupingBy { it.medium }.eachCount()}; Wi-Fi page fields ${wifi.keys}")
        } finally {
            firmware.close()
        }
    }
}
