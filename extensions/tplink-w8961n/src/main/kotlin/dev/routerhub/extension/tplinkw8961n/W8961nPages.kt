package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.ConnectedClient
import dev.routerhub.api.ConnectionMedium
import dev.routerhub.api.DslLineState
import dev.routerhub.api.DslStats
import dev.routerhub.api.FirmwareParseException
import dev.routerhub.api.RouterStatus
import dev.routerhub.api.WifiRadio

/**
 * Reads the TD-W8961N's pages, which are server-rendered tables: a label cell, a ":" cell, then the
 * value (or, on the DSL rows, the downstream and the upstream value).
 */
internal object W8961nPages {
    const val STATUS_PAGE = "status/status_deviceinfo.htm"
    const val DHCP_PAGE = "basic/home_dhcplist.htm"

    private val CELL = Regex("""<td\b[^>]*>([\s\S]*?)(?=<td\b|</td>|</tr>|<tr\b|</table>)""", RegexOption.IGNORE_CASE)
    /** A row runs to the next one: the DHCP list never closes its rows. */
    private val ROW = Regex("""<tr\b[^>]*>([\s\S]*?)(?=<tr\b|</table>|$)""", RegexOption.IGNORE_CASE)
    private val TAG = Regex("""<[^>]*>""")
    private val COLON_MAC = Regex("""\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b""")
    private val ANY_MAC = Regex("""^(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}$""")

    fun text(html: String) = HtmlForm.decode(TAG.replace(html, " ")).replace(Regex("""\s+"""), " ").trim()

    /**
     * The values after the label [label] (the text ending a `<font>` or `<div>`, which leaves out the WAN
     * table's headers), skipping the ":"
     * cell and empty cells: one for most rows, the downstream and upstream for the DSL ones.
     */
    fun values(html: String, label: String, count: Int = 1): List<String> {
        val at = Regex(""">\s*${Regex.escape(label)}\s*</(?:font|div)>""", RegexOption.IGNORE_CASE).find(html) ?: return emptyList()
        return CELL.findAll(html, at.range.last).map { text(it.groupValues[1]) }
            .filter { it.isNotEmpty() && it != ":" }
            .take(count).toList()
    }

    fun value(html: String, label: String): String? = values(html, label).firstOrNull()?.takeIf { it != "N/A" }

    /** One row of the WAN table: a PVC and what runs on it. */
    data class Wan(val name: String, val vpiVci: String, val ip: String?, val gateway: String?, val dns: String?, val encapsulation: String, val up: Boolean)

    fun wans(html: String): List<Wan> = ROW.findAll(html).mapNotNull { row ->
        val cells = CELL.findAll(row.groupValues[1]).map { text(it.groupValues[1]) }.toList()
        if (cells.size < 8 || !cells[0].matches(Regex("""PVC\d+"""))) return@mapNotNull null
        fun known(value: String) = value.takeIf { it.isNotEmpty() && it != "N/A" && it != "0.0.0.0" }
        Wan(cells[0], cells[1], known(cells[2]), known(cells[4]), known(cells[5]), cells[6], cells[7].equals("Up", ignoreCase = true))
    }.toList()

    /** The connection to the internet: the first PVC that has an address. */
    fun internet(html: String): Wan? = wans(html).firstOrNull { it.ip != null }

    /** `status/status_deviceinfo.htm`, plus the Wi-Fi state read from the Wi-Fi page when there is one. */
    fun status(html: String, wifi: WifiState?): RouterStatus {
        val firmware = value(html, "Firmware Version") ?: throw FirmwareParseException("The status page has no firmware version")
        val internet = internet(html)
        return RouterStatus(
            model = MODEL,
            firmwareVersion = firmware,
            wanIpv4 = internet?.ip,
            wanConnected = internet?.up == true,
            wifiRadios = listOfNotNull(wifi?.let { WifiRadio(RADIO, dev.routerhub.api.WifiBand.GHZ_2_4, it.enabled, it.ssid) }),
            extras = buildMap {
                value(html, "IP Address")?.let { put("LAN address", it) }
                value(html, "DHCP Server")?.let { put("DHCP server", it) }
                internet?.let { wan ->
                    put("Connection", "${wan.encapsulation} on ${wan.name} (${wan.vpiVci})")
                    wan.gateway?.let { put("Gateway", it) }
                    wan.dns?.let { put("DNS servers", it) }
                }
                value(html, "Line State")?.let { put("DSL line", it) }
            },
        )
    }

    /** The ADSL part of the status page. */
    fun dsl(html: String): DslStats {
        val state = value(html, "Line State") ?: throw FirmwareParseException("The status page has no DSL line state")
        fun pair(label: String) = values(html, label, 2).map { it.substringBefore(' ').toDoubleOrNull() }
        val rate = pair("Data Rate")
        val max = pair("Max Rate")
        val snr = pair("SNR Margin")
        val attenuation = pair("Line Attenuation")
        return DslStats(
            lineState = lineState(state),
            downstreamKbps = rate.getOrNull(0)?.toInt() ?: 0,
            upstreamKbps = rate.getOrNull(1)?.toInt() ?: 0,
            attainableDownstreamKbps = max.getOrNull(0)?.toInt(),
            attainableUpstreamKbps = max.getOrNull(1)?.toInt(),
            snrMarginDownDb = snr.getOrNull(0),
            snrMarginUpDb = snr.getOrNull(1),
            attenuationDownDb = attenuation.getOrNull(0),
            attenuationUpDb = attenuation.getOrNull(1),
            modulation = value(html, "Modulation")?.replace("ADSL2 PLUS", "ADSL2+"),
        )
    }

    fun lineState(text: String): DslLineState {
        val state = text.lowercase()
        return when {
            "showtime" in state -> DslLineState.SHOWTIME
            "down" in state || "not" in state -> DslLineState.DOWN
            listOf("train", "init", "handshake", "activat", "wait").any { it in state } -> DslLineState.TRAINING
            else -> DslLineState.UNKNOWN
        }
    }

    /** The MACs in the status page's list of connected Wi-Fi devices. */
    fun wirelessMacs(html: String): Set<String> {
        val start = html.indexOf("WirelessClientNum").takeIf { it >= 0 } ?: return emptySet()
        val end = html.indexOf("</table>", start).takeIf { it >= 0 } ?: html.length
        return COLON_MAC.findAll(html.substring(start, end)).map { mac(it.value) }.toSet()
    }

    /**
     * `basic/home_dhcplist.htm` (host name, address, MAC, lease left) for the devices with a lease,
     * marked wired or Wi-Fi by the status page's station list. A Wi-Fi device without a lease (a fixed
     * address) is still listed, without an address.
     */
    fun clients(dhcpHtml: String, statusHtml: String?): List<ConnectedClient> {
        val wireless = statusHtml?.let(::wirelessMacs)
        val leased = ROW.findAll(dhcpHtml).mapNotNull { row ->
            val cells = CELL.findAll(row.groupValues[1]).map { text(it.groupValues[1]) }.toList()
            val mac = cells.getOrNull(2)?.takeIf { ANY_MAC.matches(it) } ?: return@mapNotNull null
            mac(mac) to ConnectedClient(
                macAddress = mac(mac),
                ipAddress = cells[1].ifBlank { null },
                hostname = cells[0].ifBlank { null },
            )
        }.toMap()
        fun medium(mac: String) = when {
            wireless == null -> ConnectionMedium.UNKNOWN
            mac in wireless -> ConnectionMedium.WIRELESS
            else -> ConnectionMedium.WIRED
        }
        val withoutLease = wireless.orEmpty().filter { it !in leased }.map { ConnectedClient(macAddress = it) }
        return (leased.values + withoutLease).map { it.copy(medium = medium(it.macAddress)) }
    }

    /** "DC-6A-E7-4C-07-E9" as "dc:6a:e7:4c:07:e9". */
    fun mac(text: String) = text.trim().replace('-', ':').lowercase()

    private val TIPS = Regex("""NAME="tipsFlag"\s+VALUE="(\d+)"""", RegexOption.IGNORE_CASE)
    private val TIME = Regex("""NAME="timevalue"\s+VALUE="(\d+)"""", RegexOption.IGNORE_CASE)

    /** On the login page after too many wrong passwords: how many seconds until it takes one again. */
    fun loginLockSeconds(loginPage: String): Int? {
        if (TIPS.find(loginPage)?.groupValues?.get(1) != "2") return null
        return TIME.find(loginPage)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    const val MODEL = "TD-W8961N"
    const val RADIO = "wlan0"
}
