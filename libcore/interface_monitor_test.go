package libcore

import (
	"net/netip"
	"reflect"
	"sync"
	"sync/atomic"
	"testing"

	"github.com/sagernet/sing-box/adapter"
	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	E "github.com/sagernet/sing/common/exceptions"
	"github.com/sagernet/sing/common/logger"
)

func TestInterfaceMonitorPreservesConnectionsWhileResettingRouterNetwork(t *testing.T) {
	prev := networkChangeResetConnections.Load()
	defer networkChangeResetConnections.Store(prev)
	networkChangeResetConnections.Store(false)

	wrapper := &boxPlatformInterfaceWrapper{}
	var routerResetCalls atomic.Int32
	wrapper.setRouterReset(func() {
		routerResetCalls.Add(1)
	})

	mon := newInterfaceMonitor(wrapper, logger.NOP())
	var events []string
	elem := mon.RegisterCallback(func(defaultInterface *control.Interface, flags int) {
		if defaultInterface == nil {
			events = append(events, "nil")
		} else {
			events = append(events, defaultInterface.Name)
		}
	})
	defer mon.UnregisterCallback(elem)

	// 1. Initial interface wake (oldInterface == nil) must notify callbacks.
	mon.UpdateDefaultInterface("wlan0", 99991)
	if !reflect.DeepEqual(events, []string{"wlan0"}) {
		t.Fatalf("expected initial interface wake callback [wlan0], got %v", events)
	}
	if routerResetCalls.Load() != 0 {
		t.Fatalf("expected 0 router resets on initial wake callback, got %d", routerResetCalls.Load())
	}

	// 2. Seamless interface switch with networkChangeResetConnections=false must preserve
	// existing proxy connections (no callbacks) while resetting router DNS/HTTP pools.
	mon.UpdateDefaultInterface("rmnet0", 99992)
	if !reflect.DeepEqual(events, []string{"wlan0"}) {
		t.Fatalf("expected callbacks skipped on seamless switch when reset disabled, got %v", events)
	}
	if routerResetCalls.Load() != 1 {
		t.Fatalf("expected 1 router network reset on seamless switch, got %d", routerResetCalls.Load())
	}

	// 3. Duplicate interface event must be ignored completely.
	mon.UpdateDefaultInterface("rmnet0", 99992)
	if !reflect.DeepEqual(events, []string{"wlan0"}) || routerResetCalls.Load() != 1 {
		t.Fatalf("expected duplicate update to be ignored, events=%v resets=%d", events, routerResetCalls.Load())
	}

	// 4. Clearing router reset hook (Close) must remain safe on subsequent switches.
	wrapper.setRouterReset(nil)
	mon.UpdateDefaultInterface("wlan1", 99993)
	if !reflect.DeepEqual(events, []string{"wlan0"}) || routerResetCalls.Load() != 1 {
		t.Fatalf("expected safe no-op after setRouterReset(nil), events=%v resets=%d", events, routerResetCalls.Load())
	}

	// 5. NetworkPause (index == -1) and subsequent NetworkWake (oldInterface == nil) still notify callbacks.
	mon.UpdateDefaultInterface("", -1)
	mon.UpdateDefaultInterface("wlan0", 99994)
	if !reflect.DeepEqual(events, []string{"wlan0", "nil", "wlan0"}) {
		t.Fatalf("expected pause and wake callbacks [wlan0 nil wlan0], got %v", events)
	}
}

func TestInterfaceMonitorNotifiesCallbacksWhenResetEnabled(t *testing.T) {
	prev := networkChangeResetConnections.Load()
	defer networkChangeResetConnections.Store(prev)
	networkChangeResetConnections.Store(true)

	wrapper := &boxPlatformInterfaceWrapper{}
	var routerResetCalls atomic.Int32
	wrapper.setRouterReset(func() {
		routerResetCalls.Add(1)
	})

	mon := newInterfaceMonitor(wrapper, logger.NOP())
	var events []string
	var cb tun.DefaultInterfaceUpdateCallback = func(defaultInterface *control.Interface, flags int) {
		if defaultInterface == nil {
			events = append(events, "nil")
		} else {
			events = append(events, defaultInterface.Name)
		}
	}
	elem := mon.RegisterCallback(cb)
	defer mon.UnregisterCallback(elem)

	mon.UpdateDefaultInterface("wlan0", 99995)
	mon.UpdateDefaultInterface("rmnet0", 99996)

	if !reflect.DeepEqual(events, []string{"wlan0", "rmnet0"}) {
		t.Fatalf("expected both callbacks when networkChangeResetConnections=true, got %v", events)
	}
	if routerResetCalls.Load() != 0 {
		t.Fatalf("expected wrapper router reset not to duplicate callback ResetNetwork, got %d", routerResetCalls.Load())
	}
}

type stubInterfaceFinder struct {
	control.InterfaceFinder
	mu    sync.RWMutex
	ifaces map[int]*control.Interface
}

func (f *stubInterfaceFinder) ByIndex(index int) (*control.Interface, error) {
	f.mu.RLock()
	defer f.mu.RUnlock()
	if iface, ok := f.ifaces[index]; ok && iface != nil {
		cp := *iface
		cp.Addresses = append([]netip.Prefix(nil), iface.Addresses...)
		return &cp, nil
	}
	return nil, E.New("interface not found")
}

type stubNetworkManager struct {
	adapter.NetworkManager
	finder *stubInterfaceFinder
}

func (m *stubNetworkManager) UpdateInterfaces() error { return nil }
func (m *stubNetworkManager) InterfaceFinder() control.InterfaceFinder {
	return m.finder
}
func (m *stubNetworkManager) NetworkInterfaces() []adapter.NetworkInterface {
	m.finder.mu.RLock()
	defer m.finder.mu.RUnlock()
	out := make([]adapter.NetworkInterface, 0, len(m.finder.ifaces))
	for _, iface := range m.finder.ifaces {
		if iface != nil {
			out = append(out, adapter.NetworkInterface{Interface: *iface})
		}
	}
	return out
}

func TestCanonicalInterfaceAddressesAndSameInterfaceAddresses(t *testing.T) {
	a := &control.Interface{
		Name:  "rmnet0",
		Index: 5,
		Addresses: []netip.Prefix{
			netip.MustParsePrefix("240e:940:602::100/64"),
			netip.MustParsePrefix("fe80::1/64"),
			netip.MustParsePrefix("fd12::1/64"),
			netip.MustParsePrefix("127.0.0.1/8"),
			netip.MustParsePrefix("10.0.0.2/32"),
		},
	}
	bSameDifferentOrder := &control.Interface{
		Name:  "rmnet0",
		Index: 5,
		Addresses: []netip.Prefix{
			netip.MustParsePrefix("10.0.0.2/32"),
			netip.MustParsePrefix("fe80::99/64"),
			netip.MustParsePrefix("fd00::99/64"),
			netip.MustParsePrefix("240e:940:602::100/64"),
		},
	}
	cChangedIPv4 := &control.Interface{
		Name:  "rmnet0",
		Index: 5,
		Addresses: []netip.Prefix{
			netip.MustParsePrefix("10.0.0.8/32"),
			netip.MustParsePrefix("240e:940:602::100/64"),
		},
	}
	dChangedIPv6 := &control.Interface{
		Name:  "rmnet0",
		Index: 5,
		Addresses: []netip.Prefix{
			netip.MustParsePrefix("10.0.0.2/32"),
		},
	}

	got := canonicalInterfaceAddresses(a)
	want := []string{"10.0.0.2/32", "240e:940:602::/64"}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("unexpected canonical addresses: got=%v want=%v", got, want)
	}
	eRotatedPrivacyIPv6 := &control.Interface{
		Name:  "rmnet0",
		Index: 5,
		Addresses: []netip.Prefix{
			netip.MustParsePrefix("10.0.0.2/32"),
			netip.MustParsePrefix("240e:940:602:0:1234:5678:9abc:def0/64"),
		},
	}
	fChangedPrefixIPv6 := &control.Interface{
		Name:  "rmnet0",
		Index: 5,
		Addresses: []netip.Prefix{
			netip.MustParsePrefix("10.0.0.2/32"),
			netip.MustParsePrefix("240e:940:603::100/64"),
		},
	}
	if !sameInterfaceAddresses(a, bSameDifferentOrder) {
		t.Fatalf("expected order-independent equality ignoring link-local/ULA/loopback")
	}
	if !sameInterfaceAddresses(a, eRotatedPrivacyIPv6) {
		t.Fatalf("expected temporary IPv6 privacy address rotation within same /64 prefix to be treated as unchanged")
	}
	if sameInterfaceAddresses(a, fChangedPrefixIPv6) {
		t.Fatalf("expected IPv6 /64 prefix change on same interface to return false")
	}
	if sameInterfaceAddresses(a, cChangedIPv4) {
		t.Fatalf("expected IPv4 change on same interface to return false")
	}
	if sameInterfaceAddresses(a, dChangedIPv6) {
		t.Fatalf("expected public IPv6 loss on same interface to return false")
	}
}

func TestInterfaceMonitorSameInterfaceIPChangeTriggersResetAndCallbacks(t *testing.T) {
	prev := networkChangeResetConnections.Load()
	defer networkChangeResetConnections.Store(prev)

	finder := &stubInterfaceFinder{
		ifaces: map[int]*control.Interface{
			99997: {
				Name:  "rmnet0",
				Index: 99997,
				Addresses: []netip.Prefix{
					netip.MustParsePrefix("10.0.0.2/32"),
					netip.MustParsePrefix("fe80::1/64"),
				},
			},
		},
	}
	nm := &stubNetworkManager{finder: finder}
	wrapper := &boxPlatformInterfaceWrapper{networkManager: nm}
	var routerResetCalls atomic.Int32
	wrapper.setRouterReset(func() {
		routerResetCalls.Add(1)
	})

	mon := newInterfaceMonitor(wrapper, logger.NOP())
	var events []string
	elem := mon.RegisterCallback(func(defaultInterface *control.Interface, flags int) {
		if defaultInterface == nil {
			events = append(events, "nil")
		} else {
			events = append(events, canonicalInterfaceAddresses(defaultInterface)[0])
		}
	})
	defer mon.UnregisterCallback(elem)

	// 1. Seamless mode (networkChangeResetConnections=false): initial bind wakes callbacks.
	networkChangeResetConnections.Store(false)
	mon.UpdateDefaultInterface("rmnet0", 99997)
	if len(events) != 1 || routerResetCalls.Load() != 0 {
		t.Fatalf("expected 1 wake event and 0 router resets initially, events=%v resets=%d", events, routerResetCalls.Load())
	}

	// 2. Link-local-only change with same usable IPv4 must NOT reset.
	finder.mu.Lock()
	finder.ifaces[99997].Addresses = []netip.Prefix{
		netip.MustParsePrefix("10.0.0.2/32"),
		netip.MustParsePrefix("fe80::2/64"),
	}
	finder.mu.Unlock()
	mon.UpdateDefaultInterface("rmnet0", 99997)
	if len(events) != 1 || routerResetCalls.Load() != 0 {
		t.Fatalf("expected link-local change to be ignored, events=%v resets=%d", events, routerResetCalls.Load())
	}

	// 3. Same interface rmnet0#99997 changes IPv4 address -> must reset router network even when reset=false.
	finder.mu.Lock()
	finder.ifaces[99997].Addresses = []netip.Prefix{
		netip.MustParsePrefix("10.0.0.9/32"),
	}
	finder.mu.Unlock()
	mon.UpdateDefaultInterface("rmnet0", 99997)
	if len(events) != 1 || routerResetCalls.Load() != 1 {
		t.Fatalf("expected router reset without connection teardown on same-iface IP change, events=%v resets=%d", events, routerResetCalls.Load())
	}

	// 4. With networkChangeResetConnections=true, same-interface IPv4 change must notify callbacks.
	networkChangeResetConnections.Store(true)
	finder.mu.Lock()
	finder.ifaces[99997].Addresses = []netip.Prefix{
		netip.MustParsePrefix("10.0.0.12/32"),
	}
	finder.mu.Unlock()
	mon.UpdateDefaultInterface("rmnet0", 99997)
	if !reflect.DeepEqual(events, []string{"10.0.0.2/32", "10.0.0.12/32"}) {
		t.Fatalf("expected callback notification on same-iface IP change when reset enabled, got %v", events)
	}
}

type stubMonitorBox struct {
	BoxPlatformInterface
	startedIDs []int64
	closedIDs  []int64
}

func (s *stubMonitorBox) StartDefaultInterfaceMonitor(listener InterfaceUpdateListener) error {
	s.startedIDs = append(s.startedIDs, listener.MonitorId())
	return nil
}

func (s *stubMonitorBox) CloseDefaultInterfaceMonitor(listener InterfaceUpdateListener) error {
	s.closedIDs = append(s.closedIDs, listener.MonitorId())
	return nil
}

func TestInterfaceMonitorUniqueIdAndCloseStopsUpdates(t *testing.T) {
	prevIntf := intfBox
	defer func() { intfBox = prevIntf }()
	prevReset := networkChangeResetConnections.Load()
	defer networkChangeResetConnections.Store(prevReset)
	networkChangeResetConnections.Store(false)

	stub := &stubMonitorBox{}
	intfBox = stub

	wrapper := &boxPlatformInterfaceWrapper{}
	var routerResetCalls atomic.Int32
	wrapper.setRouterReset(func() {
		routerResetCalls.Add(1)
	})

	mon1 := newInterfaceMonitor(wrapper, logger.NOP())
	mon2 := newInterfaceMonitor(wrapper, logger.NOP())
	if mon1.MonitorId() <= 0 || mon2.MonitorId() <= 0 || mon1.MonitorId() == mon2.MonitorId() {
		t.Fatalf("expected distinct positive monitor IDs, got id1=%d id2=%d", mon1.MonitorId(), mon2.MonitorId())
	}

	var events []string
	elem := mon1.RegisterCallback(func(defaultInterface *control.Interface, flags int) {
		if defaultInterface == nil {
			events = append(events, "nil")
		} else {
			events = append(events, defaultInterface.Name)
		}
	})
	defer mon1.UnregisterCallback(elem)

	if err := mon1.Start(); err != nil {
		t.Fatalf("Start failed: %v", err)
	}
	mon1.UpdateDefaultInterface("wlan0", 99998)
	if !reflect.DeepEqual(events, []string{"wlan0"}) {
		t.Fatalf("expected callback [wlan0] before close, got %v", events)
	}

	if err := mon1.Close(); err != nil {
		t.Fatalf("Close failed: %v", err)
	}
	if !reflect.DeepEqual(stub.startedIDs, []int64{mon1.MonitorId()}) || !reflect.DeepEqual(stub.closedIDs, []int64{mon1.MonitorId()}) {
		t.Fatalf("expected matching start/close monitor ID %d, started=%v closed=%v", mon1.MonitorId(), stub.startedIDs, stub.closedIDs)
	}

	mon1.UpdateDefaultInterface("rmnet0", 99999)
	if !reflect.DeepEqual(events, []string{"wlan0"}) || routerResetCalls.Load() != 0 {
		t.Fatalf("expected updates after Close to be ignored, events=%v resets=%d", events, routerResetCalls.Load())
	}
}

