package libcore

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/common/interrupt"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

// The endpoints for this test only echo their own labels. They never forward a connection.
func TestCandidateSwitchTraffic(t *testing.T) {
	var a, b, direct atomic.Int32
	fixture := func(id string, counter *atomic.Int32) *httptest.Server {
		return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Method != "CONNECT" {
				http.Error(w, "method", 400)
				return
			}
			counter.Add(1)
			c, rw, e := w.(http.Hijacker).Hijack()
			if e != nil {
				return
			}
			defer c.Close()
			c.SetDeadline(time.Now().Add(90 * time.Second))
			io.WriteString(c, "HTTP/1.1 200 Connection Established\r\n\r\n")
			for {
				line, e := rw.ReadString('\n')
				if e != nil {
					return
				}
				if _, e = io.WriteString(c, id+line); e != nil {
					return
				}
			}
		}))
	}
	A, B, D := fixture("A", &a), fixture("B", &b), httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { direct.Add(1); http.Error(w, "direct", 403) }))
	defer A.Close()
	defer B.Close()
	defer D.Close()
	dest := M.ParseSocksaddr(strings.TrimPrefix(D.URL, "http://"))
	cache := filepath.Join(t.TempDir(), "selector.db")
	cfg := fmt.Sprintf(`{"log":{"disabled":true},"experimental":{"cache_file":{"enabled":true,"path":%q}},"outbounds":[{"type":"selector","tag":"proxy","default":"B","outbounds":["A","B"]},{"type":"http","server":"127.0.0.1","server_port":%d,"tag":"A"},{"type":"http","server":"127.0.0.1","server_port":%d,"tag":"B"}],"route":{"final":"proxy"}}`, cache, A.Listener.Addr().(*net.TCPAddr).Port, B.Listener.Addr().(*net.TCPAddr).Port)
	start := func(want string) *BoxInstance {
		ctx, o, e := parseCandidate(cfg)
		if e != nil {
			t.Fatal(e)
		}
		c, e := box.New(box.Options{Options: *o, Context: ctx})
		if e != nil {
			t.Fatal(e)
		}
		if e = c.Start(); e != nil {
			c.Close()
			t.Fatal(e)
		}
		v := &BoxInstance{Box: c}
		if got := v.GetActiveOutboundTag("proxy"); got != want {
			c.Close()
			t.Fatalf("selector on start=%q want %q", got, want)
		}
		return v
	}
	first := start("B")
	g, _ := first.Outbound().Outbound("proxy")
	selectOut := g.(interface{ SelectOutbound(string) bool }).SelectOutbound
	if !selectOut("A") {
		t.Fatal("cannot select A")
	}
	if e := first.Box.Close(); e != nil {
		t.Fatal(e)
	}
	second := start("A")
	t.Log("PASS R3.1 default B, persisted A after restart")
	if e := second.Box.Close(); e != nil {
		t.Fatal(e)
	}
	if err := os.Remove(cache); err != nil {
		t.Fatal(err)
	}
	current := start("B")
	defer current.Box.Close()
	t.Log("PASS R3.1 removed history restores B")
	g, _ = current.Outbound().Outbound("proxy")
	selectOut = g.(interface{ SelectOutbound(string) bool }).SelectOutbound
	open := func() (net.Conn, error) {
		ctx, cancel := context.WithTimeout(interrupt.ContextWithIsExternalConnection(context.Background(), true), 5*time.Second)
		defer cancel()
		return g.DialContext(ctx, "tcp", dest)
	}
	check := func(c net.Conn, id string, n int) {
		c.SetDeadline(time.Now().Add(4 * time.Second))
		payload := fmt.Sprintf("GET /%d HTTP/1.1\r\n", n)
		if _, e := io.WriteString(c, payload); e != nil {
			t.Fatal(e)
		}
		actual := make([]byte, len(payload)+1)
		if _, e := io.ReadFull(c, actual); e != nil || string(actual) != id+payload {
			t.Fatalf("exit mismatch #%d %q %v", n, actual, e)
		}
	}
	if !selectOut("A") {
		t.Fatal("cannot switch")
	}
	old, e := open()
	if e != nil {
		t.Fatal(e)
	}
	defer old.Close()
	check(old, "A", 0)
	for i := 1; i <= 100; i++ {
		next := []string{"A", "B"}[i%2]
		if !selectOut(next) || current.GetActiveOutboundTag("proxy") != next {
			t.Fatalf("switch %d", i)
		}
		c, e := open()
		if e != nil {
			t.Fatal(e)
		}
		check(c, next, i)
		c.Close()
		if i == 1 {
			check(old, "A", 101)
			t.Log("PASS R4.2 old A remains active after new B")
		}
	}
	check(old, "A", 102)
	if a.Load() != 51 || b.Load() != 50 || direct.Load() != 0 {
		t.Fatalf("A %d B %d direct %d", a.Load(), b.Load(), direct.Load())
	}
	old.Close()
	A.Close()
	if c, e := open(); e == nil {
		c.Close()
		t.Fatal("unexpected success when A down")
	}
	if direct.Load() != 0 || b.Load() != 50 {
		t.Fatal("unexpected fallback after failure")
	}
	t.Log("PASS R1.5/R4.1/R4.2 100 consecutive switches, 51 A, 50 B, 0 direct, stopped A did not fall back")
}
func TestCandidateRuleIdentity(t *testing.T) {
	ruleDirs(t)
	const link = "https://unit.invalid/fixture.json?q=1"
	path := RemoteRulePath("example", link)
	prepare := func(tag string) remoteRule {
		opt := option.RemoteRuleSet{URL: link, InitialPath: path}
		opt.DownloadDetour.Tag = tag
		rs := []option.RuleSet{{Tag: []string{"example"}, Type: C.RuleSetTypeRemote, Format: C.RuleSetFormatSource, RemoteOptions: opt}}
		m, e := prepareManagedRules(rs)
		if e != nil {
			t.Fatal(e)
		}
		if len(m) != 1 {
			t.Fatal(errors.New("not a managed rule"))
		}
		return m[0]
	}
	first := prepare("A")
	if err := writeRule(context.Background(), first.path, strings.NewReader(`{"version":3,"rules":[{"domain":["private.invalid"]}]}`), time.Now(), true); err != nil {
		t.Fatal(err)
	}
	second := prepare("B")
	if first.path == second.path && !lastRuleUpdate(second.path).IsZero() {
		t.Fatal("R8.1/R12.5 same URL and tag reused A rules on B")
	}
}

func TestCandidateBoundRules(t *testing.T) {
	ruleDirs(t)
	const link = "https://unit.invalid/one.json"
	const marker = "common"
	base := RemoteRulePath(marker, link)
	makeItem := func() option.RuleSet {
		return option.RuleSet{Tag: []string{marker}, Type: C.RuleSetTypeRemote, Format: C.RuleSetFormatSource, RemoteOptions: option.RemoteRuleSet{URL: link, InitialPath: base}}
	}
	forPeer := func(peer string) remoteRule {
		s := makeItem()
		s.RemoteOptions.DownloadDetour.Tag = "proxy"
		a := []option.RuleSet{s}
		m, e := prepareBoundRules(a, ruleConfigScope(fmt.Sprintf("{\"outbounds\":[{\"type\":\"selector\",\"tag\":\"proxy\",\"outbounds\":[{\"tag\":\"wg\",\"peer\":%q}]}]}", peer)))
		if e != nil || len(m) != 1 || a[0].LocalOptions.Path != m[0].path {
			t.Fatalf("missing bound policy %v", e)
		}
		return m[0]
	}
	a, b := forPeer("A"), forPeer("B")
	if a.path == b.path || a.path == base || forPeer("B").path != b.path {
		t.Fatal("bound rules not isolated or unstable")
	}
	if err := a.download(context.Background(), nil); err == nil {
		t.Fatal("detour silently changed to direct")
	}
	if err := writeRule(context.Background(), a.path, strings.NewReader("{\"version\":3,\"rules\":[{\"domain\":[\"test.invalid\"]}]}"), time.Now(), true); err != nil {
		t.Fatal(err)
	}
	b.restore(context.Background())
	if !lastRuleUpdate(b.path).IsZero() {
		t.Fatal("old cache crossed policy boundary")
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if err := b.download(ctx, nil); err == nil {
		t.Fatal("closed policy allowed download")
	}
	x := makeItem()
	x.RemoteOptions.HTTPClient = &option.HTTPClientOptions{Tag: "client"}
	sets := []option.RuleSet{x}
	m, err := prepareBoundRules(sets, "session")
	if err != nil || len(m) != 0 || sets[0].RemoteOptions.InitialPath != "" || sets[0].RemoteOptions.HTTPClient.Tag != "client" {
		t.Fatal("native client ownership lost")
	}
	if err := prepareRemoteRuleSets(sets); err != nil || sets[0].RemoteOptions.InitialPath != "" {
		t.Fatal("tag-only path injected into native client")
	}
	x.RemoteOptions.DownloadDetour.Tag = "proxy"
	if _, err = prepareBoundRules([]option.RuleSet{x}, "session"); err == nil {
		t.Fatal("conflicting client and detour accepted")
	}
}
