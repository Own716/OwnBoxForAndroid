package io.nekohasekai.sagernet.widget;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ProfileNameFitterTest {
    // Count UTF-16 units to exercise cuts inside surrogate pairs as well as real field boundaries.
    private static final ProfileNameFitter.Width WIDTHS = new ProfileNameFitter.Width() {
        public float measure(String text) { return text.length(); }
        public int prefix(String text, float width) { return Math.min(text.length(), (int) width); }
    };

    private String fit(ProfileNameFitter.Index index, String name, int width) {
        return ProfileNameFitter.fit(name, index.hint(name), width, WIDTHS);
    }

    @Test public void narrowCardsKeepTheWholeNodeNumberAndWideCardsKeepTheOriginal() {
        ProfileNameFitter.Index index = new ProfileNameFitter.Index();
        String a = "🇸🇬新加坡高速01|CTCUCM|0.8x";
        String b = "🇸🇬新加坡高速02|CTCUCM|0.8x";
        index.add(a);
        index.add(b);
        for (int width = 3; width <= b.length(); width++) {
            String first = fit(index, a, width);
            String second = fit(index, b, width);
            assertTrue(first.contains("01") && second.contains("02"));
            assertTrue(first.length() <= width && second.length() <= width);
            if (second.charAt(0) == b.charAt(0)) assertTrue(second.startsWith("🇸🇬"));
        }
        assertEquals(b, fit(index, b, b.length()));
    }

    @Test public void preserveDifferingTransportOrMultiplierWhenNumbersAreIdentical() {
        ProfileNameFitter.Index index = new ProfileNameFitter.Index();
        String a = "香港超级高速入口10|IEPL|0.8x";
        String b = "香港超级高速入口10|BGP|0.8x";
        index.add(a);
        index.add(b);
        assertTrue(fit(index, a, 12).contains("10|IEPL"));
        assertTrue(fit(index, b, 12).contains("10|BGP"));
        String c = "香港超级高速入口10|BGP|1.5x";
        index.add(c);
        assertTrue(fit(index, b, 12).contains("0.8x"));
        assertTrue(fit(index, c, 12).contains("1.5x"));
        index.add(c);
        index.remove(c);
        assertTrue(fit(index, b, 12).contains("0.8x"));
        index.remove(c);
        assertTrue(fit(index, b, 12).contains("10|BGP"));
    }

    @Test public void aLeadingEllipsisOrSeparatorNeverCrowdsOutTheNumber() {
        ProfileNameFitter.Index index = new ProfileNameFitter.Index();
        for (String route : new String[]{"A", "B"}) index.add("香港高速专线01|" + route);
        assertEquals("01|A", fit(index, "香港高速专线01|A", 4));
        assertEquals("01B", fit(index, "香港高速专线01|B", 3));

        String name = "🇸🇬新加坡高速02|BGP|0.8x";
        index.add(name);
        index.add("🇸🇬新加坡高速02|BGP|1.5x");
        assertEquals("02…0.8x", fit(index, name, 7));
        assertEquals("…02…0.8x", fit(index, name, 8));
    }

    @Test public void addressesAndUnrelatedPlainLabelsKeepStaticPlatformEllipsis() {
        ProfileNameFitter.Index index = new ProfileNameFitter.Index();
        for (String raw : new String[]{"[2001:db8:abcd::12]:443", "::1", "10.0.0.12:8080",
                "edge12.example.org:443", "Unnumbered server", "未命名节点"}) {
            assertEquals(raw, fit(index, raw, 2));
        }
    }

    @Test public void tabsDoNotShareHintsAndNamesAreNeverRewrittenInTheIndex() {
        ProfileNameFitter.Index first = new ProfileNameFitter.Index();
        ProfileNameFitter.Index second = new ProfileNameFitter.Index();
        String name = "JP Alpha 032 | 1.2x";
        first.add(name);
        first.add("JP Alpha 031 | 1.2x");
        second.add(name);
        assertEquals(11, first.hint(name));
        assertEquals(0, second.hint(name));
        assertTrue(fit(first, name, 7).contains("032"));
        assertEquals(11, first.hint(name));
    }
}
