package io.nekohasekai.sagernet.widget;

import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Display-only shortening. The source label is also used for search, copy and export. */
public final class ProfileNameFitter {
    private ProfileNameFitter() {}

    private static final String DOTS = "…";
    public static final int LIMIT = 512;
    private static final Pattern HOST = Pattern.compile("[\\w-]+(?:\\.[\\w-]+)+(?::\\d+)?");
    private static final Pattern IPV6 = Pattern.compile("\\[?[\\da-fA-F:.]+(?:%[\\w.-]+)?\\]?(?::\\d+)?");
    private static final Pattern TOKEN = Pattern.compile(
            "[0-9]+(?:\\.[0-9]+)?[xX×倍]|[0-9]+|[a-zA-Z]+|[\\p{L}]+");

    private static boolean address(String name) {
        int colon = name.indexOf(':');
        if (colon >= 0 && colon != name.lastIndexOf(':')) return IPV6.matcher(name).matches();
        return name.indexOf('.') >= 0 && HOST.matcher(name).matches();
    }

    /** Built on the page loader. Only the two lexical neighbours can share the longest prefix. */
    public static final class Index {
        private final TreeMap<String, Integer> counts = new TreeMap<>();

        public void add(String name) {
            if (name.length() <= LIMIT) counts.put(name, counts.getOrDefault(name, 0) + 1);
        }

        public void remove(String name) {
            Integer count = counts.get(name);
            if (count == null) return;
            if (count == 1) counts.remove(name);
            else counts.put(name, count - 1);
        }

        public int hint(String name) {
            if (name.length() > LIMIT || counts.size() < 2) return 0;
            return Math.max(common(name, counts.lowerKey(name)), common(name, counts.higherKey(name)));
        }

        private static int common(String a, String b) {
            if (b == null) return 0;
            int i = 0, n = Math.min(a.length(), b.length());
            while (i < n && a.charAt(i) == b.charAt(i)) i++;
            return i;
        }
    }

    public interface Width {
        float measure(String text);
        int prefix(String text, float width);
    }

    // Never split a surrogate, a flag, an emoji sequence or a combining mark at the cut.
    private static int boundary(String s, int cut) {
        if (cut >= s.length()) return s.length();
        if (cut > 0 && Character.isLowSurrogate(s.charAt(cut))) cut--;
        while (cut > 0) {
            int prev = s.codePointBefore(cut), next = s.codePointAt(cut);
            if (prev != 0x200d && next != 0x200d && next != 0xfe0f &&
                    Character.getType(next) != Character.NON_SPACING_MARK &&
                    !(next >= 0x1f3fb && next <= 0x1f3ff) &&
                    !(prev >= 0x1f1e6 && prev <= 0x1f1ff && next >= 0x1f1e6 && next <= 0x1f1ff)) break;
            cut -= Character.charCount(prev);
        }
        return cut;
    }

    /** Return the original for platform middle ellipsis if there is no useful identifier. */
    public static String fit(String name, int hint, int width, Width paint) {
        if (width <= 0 || name.length() > LIMIT || paint.measure(name) <= width || address(name)) return name;
        // Prefer the field that actually differs. For unrelated names, prefer a node number.
        Matcher parts = TOKEN.matcher(name);
        int start = -1, end = -1, number = -1, numberEnd = -1, multiplier = -1;
        while (parts.find()) {
            boolean numeric = Character.isDigit(name.charAt(parts.start()));
            boolean factor = numeric && !Character.isDigit(name.charAt(parts.end() - 1));
            if (factor && parts.end() == name.length()) multiplier = parts.start();
            if (numeric && !factor && number < 0) {
                number = parts.start();
                numberEnd = parts.end();
            }
            if (hint > 0 && parts.start() <= hint && parts.end() > hint &&
                    (numeric || number >= 0 || (parts.start() > 0 && parts.end() - parts.start() <= 5))) {
                start = parts.start();
                end = parts.end();
            }
        }
        if (start < 0 || (number >= end && end > 0 && paint.measure(name.substring(0, end) + DOTS) <= width)) {
            start = number;
            end = numberEnd;
        }

        if (start < 0 || paint.measure(DOTS) > width) return name;
        String suffix = DOTS;
        if (multiplier > end && end > 0 &&
                paint.measure(name.substring(0, end) + DOTS + name.substring(multiplier)) <= width) {
            suffix += name.substring(multiplier);
        }
        int cut = boundary(name, paint.prefix(name, Math.max(0, width - paint.measure(suffix))));
        if (cut < end) {
            String key = name.substring(start, end);
            if (number >= 0 && numberEnd <= start) {
                String combined = name.substring(number, numberEnd) +
                        (start - numberEnd <= 1 ? name.substring(numberEnd, start) : DOTS) + key;
                if (paint.measure(DOTS + combined) <= width) {
                    start = number;
                    key = combined;
                } else if (paint.measure(combined) <= width) {
                    // A leading ellipsis must not displace an otherwise complete identifier.
                    return combined;
                } else if (start - numberEnd == 1 && Character.isLetter(key.charAt(0))) {
                    String compact = name.substring(number, numberEnd) + key;
                    if (paint.measure(compact) <= width) return compact;
                }
            }
            if (paint.measure(DOTS + key) <= width) {
                suffix = DOTS + key;
                cut = boundary(name, Math.min(start, paint.prefix(name, Math.max(0, width - paint.measure(suffix)))));
            } else if (paint.measure(key) <= width) {
                return key;
            } else if (number >= 0 && number != start) {
                return fit(name, 0, width, paint);
            } else {
                return name;
            }
        }
        if (cut > number && cut < numberEnd) cut = number;
        if (multiplier >= 0 && cut > multiplier) cut = multiplier;
        while (cut > 0 && " |｜·/-_".indexOf(name.charAt(cut - 1)) >= 0) cut--;
        String result = name.substring(0, cut) + suffix;
        return paint.measure(result) <= width ? result : name;
    }
}
