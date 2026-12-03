package dev.routerhub.extension.tplinkw8961n

import dev.routerhub.api.ChoiceOption
import dev.routerhub.api.InvalidSettingException
import dev.routerhub.api.SettingField
import dev.routerhub.api.SettingsGroup
import dev.routerhub.api.SettingsPage
import dev.routerhub.api.SettingsPageInfo

/** What the router screen shows of Wi-Fi. */
internal data class WifiState(val enabled: Boolean, val ssid: String?)

/**
 * `basic/home_wlan.htm`, the form `WLAN` posted to `/Forms/home_wlan_1`. The page's script does three
 * different things with that one form, and we copy each:
 *  - **Save** sends every field with `wlanWEBFlag=0`.
 *  - **The Access Point switch** sets `AccessFlag=1` and sends the form at once. While Wi-Fi is off,
 *    the script disables every field but `wlan_APenable` and `AccessFlag`, so only those two go.
 *  - **Changing the security type** re-sends the form with `wlanWEBFlag=1` so the router redraws the
 *    page for that type. We don't do that: we only switch between the WPA-PSK types, whose fields the
 *    page already has.
 *
 * Fields: `wlan_APenable` 1 or 0, `Channel_ID` the channel as 8 hex digits (0 is Auto), `ESSID`,
 * `ESSID_HIDE_Selection` 0 broadcast or 1 hidden, `WEP_Selection` the security type by its label,
 * `TKIP_Selection` the cipher by its label, `PreSharedKey` the password.
 */
internal object WifiPage {
    const val ENABLED = "enabled"
    const val SSID = "ssid"
    const val HIDDEN = "hidden"
    const val CHANNEL = "channel"
    const val SECURITY = "security"
    const val PASSWORD = "password"

    const val PAGE = "basic/home_wlan.htm"
    private const val FORM = "WLAN"

    const val WPA2 = "WPA2-PSK"
    const val WPA_WPA2 = "WPA-PSK/WPA2-PSK"
    const val OPEN = "Disabled"
    const val OTHER = "other"

    private val SSID_OFF_FIELDS = setOf("wlan_APenable", "AccessFlag", "WLSSIDIndex", "wlanWEBFlag", "wlan_PerSSIDenable")

    const val RESTART_WARNING =
        "Applying restarts Wi-Fi. Wireless devices disconnect for a few seconds, including this phone if it is connected over Wi-Fi."

    val info = SettingsPageInfo("wifi", "Wi-Fi", SettingsGroup.WIRELESS, "Network name, password and channel")

    suspend fun form(api: W8961nApi): HtmlForm = HtmlForm.parse(api.page(PAGE), FORM)

    fun state(form: HtmlForm) = WifiState(form["wlan_APenable"] == "1", form["ESSID"]?.ifEmpty { null })

    /** The security as offered here: one of the WPA-PSK types, open, or anything else as [OTHER]. */
    fun security(form: HtmlForm): String = when (val type = form["WEP_Selection"]) {
        WPA2, WPA_WPA2, OPEN -> type
        else -> OTHER
    }

    /** The page can change the password only while it shows the WPA-PSK fields. */
    private fun hasPsk(form: HtmlForm) = form.has("PreSharedKey") && form.has("TKIP_Selection")

    private fun channels(form: HtmlForm) =
        form.options["Channel_ID"].orEmpty().map { ChoiceOption(it.value, it.label.toIntOrNull()?.toString() ?: it.label) }

    fun read(form: HtmlForm): SettingsPage {
        val state = state(form)
        val toggle = SettingField.Toggle(ENABLED, "Wi-Fi", state.enabled, "Turning it off disconnects every wireless device")
        if (!state.enabled) {
            return SettingsPage(info, listOf(toggle, SettingField.Info("off", "Wi-Fi is off", "Turn it on to see and change its settings")))
        }
        if (form["wlan_PerSSIDenable"] == "0") {
            return SettingsPage(
                info,
                listOf(toggle, SettingField.Info("ssid-off", "The network is switched off", "Its SSID switch is off on the router's Wi-Fi page")),
            )
        }
        val security = security(form)
        val securityOptions = buildList {
            add(ChoiceOption(WPA2, "WPA2-PSK (AES)"))
            add(ChoiceOption(WPA_WPA2, "WPA/WPA2-PSK"))
            when (security) {
                OPEN -> add(ChoiceOption(OPEN, "None (open network)"))
                OTHER -> add(ChoiceOption(OTHER, "Other (as set on the router)"))
            }
        }
        return SettingsPage(
            info,
            listOf(
                toggle,
                SettingField.Text(SSID, "Network name (SSID)", form["ESSID"].orEmpty(), maxLength = 32),
                SettingField.Toggle(HIDDEN, "Hide network name", form["ESSID_HIDE_Selection"] == "1", "Devices must type the name to join"),
                SettingField.Choice(CHANNEL, "Channel", form["Channel_ID"].orEmpty(), channels(form)),
                SettingField.Choice(SECURITY, "Security", security, securityOptions),
                SettingField.Secret(PASSWORD, "Wi-Fi password", "Leave empty to keep the current password", minLength = 8, maxLength = 64, requiresConfirmation = true),
            ),
            applyWarning = RESTART_WARNING,
        )
    }

    suspend fun read(api: W8961nApi): SettingsPage = read(form(api))

    /** The fields to post for [changes], validated first; null when nothing would change. */
    fun saveFields(form: HtmlForm, changes: Map<String, String>): List<Pair<String, String>>? {
        val state = state(form)
        val enabled = changes[ENABLED]?.let { it == "true" } ?: state.enabled
        val others = changes.keys - ENABLED
        if (!state.enabled || !enabled || form["wlan_PerSSIDenable"] == "0") {
            // The switch alone: the page has nothing else to change while Wi-Fi or the network is off.
            if (others.any { key -> changes[key].orEmpty().isNotEmpty() && changes[key] != current(form, key) }) {
                throw InvalidSettingException(others.first(), "Turn Wi-Fi on and apply that first, then change its settings")
            }
            return if (enabled == state.enabled) null else switchFields(form, enabled)
        }

        val updates = mutableMapOf<String, String>()
        changes[SSID]?.takeIf { it != form["ESSID"] }?.let { updates["ESSID"] = ssid(SSID, it) }
        changes[HIDDEN]?.let { if (it == "true") "1" else "0" }?.takeIf { it != form["ESSID_HIDE_Selection"] }?.let {
            if (form.radios["ESSID_HIDE_Selection"]?.contains(it) != true) throw InvalidSettingException(HIDDEN, "The router's page can't hide the name")
            updates["ESSID_HIDE_Selection"] = it
        }
        changes[CHANNEL]?.trim()?.takeIf { it != form["Channel_ID"] }?.let { channel ->
            if (form.options["Channel_ID"].orEmpty().none { it.value == channel }) {
                throw InvalidSettingException(CHANNEL, "Channel $channel isn't offered in the router's region")
            }
            updates["Channel_ID"] = channel
        }

        val current = security(form)
        val choice = changes[SECURITY] ?: current
        val typed = changes[PASSWORD].orEmpty()
        if (choice != current) {
            // As on the other routers: never quietly turn a protected network into an open one.
            if (choice == OPEN) {
                throw InvalidSettingException(SECURITY, "Refusing to remove the Wi-Fi password: anyone nearby could join. Use the router's own page if you really want that")
            }
            if (choice !in listOf(WPA2, WPA_WPA2)) throw InvalidSettingException(SECURITY, "Unknown security")
            if (!hasPsk(form)) {
                throw InvalidSettingException(SECURITY, "Switch the router to WPA2-PSK on its own Wi-Fi page once; after that it can be changed here")
            }
            if (form.options["WEP_Selection"].orEmpty().none { it.value == choice }) throw InvalidSettingException(SECURITY, "The router doesn't offer $choice")
            updates["WEP_Selection"] = choice
            // WPA2 with AES only; the mixed type with both ciphers, so older devices can join.
            val cipher = if (choice == WPA2) "AES" else "TKIP/AES"
            if (form.options["TKIP_Selection"].orEmpty().any { it.value == cipher }) updates["TKIP_Selection"] = cipher
        }
        if (typed.isNotEmpty()) {
            if (!hasPsk(form) || choice !in listOf(WPA2, WPA_WPA2)) {
                throw InvalidSettingException(SECURITY, "Choose WPA2-PSK to set a password here")
            }
            updates["PreSharedKey"] = wpaPassphrase(PASSWORD, typed)
        }

        if (updates.isEmpty() && enabled == state.enabled) return null
        return asBrowserSends(form, form.with(updates + mapOf("wlanWEBFlag" to "0", "AccessFlag" to "0").filterKeys(form::has)))
    }

    /**
     * The page's script disables the extension channel in 802.11n (`WirelessMode` from the fourth
     * option) at 40 MHz or Auto width when the channel is in the lower five or the upper four options,
     * where only one side is possible, so a browser doesn't send it then.
     */
    fun asBrowserSends(form: HtmlForm, fields: List<Pair<String, String>>): List<Pair<String, String>> {
        fun index(name: String) = fields.firstOrNull { it.first == name }?.second
            ?.let { value -> form.options[name].orEmpty().indexOfFirst { it.value == value } } ?: -1
        val channel = index("Channel_ID")
        val locked = index("WirelessMode") >= 3 && index("WLANChannelBandwidth") > 0 && (channel in 0..4 || channel >= 8)
        return if (locked) fields.filter { it.first != "WLANExtensionChannel" } else fields
    }

    /** The value a change of [key] would be compared with, so an unchanged field doesn't count as a change. */
    private fun current(form: HtmlForm, key: String): String? = when (key) {
        SSID -> form["ESSID"]
        HIDDEN -> if (form["ESSID_HIDE_Selection"] == "1") "true" else "false"
        CHANNEL -> form["Channel_ID"]
        SECURITY -> security(form)
        else -> null
    }

    /** What the Access Point switch sends: the whole form with `AccessFlag=1`, or only the two fields while off. */
    fun switchFields(form: HtmlForm, enabled: Boolean): List<Pair<String, String>> {
        val value = if (enabled) "1" else "0"
        if (form.radios["wlan_APenable"]?.contains(value) != true) throw InvalidSettingException(ENABLED, "The router's page has no Wi-Fi switch")
        val fields = form.with(mapOf("wlan_APenable" to value, "AccessFlag" to "1").filterKeys(form::has))
        return when {
            !state(form).enabled -> listOf("AccessFlag" to "1", "wlan_APenable" to value)
            // With the network's own switch off, the script leaves only these fields enabled.
            form["wlan_PerSSIDenable"] == "0" -> fields.filter { it.first in SSID_OFF_FIELDS }
            else -> asBrowserSends(form, fields)
        }
    }

    suspend fun apply(api: W8961nApi, changes: Map<String, String>) {
        val form = form(api)
        val fields = saveFields(form, changes) ?: return
        api.submit(form.action, fields, PAGE)
    }

    /** The Wi-Fi switch of the router screen; the router has one radio. */
    suspend fun setEnabled(api: W8961nApi, enabled: Boolean) {
        val form = form(api)
        if (state(form).enabled == enabled) return
        api.submit(form.action, switchFields(form, enabled), PAGE)
    }

    /** The page refuses quotes and backslashes and anything beyond Latin-1, and the router stores 32 bytes. */
    fun ssid(key: String, value: String): String {
        if (value.isEmpty()) throw InvalidSettingException(key, "The network name can't be empty")
        if ('"' in value || '\\' in value) throw InvalidSettingException(key, "The router doesn't accept quotation marks or \\ in the network name")
        if (value.any { it.code > 0x7E || it.code < 0x20 }) throw InvalidSettingException(key, "Use letters, digits and symbols from the English keyboard")
        if (value.length > 32) throw InvalidSettingException(key, "The network name can be at most 32 characters")
        return value
    }

    /**
     * WPA pre-shared key: 8 to 63 printable ASCII characters, or exactly 64 hexadecimal digits. The
     * router keeps quotation marks escaped and counts each as six, so they are refused here.
     */
    fun wpaPassphrase(key: String, value: String): String {
        val valid = when (value.length) {
            in 8..63 -> value.all { it.code in 0x20..0x7E }
            64 -> value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            else -> false
        }
        if (!valid) throw InvalidSettingException(key, "Use 8 to 63 ASCII characters, or exactly 64 hexadecimal digits")
        if ('"' in value || '\\' in value) throw InvalidSettingException(key, "The router doesn't accept quotation marks or \\ in the password")
        return value
    }
}
