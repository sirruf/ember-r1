package io.github.sirruf.ember.wifi

enum class WifiSecurity { Open, Wep, Wpa, Sae }

data class WifiCredentials(val ssid: String, val password: String?, val security: WifiSecurity, val hidden: Boolean = false)

/**
 * The common Wi-Fi QR (ZXing / iOS / Android share): `WIFI:T:WPA;S:<ssid>;P:<password>;H:true;;`
 * Fields in any order; `\` escapes `\ ; , : "`. T: WPA (also WPA2/WPA3 → WPA), SAE, WEP, nopass or empty.
 */
object WifiQr {
    fun parse(raw: String): WifiCredentials? {
        val text = raw.trim()
        if (!text.startsWith("WIFI:", ignoreCase = true)) return null
        val fields = mutableMapOf<String, String>()
        var i = 5
        while (i < text.length) {
            val colon = text.indexOf(':', i)
            if (colon < 0) break
            val key = text.substring(i, colon).uppercase()
            val value = StringBuilder()
            var j = colon + 1
            while (j < text.length && text[j] != ';') {
                if (text[j] == '\\' && j + 1 < text.length) j++
                value.append(text[j]); j++
            }
            if (key.isNotEmpty()) fields[key] = value.toString()
            i = j + 1
            if (i < text.length && text[i] == ';') break // ";;" ends the record
        }
        val ssid = fields["S"]?.let(::unquote)?.takeIf { it.isNotEmpty() && it.length <= 32 } ?: return null
        val type = fields["T"]?.uppercase().orEmpty()
        val password = fields["P"]?.let(::unquote)?.takeIf { it.isNotEmpty() }
        val security = when {
            type == "SAE" || type == "WPA3" -> WifiSecurity.Sae
            type.startsWith("WPA") -> WifiSecurity.Wpa
            type == "WEP" -> WifiSecurity.Wep
            type == "NOPASS" || (type.isEmpty() && password == null) -> WifiSecurity.Open
            type.isEmpty() -> WifiSecurity.Wpa
            else -> return null
        }
        if (security != WifiSecurity.Open && password == null) return null
        if (security == WifiSecurity.Wpa || security == WifiSecurity.Sae) {
            if (password!!.length !in 8..63) return null
        }
        return WifiCredentials(ssid, if (security == WifiSecurity.Open) null else password, security,
            fields["H"].equals("true", ignoreCase = true))
    }

    private fun unquote(s: String) = if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) s.substring(1, s.length - 1) else s
}
