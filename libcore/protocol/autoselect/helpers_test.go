package autoselect

import (
	"time"

	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json/badoption"
)

func intPtr(v int) *int                               { return &v }
func uint16Ptr(v uint16) *uint16                      { return &v }
func durationPtr(d time.Duration) *badoption.Duration { bd := badoption.Duration(d); return &bd }

func outboundRefs(tags ...string) []option.OutboundReference {
	refs := make([]option.OutboundReference, len(tags))
	for i, tag := range tags {
		refs[i] = option.OutboundReference{Tag: tag}
	}
	return refs
}

func outboundRefTiers(tiers ...[]string) [][]option.OutboundReference {
	out := make([][]option.OutboundReference, len(tiers))
	for i, tier := range tiers {
		out[i] = outboundRefs(tier...)
	}
	return out
}
