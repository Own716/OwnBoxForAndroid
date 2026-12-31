package libcore

import (
	"log"
	"slices"
	"strings"

	"libcore/protocol/autoselect"
	"libcore/protocol/loadbalance"
	"libcore/protocol/urltest"
	"libcore/protocol/vless"

	"github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
)

// Normalize only the parsed runtime options. Xray's fp=unsafe requests Go TLS,
// not insecure certificate verification. REALITY still requires uTLS.
func normalizeUTLSFingerprint(t *option.OutboundTLSOptions) bool {
	if t == nil || !t.Enabled || t.UTLS == nil || !t.UTLS.Enabled {
		return true
	}
	fp := strings.ToLower(strings.TrimSpace(t.UTLS.Fingerprint))
	switch fp {
	case "unsafe":
		if t.Reality != nil && t.Reality.Enabled {
			t.UTLS.Fingerprint = "chrome"
		} else {
			t.UTLS = nil
		}
	case "chrome120", "chrome133", "chrome_auto":
		t.UTLS.Fingerprint = "chrome"
	case "firefox120", "firefox148", "firefox_auto":
		t.UTLS.Fingerprint = "firefox"
	case "safari16", "safari_auto":
		t.UTLS.Fingerprint = "safari"
	case "edge_auto":
		t.UTLS.Fingerprint = "edge"
	case "ios_auto":
		t.UTLS.Fingerprint = "ios"
	case "android_auto":
		t.UTLS.Fingerprint = "android"
	case "", "chrome", "firefox", "edge", "safari", "360", "qq", "ios", "android", "random", "randomized",
		"chrome_psk", "chrome_psk_shuffle", "chrome_padding_psk_shuffle", "chrome_pq", "chrome_pq_psk":
		t.UTLS.Fingerprint = fp
	default:
		return false
	}
	return true
}

func sanitizeUTLSFingerprints(outbounds []option.Outbound) {
	var invalid map[string]*option.Outbound
	for i := range outbounds {
		ob := &outbounds[i]
		valid := true
		switch opts := ob.Options.(type) {
		case *vless.VLESSOutboundOptions:
			valid = normalizeUTLSFingerprint(opts.TLS)
			if opts.Transport != nil && opts.Transport.XHTTPOptions.Download != nil {
				valid = normalizeUTLSFingerprint(opts.Transport.XHTTPOptions.Download.TLS) && valid
			}
		case option.OutboundTLSOptionsWrapper:
			valid = normalizeUTLSFingerprint(opts.TakeOutboundTLSOptions())
		}
		if !valid && ob.Tag != "" {
			if invalid == nil {
				invalid = make(map[string]*option.Outbound)
			}
			invalid[ob.Tag] = ob
		}
	}
	if len(invalid) == 0 {
		return
	}

	// Only isolate automatic group members. Keep a rejecting outbound under
	// the same tag so explicit routes cannot silently fall back to direct.
	for _, ob := range outbounds {
		switch group := ob.Options.(type) {
		case *autoselect.AutoSelectOptions:
			filterInvalidUTLSReferences(ob.Tag, &group.Outbounds, invalid)
		case *urltest.URLTestOptions:
			filterInvalidUTLSReferences(ob.Tag, &group.Outbounds, invalid)
		case *option.URLTestOutboundOptions:
			filterInvalidUTLSReferences(ob.Tag, &group.Outbounds, invalid)
		case *loadbalance.LoadBalanceOptions:
			filterInvalidUTLSReferences(ob.Tag, &group.Outbounds, invalid)
		}
	}
}

func filterInvalidUTLSReferences(groupTag string, members *[]option.OutboundReference, invalid map[string]*option.Outbound) {
	if !slices.ContainsFunc(*members, func(ref option.OutboundReference) bool { return invalid[ref.Tag] == nil }) {
		// Never allow an empty group to turn into a direct connection.
		return
	}
	*members = slices.DeleteFunc(*members, func(ref option.OutboundReference) bool {
		bad := invalid[ref.Tag]
		if bad == nil {
			return false
		}
		log.Printf("Skipping outbound %q in %q: unsupported uTLS fingerprint", ref.Tag, groupTag)
		bad.Type, bad.Options = constant.TypeBlock, &option.StubOptions{}
		return true
	})
}
