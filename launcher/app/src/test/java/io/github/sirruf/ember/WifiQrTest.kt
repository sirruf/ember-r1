package io.github.sirruf.ember

import io.github.sirruf.ember.wifi.WifiController
import io.github.sirruf.ember.wifi.WifiCredentials
import io.github.sirruf.ember.wifi.WifiQr
import io.github.sirruf.ember.wifi.WifiSecurity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WifiQrTest {
    @Test fun `plain WPA`() = assertEquals(
        WifiCredentials("Home", "secret123", WifiSecurity.Wpa),
        WifiQr.parse("WIFI:T:WPA;S:Home;P:secret123;;"),
    )

    @Test fun `fields in any order, hidden, lower-case prefix`() = assertEquals(
        WifiCredentials("Office 5G", "pass word!", WifiSecurity.Wpa, hidden = true),
        WifiQr.parse("wifi:S:Office 5G;H:true;P:pass word!;T:WPA2;;"),
    )

    @Test fun `escaped separators in ssid and password`() = assertEquals(
        WifiCredentials("a;b,c:d", "p\\a;ss:wd", WifiSecurity.Wpa),
        WifiQr.parse("""WIFI:T:WPA;S:a\;b\,c\:d;P:p\\a\;ss\:wd;;"""),
    )

    @Test fun `quoted values`() = assertEquals(
        WifiCredentials("Cafe", "12345678", WifiSecurity.Wpa),
        WifiQr.parse("WIFI:T:WPA;S:\"Cafe\";P:\"12345678\";;"),
    )

    @Test fun `open, WPA3 and WEP`() {
        assertEquals(WifiCredentials("Free", null, WifiSecurity.Open), WifiQr.parse("WIFI:T:nopass;S:Free;;"))
        assertEquals(WifiCredentials("Free", null, WifiSecurity.Open), WifiQr.parse("WIFI:S:Free;;"))
        assertEquals(WifiSecurity.Sae, WifiQr.parse("WIFI:T:SAE;S:New;P:longenough;;")!!.security)
        assertEquals(WifiSecurity.Wep, WifiQr.parse("WIFI:T:WEP;S:Old;P:abcde;;")!!.security)
    }

    @Test fun `rejects what is not a usable network`() {
        assertNull(WifiQr.parse("""{"v":2,"code":"R1P-AAAAA-BBBBB"}""")) // pairing QR
        assertNull(WifiQr.parse("WIFI:T:WPA;P:secret123;;"))           // no SSID
        assertNull(WifiQr.parse("WIFI:T:WPA;S:Home;;"))                // WPA without password
        assertNull(WifiQr.parse("WIFI:T:WPA;S:Home;P:short;;"))        // WPA password < 8
        assertNull(WifiQr.parse("WIFI:T:EAP;S:Corp;P:secret123;;"))     // enterprise: not supported
    }

    @Test fun `security from scan capabilities`() {
        assertEquals(WifiSecurity.Wpa, WifiController.securityOf("[WPA2-PSK-CCMP][ESS]"))
        assertEquals(WifiSecurity.Wpa, WifiController.securityOf("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals(WifiSecurity.Sae, WifiController.securityOf("[RSN-SAE-CCMP][ESS]"))
        assertEquals(WifiSecurity.Open, WifiController.securityOf("[ESS]"))
    }
}
