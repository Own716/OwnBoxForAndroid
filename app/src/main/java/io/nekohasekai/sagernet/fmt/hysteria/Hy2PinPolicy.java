package io.nekohasekai.sagernet.fmt.hysteria;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    private static Set<String> normalizedPins(HysteriaBean b) {
        return new HashSet<>(HysteriaFmtKt.normalizeHysteriaPinSha256(b == null ? null : b.pinSha256));
    }

    private static boolean sameTrustProfile(HysteriaBean a, HysteriaBean b) {
        if (protectedPin(a) != protectedPin(b) || a.pinOrigin != b.pinOrigin || a.pinReview != b.pinReview) {
            return false;
        }
        if (Boolean.TRUE.equals(a.allowInsecure) != Boolean.TRUE.equals(b.allowInsecure)) {
            return false;
        }
        String caA = a.caText == null ? "" : a.caText.trim();
        String caB = b.caText == null ? "" : b.caText.trim();
        return Objects.equals(caA, caB) && normalizedPins(a).equals(normalizedPins(b));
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
        private final Set<HysteriaBean> reconciledLegacy = Collections.newSetFromMap(new IdentityHashMap<>());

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
                // Disambiguate duplicate endpoints. Each chosen pair must be unique both ways,
                // ignoring rows that were already paired in earlier passes.
                for (int pass = 0; pass < 4; pass++) {
                    for (HysteriaBean node : before) {
                        if (reserved.contains(node)) continue;
                        HysteriaBean other = unique(node, after, matched.keySet(), pass);
                        if (other != null && unique(other, before, reserved, pass) == node) bind(node, other);
                    }
                }
                List<HysteriaBean> unmatchedBefore = new ArrayList<>();
                List<HysteriaBean> unmatchedProtected = new ArrayList<>();
                for (HysteriaBean n : before) {
                    if (!reserved.contains(n)) {
                        unmatchedBefore.add(n);
                        if (protectedPin(n)) unmatchedProtected.add(n);
                    }
                }
                List<HysteriaBean> unmatchedAfter = new ArrayList<>();
                for (HysteriaBean n : after) {
                    if (!matched.containsKey(n)) unmatchedAfter.add(n);
                }
                // No trustworthy pairing for at least one still-present endpoint.
                if (!unmatchedProtected.isEmpty() && !unmatchedAfter.isEmpty()) {
                    // Rule A: Legacy (v9) pins without origin metadata whose exact pin is still
                    // delivered by the subscription have no conflict and can transition cleanly.
                    boolean allLegacyNoCa = unmatchedProtected.stream()
                            .allMatch(n -> n.pinOrigin == LEGACY && isBlank(n.caText));
                    boolean allIncomingMatchedLegacy = allLegacyNoCa && unmatchedAfter.stream().allMatch(inc -> {
                        if (!isBlank(inc.caText)) return false;
                        Set<String> incPins = normalizedPins(inc);
                        if (incPins.isEmpty()) return false;
                        boolean incInsecure = Boolean.TRUE.equals(inc.allowInsecure);
                        return unmatchedProtected.stream().anyMatch(prev ->
                                Boolean.TRUE.equals(prev.allowInsecure) == incInsecure &&
                                        normalizedPins(prev).equals(incPins));
                    });
                    if (allIncomingMatchedLegacy) {
                        reconciledLegacy.addAll(unmatchedAfter);
                        continue;
                    }
                    // Rule B: If every unmatched old row shares the exact same protected trust profile
                    // and we are not fanning one pin out to more incoming nodes, pair 1-to-1 safely.
                    boolean allIdenticalProtected = unmatchedBefore.size() >= unmatchedAfter.size()
                            && unmatchedBefore.size() == unmatchedProtected.size()
                            && unmatchedBefore.stream().allMatch(n -> sameTrustProfile(unmatchedBefore.get(0), n));
                    if (allIdenticalProtected) {
                        for (int i = 0; i < unmatchedAfter.size(); i++) {
                            bind(unmatchedBefore.get(i), unmatchedAfter.get(i));
                        }
                        continue;
                    }
                    ambiguous = true;
                }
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

        private static HysteriaBean unique(HysteriaBean node, List<HysteriaBean> nodes, Set<HysteriaBean> skip, int pass) {
            HysteriaBean found = null;
            Set<String> nodePins = pass == 3 ? normalizedPins(node) : Collections.emptySet();
            if (pass == 3 && nodePins.isEmpty()) return null;
            for (HysteriaBean other : nodes) {
                if (skip.contains(other)) continue;
                boolean match;
                if (pass == 0) {
                    boolean sameAuth = Objects.equals(node.authPayload, other.authPayload);
                    boolean sameName = !isBlank(node.name) && node.name.equals(other.name);
                    match = sameName && sameAuth;
                } else if (pass == 1) {
                    match = Objects.equals(node.authPayload, other.authPayload);
                } else if (pass == 2) {
                    match = !isBlank(node.name) && node.name.equals(other.name);
                } else {
                    match = nodePins.equals(normalizedPins(other));
                }
                if (!match) continue;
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
            if (old.pinOrigin == LEGACY && equalPins && reconciledLegacy.contains(incoming) &&
                    !endpoint(old).isEmpty() && endpoint(old).equals(endpoint(incoming)) &&
                    isBlank(old.caText) && isBlank(incoming.caText) &&
                    Boolean.TRUE.equals(old.allowInsecure) == Boolean.TRUE.equals(incoming.allowInsecure)) {
                return;
            }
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
