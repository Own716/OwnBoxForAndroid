package io.nekohasekai.sagernet.widget

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class HomeExitLabelTest {
    @Test fun visibleAddressKeepsFlagCodeAndAddress() {
        assertEquals("🇩🇪 DE 203.0.113.42", homeExitLabel("203.0.113.42", "de", true, false, "Connected", Locale.US))
    }

    @Test fun bothPrivacyControlsApplyToCachedAndPartialResults() {
        for ((show, hide) in listOf(false to false, false to true, true to true)) {
            for (ip in listOf("203.0.113.42", "2001:db8::42", "")) {
                assertEquals("🇩🇪 Germany", homeExitLabel(ip, "DE", show, hide, "Connected", Locale.US))
                assertEquals("🇩🇪 德国", homeExitLabel(ip, "DE", show, hide, "已连接", Locale.CHINA))
                for (code in listOf("", "XX", "ZZ", ip, "a2")) {
                    assertEquals("Connected", homeExitLabel(ip, code, show, hide, "Connected", Locale.US))
                }
            }
        }
    }
}
