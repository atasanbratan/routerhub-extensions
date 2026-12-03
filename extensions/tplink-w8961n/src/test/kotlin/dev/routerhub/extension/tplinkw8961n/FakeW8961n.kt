package dev.routerhub.extension.tplinkw8961n

/** Captured pages of a TD-W8961N (3.2.0 Build 210914), with names, addresses and secrets replaced. */
internal object Fixtures {
    private fun load(name: String): String =
        Fixtures::class.java.getResourceAsStream("/w8961n/$name")?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: error("Missing fixture $name")

    val STATUS by lazy { load("status_deviceinfo.htm") }
    val DHCP by lazy { load("home_dhcplist.htm") }
    val WLAN by lazy { load("home_wlan.htm") }
    val LOGIN by lazy { load("login_security.html") }

    /** The Wi-Fi page as it comes when the Access Point switch is off. */
    val WLAN_OFF by lazy {
        WLAN.replace("""NAME="wlan_APenable" VALUE="1" CHECKED""", """NAME="wlan_APenable" VALUE="1"""")
            .replace("""NAME="wlan_APenable" VALUE="0"""", """NAME="wlan_APenable" VALUE="0" CHECKED""")
    }

    /** The Wi-Fi page with the network open, as the router draws it then (no WPA fields). */
    val WLAN_OPEN by lazy {
        WLAN.replace("<OPTION SELECTED>WPA2-PSK", "<OPTION>WPA2-PSK").replace("<OPTION>Disabled", "<OPTION SELECTED>Disabled")
            .replace(Regex("""<SELECT NAME="TKIP_Selection"[\s\S]*?</SELECT>"""), "")
            .replace(Regex("""<INPUT TYPE="TEXT" NAME="PreSharedKey"[^>]*>"""), "")
    }
}

/** Answers pages from fixtures and records every form posted, without sending anything anywhere. */
internal class FakeW8961n(
    val pages: MutableMap<String, String> = mutableMapOf(
        W8961nPages.STATUS_PAGE to Fixtures.STATUS,
        W8961nPages.DHCP_PAGE to Fixtures.DHCP,
        WifiPage.PAGE to Fixtures.WLAN,
    ),
) : W8961nApi {
    data class Submit(val action: String, val fields: List<Pair<String, String>>, val fromPage: String)

    val submits = mutableListOf<Submit>()
    var loggedOut = false

    override suspend fun login() = Unit

    override suspend fun page(path: String): String = pages[path] ?: error("Unexpected page $path")

    override suspend fun submit(action: String, fields: List<Pair<String, String>>, fromPage: String): String {
        submits += Submit(action, fields, fromPage)
        return ""
    }

    override suspend fun logout() {
        loggedOut = true
    }
}
