package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.Capability
import dev.routerhub.api.ConnectedClient
import dev.routerhub.api.ConnectionConfig
import dev.routerhub.api.DslStats
import dev.routerhub.api.FirmwareTimeoutException
import dev.routerhub.api.InvalidConfigurationException
import dev.routerhub.api.InvalidSettingException
import dev.routerhub.api.Protocol
import dev.routerhub.api.RouterException
import dev.routerhub.api.RouterExtension
import dev.routerhub.api.RouterFirmware
import dev.routerhub.api.RouterFirmwareFactory
import dev.routerhub.api.RouterStatus
import dev.routerhub.api.RouterUnreachableException
import dev.routerhub.api.SettingsPage
import dev.routerhub.api.SettingsPageInfo

/** Entry point named in AndroidManifest.xml. Must keep a public no-arg constructor. */
class TpLinkW8961nExtension : RouterExtension {
    override val factories: List<RouterFirmwareFactory> = listOf(TpLinkW8961nFactory())
}

/**
 * The TD-W8961N ADSL2+ modem router with TP-Link's MediaTek (TrendChip) web interface: the login at
 * `/login_security.html`, pages under `/status/`, `/basic/`, `/advanced/` and `/maintenance/`, and forms
 * posted to `/Forms/`. Verified on firmware 3.2.0 Build 210914 Rel.24052 (DSL chip MT7550).
 */
internal class TpLinkW8961nFactory : RouterFirmwareFactory {
    override val id = "tplink.w8961n.web"
    override val displayName = "TD-W8961N"
    override val vendor = "TP-Link"
    override val protocol = Protocol.WEB
    override val capabilities = setOf(
        Capability.STATUS,
        Capability.DSL_STATS,
        Capability.CONNECTED_CLIENTS,
        Capability.REBOOT,
        Capability.WIFI_TOGGLE,
        Capability.SETTINGS,
    )

    override fun create(config: ConnectionConfig): RouterFirmware {
        val web = config as? ConnectionConfig.Web
            ?: throw InvalidConfigurationException("$displayName is managed over HTTP, got ${config.protocol}")
        return TpLinkW8961nFirmware(W8961nHttpClient(web), capabilities) { (it as? W8961nHttpClient)?.close() }
    }
}

internal class TpLinkW8961nFirmware(
    private val api: W8961nApi,
    override val capabilities: Set<Capability>,
    private val release: (W8961nApi) -> Unit = {},
) : RouterFirmware {
    override suspend fun login() = api.login()

    override suspend fun getStatus(): RouterStatus {
        val status = api.page(W8961nPages.STATUS_PAGE)
        // The status page doesn't say whether Wi-Fi is on; the Wi-Fi page does. Not worth failing over.
        val wifi = try {
            WifiPage.state(WifiPage.form(api))
        } catch (_: RouterException) {
            null
        }
        return W8961nPages.status(status, wifi)
    }

    override suspend fun getDslStats(): DslStats = W8961nPages.dsl(api.page(W8961nPages.STATUS_PAGE))

    override suspend fun getConnectedClients(): List<ConnectedClient> {
        val dhcp = api.page(W8961nPages.DHCP_PAGE)
        // Only tells wired from Wi-Fi apart; the list is still worth having without it.
        val status = try {
            api.page(W8961nPages.STATUS_PAGE)
        } catch (_: RouterException) {
            null
        }
        return W8961nPages.clients(dhcp, status)
    }

    override suspend fun listSettingsPages(): List<SettingsPageInfo> = listOf(WifiPage.info)

    override suspend fun readSettings(pageId: String): SettingsPage = when (pageId) {
        WifiPage.info.id -> WifiPage.read(api)
        else -> throw InvalidSettingException("page", "Unknown page: $pageId")
    }

    override suspend fun writeSettings(pageId: String, changes: Map<String, String>) = when (pageId) {
        WifiPage.info.id -> WifiPage.apply(api, changes)
        else -> throw InvalidSettingException("page", "Unknown page: $pageId")
    }

    override suspend fun setWifiEnabled(radioId: String?, enabled: Boolean) = WifiPage.setEnabled(api, enabled)

    /**
     * Maintenance → SysRestart: the form `System_Restore` with `restoreFlag=0`, "current settings".
     * `restoreFlag=1` would reset the router to factory defaults, so the value is fixed here.
     */
    override suspend fun reboot() {
        try {
            api.submit(REBOOT_ACTION, listOf("restoreFlag" to "0"), REBOOT_PAGE)
        } catch (_: FirmwareTimeoutException) {
            // The router may restart before it answers; the request reached it.
        } catch (e: RouterUnreachableException) {
            // A refused connection means the request never got there; a dropped one means it restarted.
            if (e.cause is java.net.ConnectException) throw e
        }
    }

    override suspend fun close() {
        try {
            api.logout()
        } finally {
            release(api)
        }
    }

    internal companion object {
        const val REBOOT_ACTION = "/Forms/tools_system_1"
        const val REBOOT_PAGE = "maintenance/tools_system.htm"
    }
}
