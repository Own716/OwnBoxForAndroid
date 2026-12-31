package io.nekohasekai.sagernet.widget

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class HomeExitLabelTest {
    @Test fun visibleAddressKeepsFlagCodeAndAddress() {
        assertEquals("🇩🇪 DE 203.0.113.42", homeExitLabel("203.0.113.42", "de", true, "Connected", Locale.US))
    }

    @Test fun countryModeNeverLeaksCachedOrPartialResults() {
        for (ip in listOf("203.0.113.42", "2001:db8::42", "")) {
            assertEquals("🇩🇪 Germany", homeExitLabel(ip, "DE", false, "Connected", Locale.US))
            assertEquals("🇩🇪 德国", homeExitLabel(ip, "DE", false, "已连接", Locale.CHINA))
            for (code in listOf("", "XX", "ZZ", ip, "a2")) {
                assertEquals("Connected", homeExitLabel(ip, code, false, "Connected", Locale.US))
            }
        }
    }
}
