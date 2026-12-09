package libcore

import (
	"encoding/json"
	"net/netip"
	"strings"
	"time"

	"github.com/gofrs/uuid/v5"
	"github.com/sagernet/sing-box/common/trafficcontrol"
	"github.com/sagernet/sing-box/constant"
	F "github.com/sagernet/sing/common/format"
	"golang.org/x/net/publicsuffix"
)

type toolboxTrafficCounter struct {
	proxyRx  int64
	proxyTx  int64
	directRx int64
	directTx int64
	hits     int64
}

type toolboxConnMark struct {
	up    int64
	down  int64
	count bool
}

type toolboxHostDelta struct {
	Host      string `json:"host"`
	ProxyRx   int64  `json:"proxyRx"`
	ProxyTx   int64  `json:"proxyTx"`
	DirectRx  int64  `json:"directRx"`
	DirectTx  int64  `json:"directTx"`
	Hits      int64  `json:"hits"`
}

type toolboxRuleDelta struct {
	Rule     string `json:"rule"`
	ProxyRx  int64  `json:"proxyRx"`
	ProxyTx  int64  `json:"proxyTx"`
	DirectRx int64  `json:"directRx"`
	DirectTx int64  `json:"directTx"`
	Hits     int64  `json:"hits"`
}

type toolboxHourlyDelta struct {
	Hour     int   `json:"hour"`
	ProxyRx  int64 `json:"proxyRx"`
	ProxyTx  int64 `json:"proxyTx"`
	DirectRx int64 `json:"directRx"`
	DirectTx int64 `json:"directTx"`
}

type toolboxTrafficDeltaBatch struct {
	Hosts  []toolboxHostDelta   `json:"hosts,omitempty"`
	Rules  []toolboxRuleDelta   `json:"rules,omitempty"`
	Hourly []toolboxHourlyDelta `json:"hourly,omitempty"`
}

func normalizeTrafficHost(raw string) string {
	host := strings.TrimSpace(strings.TrimSuffix(strings.ToLower(raw), "."))
	if host == "" {
		return ""
	}
	if addr, err := netip.ParseAddr(host); err == nil && addr.IsValid() {
		return addr.Unmap().String()
	}
	if eTLDPlusOne, err := publicsuffix.EffectiveTLDPlusOne(host); err == nil && eTLDPlusOne != "" {
		return eTLDPlusOne
	}
	return host
}

func isDirectOutbound(m *trafficcontrol.TrackerMetadata) bool {
	return strings.EqualFold(m.Outbound, "bypass") ||
		strings.EqualFold(m.Outbound, "direct") ||
		m.OutboundType == constant.TypeDirect
}

func extractTrackerRuleLabel(m *trafficcontrol.TrackerMetadata) string {
	if m.Rule != nil {
		label := strings.TrimSpace(F.ToString(m.Rule, " => ", m.Rule.Action()))
		if label != "" {
			return label
		}
	}
	return "final"
}

func (b *BoxInstance) collectToolboxTrafficDeltasLocked(now time.Time) {
	if b == nil || b.trafficManager == nil {
		return
	}
	conns := b.trafficManager.Connections()
	closedConns := b.trafficManager.ClosedConnections()

	if b.toolboxConnSeen == nil {
		b.toolboxConnSeen = make(map[uuid.UUID]toolboxConnMark)
	}
	if b.toolboxHostPending == nil {
		b.toolboxHostPending = make(map[string]*toolboxTrafficCounter)
	}
	if b.toolboxRulePending == nil {
		b.toolboxRulePending = make(map[string]*toolboxTrafficCounter)
	}
	if b.toolboxHourlyPending == nil {
		b.toolboxHourlyPending = make(map[int]*toolboxTrafficCounter)
	}

	seenNow := make(map[uuid.UUID]struct{}, len(conns)+len(closedConns))
	hour := now.Hour()

	processConn := func(m *trafficcontrol.TrackerMetadata) {
		if m == nil || m.OutboundType == constant.TypeDNS {
			return
		}
		if _, dup := seenNow[m.ID]; dup {
			return
		}
		seenNow[m.ID] = struct{}{}

		var up, down int64
		if m.Upload != nil {
			up = m.Upload.Load()
		}
		if m.Download != nil {
			down = m.Download.Load()
		}
		prev, existed := b.toolboxConnSeen[m.ID]
		isNewHit := !existed || !prev.count
		b.toolboxConnSeen[m.ID] = toolboxConnMark{up: up, down: down, count: true}

		dUp := max(0, up-prev.up)
		dDown := max(0, down-prev.down)
		if dUp == 0 && dDown == 0 && !isNewHit {
			return
		}

		direct := isDirectOutbound(m)
		addCounter := func(c *toolboxTrafficCounter, addHit bool) {
			if direct {
				c.directRx += dDown
				c.directTx += dUp
			} else {
				c.proxyRx += dDown
				c.proxyTx += dUp
			}
			if addHit {
				c.hits++
			}
		}

		rawHost := m.Metadata.Domain
		if rawHost == "" {
			rawHost = m.Metadata.Destination.Fqdn
		}
		if rawHost == "" && m.Metadata.Destination.Addr.IsValid() {
			rawHost = m.Metadata.Destination.Addr.String()
		}
		if normHost := normalizeTrafficHost(rawHost); normHost != "" {
			hc := b.toolboxHostPending[normHost]
			if hc == nil {
				hc = &toolboxTrafficCounter{}
				b.toolboxHostPending[normHost] = hc
			}
			addCounter(hc, isNewHit)
		}

		ruleLabel := extractTrackerRuleLabel(m)
		rc := b.toolboxRulePending[ruleLabel]
		if rc == nil {
			rc = &toolboxTrafficCounter{}
			b.toolboxRulePending[ruleLabel] = rc
		}
		addCounter(rc, isNewHit)

		if dUp > 0 || dDown > 0 {
			hourBucket := hour
			if hourBucket < 0 || hourBucket > 23 {
				hourBucket = 0
			}
			hrc := b.toolboxHourlyPending[hourBucket]
			if hrc == nil {
				hrc = &toolboxTrafficCounter{}
				b.toolboxHourlyPending[hourBucket] = hrc
			}
			addCounter(hrc, false)
		}
	}

	for _, m := range conns {
		processConn(m)
	}
	for _, m := range closedConns {
		processConn(m)
	}
	for id := range b.toolboxConnSeen {
		if _, ok := seenNow[id]; !ok {
			delete(b.toolboxConnSeen, id)
		}
	}
}

// ConsumeToolboxTrafficDeltasJSON drains accumulated per-host, per-rule, and per-hour deltas.
func (b *BoxInstance) ConsumeToolboxTrafficDeltasJSON() string {
	if b == nil || b.trafficManager == nil {
		return ""
	}
	b.toolboxTrafficMu.Lock()
	b.collectToolboxTrafficDeltasLocked(time.Now())
	if len(b.toolboxHostPending) == 0 && len(b.toolboxRulePending) == 0 && len(b.toolboxHourlyPending) == 0 {
		b.toolboxTrafficMu.Unlock()
		return ""
	}

	batch := toolboxTrafficDeltaBatch{}
	for host, c := range b.toolboxHostPending {
		if c.proxyRx > 0 || c.proxyTx > 0 || c.directRx > 0 || c.directTx > 0 || c.hits > 0 {
			batch.Hosts = append(batch.Hosts, toolboxHostDelta{
				Host:     host,
				ProxyRx:  c.proxyRx,
				ProxyTx:  c.proxyTx,
				DirectRx: c.directRx,
				DirectTx: c.directTx,
				Hits:     c.hits,
			})
		}
	}
	for rule, c := range b.toolboxRulePending {
		if c.proxyRx > 0 || c.proxyTx > 0 || c.directRx > 0 || c.directTx > 0 || c.hits > 0 {
			batch.Rules = append(batch.Rules, toolboxRuleDelta{
				Rule:     rule,
				ProxyRx:  c.proxyRx,
				ProxyTx:  c.proxyTx,
				DirectRx: c.directRx,
				DirectTx: c.directTx,
				Hits:     c.hits,
			})
		}
	}
	for hr, c := range b.toolboxHourlyPending {
		if c.proxyRx > 0 || c.proxyTx > 0 || c.directRx > 0 || c.directTx > 0 {
			batch.Hourly = append(batch.Hourly, toolboxHourlyDelta{
				Hour:     hr,
				ProxyRx:  c.proxyRx,
				ProxyTx:  c.proxyTx,
				DirectRx: c.directRx,
				DirectTx: c.directTx,
			})
		}
	}

	b.toolboxHostPending = make(map[string]*toolboxTrafficCounter)
	b.toolboxRulePending = make(map[string]*toolboxTrafficCounter)
	b.toolboxHourlyPending = make(map[int]*toolboxTrafficCounter)
	b.toolboxTrafficMu.Unlock()

	if len(batch.Hosts) == 0 && len(batch.Rules) == 0 && len(batch.Hourly) == 0 {
		return ""
	}
	data, err := json.Marshal(batch)
	if err != nil {
		return ""
	}
	return string(data)
}
