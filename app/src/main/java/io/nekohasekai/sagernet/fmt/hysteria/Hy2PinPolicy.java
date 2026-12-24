package io.nekohasekai.sagernet.fmt.hysteria;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** A manual pin belongs to a single TLS endpoint within a single subscription. */
public final class Hy2PinPolicy {
    public static final int SUBSCRIPTION = 0;
    public static final int MANUAL = 1;
    // v9 stored the fingerprint but not its source. Do not silently discard existing trust.
    public static final int LEGACY = 2;

    private Hy2PinPolicy() {}

    private static String host(String value) {
        String s = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("[") && s.endsWith("]") ? s.substring(1, s.length() - 1) : s;
    }

    /** No credentials or display names in the identifier. Include the full hopping range. */
    public static String endpoint(HysteriaBean b) {
        if (b == null || !Integer.valueOf(2).equals(b.protocolVersion)) return "";
        String address = host(b.serverAddress);
        String sni = host(b.sni);
        String ports = b.serverPorts == null ? "" : b.serverPorts.trim()
                .replaceAll("\\s*([,:-])\\s*", "$1").replace('-', ':');
        if (address.isEmpty() || ports.isEmpty() || address.indexOf('\n') >= 0 ||
                sni.indexOf('\n') >= 0 || !ports.matches("[0-9,:]+")) return "";
        return address + "\n" + ports + "\n" + (sni.isEmpty() ? address : sni);
    }

    public static boolean protectedPin(HysteriaBean b) {
        return b != null && Integer.valueOf(2).equals(b.protocolVersion) &&
                b.pinOrigin != SUBSCRIPTION && b.pinSha256 != null && !b.pinSha256.trim().isEmpty();
    }

    /** Apply the editor draft once, on save. Unrelated edits must not convert provider
     * pins to manual pins or erase an existing v1 profile's hidden certificate field. */
    public static void applyEdit(HysteriaBean bean, int nextVersion, String draft, boolean edited) {
        if (nextVersion != 2) {
            if (Integer.valueOf(2).equals(bean.protocolVersion)) bean.pinSha256 = "";
            bean.pinOrigin = SUBSCRIPTION;
            bean.pinReview = false;
            return;
        }
        bean.pinSha256 = draft == null ? "" : draft.trim();
        if (bean.pinSha256.isEmpty()) {
            bean.pinOrigin = SUBSCRIPTION;
            bean.pinReview = false;
        } else if (edited) {
            bean.pinOrigin = MANUAL;
            bean.pinReview = false;
        }
    }

    /**
     * Reserve matching rows before the updater's more permissive name fallback.
     * Never rely on list order or copy a single trusted pin to several nodes.
     */
    public static final class Matches {
        private final Map<HysteriaBean, HysteriaBean> matched = new IdentityHashMap<>();
        private final Set<HysteriaBean> reserved = Collections.newSetFromMap(new IdentityHashMap<>());

        private boolean ambiguous;

        public Matches(List<HysteriaBean> oldNodes, List<HysteriaBean> newNodes) {
            // An imported profile may itself be a serialized configuration. Only a local
            // editor can grant a pin MANUAL status. Never trust source flags from the feed.
            for (HysteriaBean node : newNodes) {
                node.pinOrigin = SUBSCRIPTION;
                node.pinReview = false;
            }
            if (oldNodes.stream().noneMatch(Hy2PinPolicy::protectedPin)) return;
            Map<String, List<HysteriaBean>> old = index(oldNodes);
            Map<String, List<HysteriaBean>> incoming = index(newNodes);
            for (Map.Entry<String, List<HysteriaBean>> entry : old.entrySet()) {
                List<HysteriaBean> before = entry.getValue();
                List<HysteriaBean> after = incoming.get(entry.getKey());
                if (after == null || before.stream().noneMatch(Hy2PinPolicy::protectedPin)) continue;
                if (before.size() == 1 && after.size() == 1) {
                    bind(before.get(0), after.get(0));
                    continue;
                }
                // Disambiguate duplicate endpoints. Each chosen pair must be unique both ways.
                for (int pass = 0; pass < 3; pass++) {
                    for (HysteriaBean node : before) {
                        if (reserved.contains(node)) continue;
                        HysteriaBean other = unique(node, after, pass);
                        if (other != null && unique(other, before, pass) == node) bind(node, other);
                    }
                }
                // No trustworthy pairing for at least one still-present endpoint. Let the
                // updater keep the previous snapshot intact instead of deleting the manual pin.
                if (before.stream().anyMatch(n -> protectedPin(n) && !reserved.contains(n)) &&
                        after.stream().anyMatch(n -> !matched.containsKey(n))) ambiguous = true;
            }
        }

        private static Map<String, List<HysteriaBean>> index(List<HysteriaBean> nodes) {
            Map<String, List<HysteriaBean>> map = new HashMap<>();
            for (HysteriaBean node : nodes) {
                String key = endpoint(node);
                if (!key.isEmpty()) map.computeIfAbsent(key, k -> new ArrayList<>()).add(node);
            }
            return map;
        }

        private static HysteriaBean unique(HysteriaBean node, List<HysteriaBean> nodes, int pass) {
            HysteriaBean found = null;
            for (HysteriaBean other : nodes) {
                boolean sameAuth = Objects.equals(node.authPayload, other.authPayload);
                boolean sameName = node.name != null && !node.name.trim().isEmpty() && node.name.equals(other.name);
                if (!(pass == 0 ? sameName && sameAuth : pass == 1 ? sameAuth : sameName)) continue;
                if (found != null) return null;
                found = other;
            }
            return found;
        }

        private void bind(HysteriaBean old, HysteriaBean incoming) {
            if (!matched.containsKey(incoming) && reserved.add(old)) matched.put(incoming, old);
        }

        public boolean ambiguous() { return ambiguous; }
        public HysteriaBean source(HysteriaBean incoming) { return matched.get(incoming); }
        public boolean reserved(HysteriaBean old) { return reserved.contains(old); }

        /** Compare normalized pins, so hex, Base64 and reordered sets do not cause false alerts. */
        public void merge(HysteriaBean old, HysteriaBean incoming, boolean equalPins) {
            if (!protectedPin(old) || incoming == null || !Integer.valueOf(2).equals(incoming.protocolVersion)) return;
            if (matched.get(incoming) != old) {
                // A name-only or ambiguous match is not authority to move trust.
                incoming.pinReview = true;
                return;
            }
            boolean supplied = incoming.pinSha256 != null && !incoming.pinSha256.trim().isEmpty();
            boolean newCa = incoming.caText != null && !incoming.caText.trim().isEmpty() &&
                    !incoming.caText.equals(old.caText);
            incoming.pinReview = (supplied && !equalPins) || newCa ||
                    (!supplied && old.pinReview);
            incoming.pinSha256 = old.pinSha256;
            incoming.pinOrigin = old.pinOrigin;
            // Do not let an update disable or bypass the user's verification settings.
            incoming.allowInsecure = old.allowInsecure;
            incoming.caText = old.caText;
        }
    }
}
