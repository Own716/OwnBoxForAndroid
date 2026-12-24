package io.nekohasekai.sagernet.fmt.hysteria;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static io.nekohasekai.sagernet.fmt.hysteria.Hy2PinPolicy.*;

public class Hy2PinPolicyTest {
    private static final String PIN = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String OTHER = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789";

    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    private static HysteriaBean node(String name, String pin, int origin) {
        HysteriaBean node = new HysteriaBean();
        node.initializeDefaultValues();
        node.serverAddress = "node.test";
        node.name = name;
        node.authPayload = "dummy";
        node.pinSha256 = pin;
        node.pinOrigin = origin;
        return node;
    }

    private static HysteriaBean merge(HysteriaBean old, HysteriaBean next) {
        Matches pairs = new Matches(Collections.singletonList(old), Collections.singletonList(next));
        pairs.merge(old, next, old.pinSha256.equalsIgnoreCase(next.pinSha256));
        return next;
    }

    private static String subscriptionIdentity(HysteriaBean b) {
        return new moe.matsuri.nb4a.Protocols.Deduplication(b, "hy2").hash();
    }

    @Test public void sameHostDifferentPortsMustStaySeparate() {
        HysteriaBean old = node("TWO", "", SUBSCRIPTION);
        HysteriaBean next = node("THREE", "", SUBSCRIPTION);
        old.serverPorts = "41002";
        next.serverPorts = "41003";
        check(!subscriptionIdentity(old).equals(subscriptionIdentity(next)));
    }

    @Test public void hoppingIdentityUsesTheEntireRange() {
        HysteriaBean old = node("before", "", SUBSCRIPTION);
        HysteriaBean next = node("after", "", SUBSCRIPTION);
        old.serverPorts = "6000-6010,7000";
        next.serverPorts = "6000:6010, 7000";
        check(subscriptionIdentity(old).equals(subscriptionIdentity(next)));
        next.serverPorts = "6000:6010,7001";
        check(!subscriptionIdentity(old).equals(subscriptionIdentity(next)));
    }

    @Test public void renamedWithNewPasswordAndNoPin() {
        HysteriaBean next = node("New", "", SUBSCRIPTION);
        next.authPayload = "new";
        merge(node("Old", PIN, MANUAL), next);
        check(next.pinOrigin == MANUAL && PIN.equals(next.pinSha256) && !next.pinReview);
        check("New".equals(next.name) && "new".equals(next.authPayload));
    }

    @Test public void differingPinAndSkipCannotOverrideManualTrust() {
        HysteriaBean next = node("A", OTHER, SUBSCRIPTION);
        next.allowInsecure = true;
        merge(node("A", PIN, MANUAL), next);
        check(!next.allowInsecure && PIN.equals(next.pinSha256) && next.pinReview && protectedPin(next));
        HysteriaBean refreshed = merge(next.clone(), node("A", "", SUBSCRIPTION));
        check(refreshed.pinReview && PIN.equals(refreshed.pinSha256));
    }

    @Test public void customCaCannotDisplaceManualPin() {
        HysteriaBean next = node("A", PIN, SUBSCRIPTION);
        next.caText = "new CA";
        merge(node("A", PIN, MANUAL), next);
        check(next.caText.isEmpty() && next.pinReview && protectedPin(next));
    }

    @Test public void sameNormalizedPinKeepsSource() {
        HysteriaBean next = merge(node("A", PIN, MANUAL), node("B", PIN.toUpperCase(Locale.ROOT), SUBSCRIPTION));
        check(PIN.equals(next.pinSha256) && !next.pinReview && next.pinOrigin == MANUAL);
    }

    @Test public void addressPortOrSniChangeNeverCopiesPinByName() {
        for (int i = 0; i < 3; i++) {
            HysteriaBean next = node("A", OTHER, SUBSCRIPTION);
            if (i == 0) next.serverAddress = "different.test";
            if (i == 1) next.serverPorts = "8443";
            if (i == 2) next.sni = "different.test";
            merge(node("A", PIN, MANUAL), next);
            check(OTHER.equals(next.pinSha256) && !protectedPin(next) && next.pinReview);
        }
    }

    @Test public void missingEndpointNeverBinds() {
        HysteriaBean old = node("A", PIN, MANUAL);
        old.serverPorts = "";
        HysteriaBean next = node("A", "", SUBSCRIPTION);
        next.serverPorts = "";
        check(!protectedPin(merge(old, next)));
    }

    @Test public void normalizedIpv6AndHopRange() {
        HysteriaBean old = node("A", PIN, MANUAL);
        old.serverAddress = "[2001:DB8::1]";
        old.serverPorts = "443, 7000-7100";
        HysteriaBean next = node("B", "", SUBSCRIPTION);
        next.serverAddress = next.sni = "2001:db8::1";
        next.serverPorts = "443,7000:7100";
        check(PIN.equals(merge(old, next).pinSha256));
        next = node("B", "", SUBSCRIPTION);
        next.serverAddress = old.serverAddress;
        next.serverPorts = "443,7000:7200";
        check(!protectedPin(merge(old, next)));
    }

    @Test public void providerCanRotateOrWithdrawProviderPin() {
        HysteriaBean old = node("A", PIN, SUBSCRIPTION).clone();
        HysteriaBean next = merge(old, node("A", OTHER, SUBSCRIPTION));
        check(!protectedPin(next) && OTHER.equals(next.pinSha256));
        check(merge(next, node("A", "", SUBSCRIPTION)).pinSha256.isEmpty());
    }

    @Test public void savingATypedOrFetchedValueProtectsItAfterReopen() {
        HysteriaBean current = node("A", OTHER, SUBSCRIPTION);
        current.pinReview = true;
        applyEdit(current, 2, " " + PIN + " ", true);
        HysteriaBean saved = current.clone();
        check(PIN.equals(saved.pinSha256) && saved.pinOrigin == MANUAL && !saved.pinReview);
        check(PIN.equals(merge(saved, node("A", OTHER, SUBSCRIPTION)).pinSha256));
    }

    @Test public void unrelatedEditDoesNotChangePinSource() {
        for (int origin : new int[] {MANUAL, SUBSCRIPTION, LEGACY}) {
            HysteriaBean current = node("A", PIN, origin);
            current.pinReview = true;
            applyEdit(current, 2, PIN, false);
            check(current.pinOrigin == origin && current.pinReview && PIN.equals(current.pinSha256));
        }
    }

    @Test public void keepV1FieldButNeverCarryV2PinIntoV1() {
        HysteriaBean previous = node("A", PIN, SUBSCRIPTION);
        previous.protocolVersion = 1;
        applyEdit(previous, 1, "", false);
        check(PIN.equals(previous.pinSha256));
        HysteriaBean converting = node("A", PIN, MANUAL);
        applyEdit(converting, 1, PIN, false);
        check(!protectedPin(converting) && converting.pinSha256.isEmpty());
    }

    @Test public void clearingPinDropsProtection() {
        HysteriaBean old = node("A", PIN, MANUAL);
        applyEdit(old, 2, " ", true);
        old = old.clone();
        check(!protectedPin(old) && old.pinOrigin == SUBSCRIPTION);
        check(OTHER.equals(merge(old, node("A", OTHER, SUBSCRIPTION)).pinSha256));
    }

    @Test public void duplicateEndpointsRemainOneToOneAfterReorder() {
        HysteriaBean a = node("A", PIN, MANUAL), b = node("B", OTHER, MANUAL);
        HysteriaBean x = node("A", "", SUBSCRIPTION), y = node("B", "", SUBSCRIPTION);
        Matches pairs = new Matches(Arrays.asList(a, b), Arrays.asList(y, x));
        check(pairs.source(x) == a && pairs.source(y) == b);
        check(pairs.reserved(a) && pairs.reserved(b));
        pairs.merge(b, y, false);
        pairs.merge(a, x, false);
        check(PIN.equals(x.pinSha256) && OTHER.equals(y.pinSha256));
    }

    @Test public void ambiguousRowsNeverReceiveACopiedPin() {
        HysteriaBean a = node("A", PIN, MANUAL);
        HysteriaBean x = node("X", "", SUBSCRIPTION), y = node("Y", "", SUBSCRIPTION);
        Matches pairs = new Matches(Collections.singletonList(a), Arrays.asList(x, y));
        check(pairs.ambiguous() && pairs.source(x) == null && pairs.source(y) == null);
        pairs.merge(a, x, false);
        check(x.pinSha256.isEmpty() && y.pinSha256.isEmpty());
    }

    @Test public void importedBlobCannotDeclareItselfManual() {
        HysteriaBean imported = node("A", OTHER, MANUAL);
        imported.pinReview = true;
        new Matches(Collections.emptyList(), Collections.singletonList(imported));
        check(OTHER.equals(imported.pinSha256) && !protectedPin(imported) && !imported.pinReview);
    }

    @Test public void credentialMatchBeatsReusedNameOnSharedHost() {
        HysteriaBean a = node("A", PIN, MANUAL), b = node("B", "", SUBSCRIPTION);
        b.authPayload = "other";
        HysteriaBean x = node("A", "", SUBSCRIPTION), y = node("B", "", SUBSCRIPTION);
        x.authPayload = b.authPayload;
        Matches pairs = new Matches(Arrays.asList(a, b), Arrays.asList(x, y));
        check(!pairs.ambiguous() && pairs.source(x) == b && pairs.source(y) == a);
    }

    @Test public void manualAndLegacySurviveKryoClone() {
        for (int origin : new int[] {MANUAL, LEGACY}) {
            HysteriaBean old = node("A", PIN, origin);
            old.pinReview = true;
            HysteriaBean copy = old.clone();
            check(copy.pinReview && copy.pinOrigin == origin && copy.equals(old));
            check(PIN.equals(merge(copy, node("A", OTHER, SUBSCRIPTION)).pinSha256));
        }
    }

    @Test public void sourceOnlyEditInvalidatesSnapshot() {
        HysteriaBean old = node("A", PIN, SUBSCRIPTION);
        HysteriaBean edit = old.clone();
        edit.pinOrigin = MANUAL;
        check(!edit.equals(old));
        edit = old.clone();
        edit.pinSha256 = OTHER;
        check(!edit.equals(old));
    }

    @Test public void v1Unaffected() {
        HysteriaBean next = node("A", "", SUBSCRIPTION);
        next.protocolVersion = 1;
        merge(node("A", PIN, MANUAL), next);
        check(!next.pinReview && next.pinSha256.isEmpty());
    }

    @Test public void fiveHundredMixedRowsStayIsolated() {
        List<HysteriaBean> before = new ArrayList<>(), after = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            HysteriaBean old = node("Old" + i, String.format(Locale.ROOT, "%064x", i), i % 2 == 0 ? MANUAL : SUBSCRIPTION);
            HysteriaBean next = node("New" + i, "", SUBSCRIPTION);
            old.serverAddress = next.serverAddress = "node-" + i + ".test";
            before.add(old);
            after.add(next);
        }
        Collections.shuffle(after, new Random(42));
        Matches pairs = new Matches(before, after);
        for (HysteriaBean next : after) {
            int i = Integer.parseInt(next.name.substring(3));
            HysteriaBean old = before.get(i);
            check(pairs.source(next) == (i % 2 == 0 ? old : null));
            pairs.merge(old, next, false);
            check(next.pinSha256.equals(i % 2 == 0 ? old.pinSha256 : ""));
        }
    }

    @Test public void legacyDuplicateEndpointsWithSameSubscriptionPinTransitionCleanly() {
        HysteriaBean a = node("Old1", PIN, LEGACY);
        HysteriaBean b = node("Old2", PIN, LEGACY);
        HysteriaBean x = node("New1", PIN, SUBSCRIPTION);
        HysteriaBean y = node("New2", PIN.toUpperCase(Locale.ROOT), SUBSCRIPTION);
        HysteriaBean z = node("New3", PIN, SUBSCRIPTION);
        Matches pairs = new Matches(Arrays.asList(a, b), Arrays.asList(x, y, z));
        check(!pairs.ambiguous());
        for (HysteriaBean next : Arrays.asList(x, y, z)) {
            pairs.merge(a, next, true);
            check(next.pinOrigin == SUBSCRIPTION && !next.pinReview && !next.pinSha256.isEmpty());
        }
    }

    @Test public void legacyDuplicateWithDroppedOrChangedPinRemainsAmbiguousWhenExpanded() {
        HysteriaBean a = node("Old1", PIN, LEGACY);
        HysteriaBean empty1 = node("New1", "", SUBSCRIPTION);
        HysteriaBean empty2 = node("New2", "", SUBSCRIPTION);
        check(new Matches(Collections.singletonList(a), Arrays.asList(empty1, empty2)).ambiguous());

        HysteriaBean other1 = node("New3", OTHER, SUBSCRIPTION);
        HysteriaBean other2 = node("New4", OTHER, SUBSCRIPTION);
        check(new Matches(Collections.singletonList(a), Arrays.asList(other1, other2)).ambiguous());

        HysteriaBean matching = node("New5", PIN, SUBSCRIPTION);
        Matches resolved = new Matches(Collections.singletonList(a), Arrays.asList(empty1, matching));
        check(!resolved.ambiguous() && resolved.source(matching) == a && resolved.source(empty1) == null);
    }

    @Test public void identicalManualProfilesOnDuplicateEndpointsBindOneToOne() {
        HysteriaBean a = node("Old1", PIN, MANUAL);
        HysteriaBean b = node("Old2", PIN, MANUAL);
        HysteriaBean x = node("New1", "", SUBSCRIPTION);
        HysteriaBean y = node("New2", "", SUBSCRIPTION);
        Matches pairs = new Matches(Arrays.asList(a, b), Arrays.asList(x, y));
        check(!pairs.ambiguous());
        HysteriaBean srcX = pairs.source(x);
        HysteriaBean srcY = pairs.source(y);
        check(srcX != null && srcY != null && srcX != srcY);
        pairs.merge(srcX, x, false);
        pairs.merge(srcY, y, false);
        check(PIN.equals(x.pinSha256) && x.pinOrigin == MANUAL);
        check(PIN.equals(y.pinSha256) && y.pinOrigin == MANUAL);
    }

    @Test public void skippingAlreadyMatchedRowResolvesRenamedSharedAuthManualNode() {
        HysteriaBean a = node("Keep", "", SUBSCRIPTION);
        HysteriaBean b = node("OldManual", PIN, MANUAL);
        HysteriaBean x = node("Keep", "", SUBSCRIPTION);
        HysteriaBean y = node("RenamedManual", "", SUBSCRIPTION);
        Matches pairs = new Matches(Arrays.asList(a, b), Arrays.asList(x, y));
        check(!pairs.ambiguous() && pairs.source(x) == a && pairs.source(y) == b);
        pairs.merge(b, y, false);
        check(PIN.equals(y.pinSha256) && y.pinOrigin == MANUAL);
    }

    @Test public void mixedOrConflictingUnmatchedManualRowsStayAmbiguous() {
        HysteriaBean m1 = node("Old1", PIN, MANUAL);
        HysteriaBean plain = node("Old2", "", SUBSCRIPTION);
        HysteriaBean x = node("New1", "", SUBSCRIPTION);
        HysteriaBean y = node("New2", "", SUBSCRIPTION);
        check(new Matches(Arrays.asList(m1, plain), Arrays.asList(x, y)).ambiguous());

        HysteriaBean m2 = node("Old2", OTHER, MANUAL);
        check(new Matches(Arrays.asList(m1, m2), Arrays.asList(x, y)).ambiguous());
    }
}
