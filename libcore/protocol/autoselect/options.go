package autoselect

import (
	"time"

	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/json/badoption"
)

const (
	TypeAutoSelect = "autoselect"

	SelectionModeLatency  = "latency"
	SelectionModePriority = "priority"
	SelectionModeFallback = "fallback"

	BalanceModeTimedRotation = "timed_rotation"
	BalanceModePerConnection = "per_connection"

	ClearLearnedControlTag = ":clear_learned"

	defaultSiteStickyTTL       = 60 * time.Minute
	defaultMaxDialRetries      = 2
	defaultFastFailoverTimeout = 2 * time.Second
)

// AutoSelectOptions defines JSON configuration for the unified autoselect outbound.
type AutoSelectOptions struct {
	Outbounds                 []option.OutboundReference   `json:"outbounds"`
	URL                       string                       `json:"url,omitempty"`
	SelectionMode             string                       `json:"selection_mode,omitempty"`
	BalanceEnabled            bool                         `json:"balance_enabled,omitempty"`
	BalanceMode               string                       `json:"balance_mode,omitempty"`
	BalanceInterval           badoption.Duration           `json:"balance_interval,omitempty"`
	CheckInterval             badoption.Duration           `json:"check_interval,omitempty"`
	Tolerance                 *uint16                      `json:"tolerance,omitempty"`
	InterruptExistConnections bool                         `json:"interrupt_exist_connections,omitempty"`
	LearnFromConnections      *bool                        `json:"learn_from_connections,omitempty"`
	SiteMemory                *bool                        `json:"site_memory,omitempty"`
	SiteMemoryMinutes         int                          `json:"site_memory_minutes,omitempty"`
	Tiers                     [][]option.OutboundReference `json:"tiers,omitempty"`
	InitialDelays             map[string]uint16            `json:"initial_delays,omitempty"`
	FallbackAutoRevert        *bool                        `json:"fallback_auto_revert,omitempty"`
	FallbackMaxFails          int                          `json:"fallback_max_fails,omitempty"`
	ProbeTimeoutMs            int                          `json:"probe_timeout_ms,omitempty"`
	ProbeConcurrency          int                          `json:"probe_concurrency,omitempty"`
	CacheKey                  string                       `json:"cache_key,omitempty"`
}

type normalizedConfig struct {
	url                  string
	cacheKey             string
	selectionMode        string
	balanceEnabled       bool
	balanceMode          string
	balanceInterval      time.Duration
	checkInterval        time.Duration
	tolerance            uint16
	interruptOnSwitch    bool
	learnFromConnections bool
	siteTTL              time.Duration
	tiers                [][]string
	fallbackAutoRevert   bool
	fallbackMaxFails     int
	probeTimeout         time.Duration
	probeConcurrency     int
}

func (o AutoSelectOptions) normalized() normalizedConfig {
	selectionMode := SelectionModeLatency
	switch o.SelectionMode {
	case SelectionModeFallback:
		selectionMode = SelectionModeFallback
	case SelectionModePriority:
		selectionMode = SelectionModePriority
	}

	balanceEnabled := o.BalanceEnabled
	if selectionMode == SelectionModeFallback {
		balanceEnabled = false
	}

	balanceMode := BalanceModeTimedRotation
	if o.BalanceMode == BalanceModePerConnection {
		balanceMode = BalanceModePerConnection
	}

	balanceInterval := o.BalanceInterval.Build()
	if balanceInterval <= 0 {
		balanceInterval = 30 * time.Second
	} else if balanceInterval < time.Second {
		balanceInterval = time.Second
	}

	checkInterval := o.CheckInterval.Build()
	if checkInterval <= 0 {
		checkInterval = 300 * time.Second
	} else if checkInterval < 5*time.Second {
		checkInterval = 5 * time.Second
	}

	var tolerance uint16 = 30
	if o.Tolerance != nil {
		tolerance = *o.Tolerance
	}

	learn := true
	if o.LearnFromConnections != nil {
		learn = *o.LearnFromConnections
	}

	// Legacy groups used a single switch for both features.
	remember := learn
	if o.SiteMemory != nil {
		remember = *o.SiteMemory
	}
	var siteTTL time.Duration
	if remember {
		siteTTL = defaultSiteStickyTTL
		if o.SiteMemoryMinutes >= 1 && o.SiteMemoryMinutes <= 1440 {
			siteTTL = time.Duration(o.SiteMemoryMinutes) * time.Minute
		}
	}
	var tiers [][]string
	if len(o.Tiers) > 0 {
		tiers = make([][]string, len(o.Tiers))
		for i, tierRefs := range o.Tiers {
			if len(tierRefs) > 0 {
				tierTags := make([]string, len(tierRefs))
				for j, ref := range tierRefs {
					tierTags[j] = ref.Tag
				}
				tiers[i] = tierTags
			}
		}
	}

	fallbackAutoRevert := true
	if o.FallbackAutoRevert != nil {
		fallbackAutoRevert = *o.FallbackAutoRevert
	}

	fallbackMaxFails := o.FallbackMaxFails
	if fallbackMaxFails <= 0 {
		fallbackMaxFails = 2
	} else if fallbackMaxFails > 20 {
		fallbackMaxFails = 20
	}

	pTimeout := probeTimeout
	if o.ProbeTimeoutMs >= 500 {
		clamped := o.ProbeTimeoutMs
		if clamped > 30000 {
			clamped = 30000
		}
		pTimeout = time.Duration(clamped) * time.Millisecond
	}

	pConcurrency := probeConcurrency
	if o.ProbeConcurrency > 0 {
		clamped := o.ProbeConcurrency
		if clamped < minProbeConcurrency {
			clamped = minProbeConcurrency
		} else if clamped > maxProbeConcurrency {
			clamped = maxProbeConcurrency
		}
		pConcurrency = clamped
	}

	return normalizedConfig{
		url:                  o.URL,
		cacheKey:             o.CacheKey,
		selectionMode:        selectionMode,
		balanceEnabled:       balanceEnabled,
		balanceMode:          balanceMode,
		balanceInterval:      balanceInterval,
		checkInterval:        checkInterval,
		tolerance:            tolerance,
		interruptOnSwitch:    o.InterruptExistConnections,
		learnFromConnections: learn,
		siteTTL:              siteTTL,
		tiers:                tiers,
		fallbackAutoRevert:   fallbackAutoRevert,
		fallbackMaxFails:     fallbackMaxFails,
		probeTimeout:         pTimeout,
		probeConcurrency:     pConcurrency,
	}
}
