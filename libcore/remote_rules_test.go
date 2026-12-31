package libcore

import (
	"bytes"
	"context"
	"fmt"
	"hash/crc32"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/sagernet/bbolt"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/srs"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/route/rule"
	"github.com/sagernet/sing/common/logger"
)

func ruleDirs(t *testing.T) string {
	t.Helper()
	internal, external := internalAssetsPath, externalAssetsPath
	t.Cleanup(func() { internalAssetsPath, externalAssetsPath = internal, external })
	root := t.TempDir()
	internalAssetsPath = filepath.Join(root, "files")
	externalAssetsPath = filepath.Join(root, "external")
	for _, d := range []string{internalAssetsPath, filepath.Join(externalAssetsPath, "srs"), filepath.Join(root, "cache")} {
		if err := os.MkdirAll(d, 0700); err != nil {
			t.Fatal(err)
		}
	}
	return root
}

func ruleBinary(t *testing.T, host string) []byte {
	t.Helper()
	var buf bytes.Buffer
	err := srs.Write(&buf, option.PlainRuleSet{Rules: []option.HeadlessRule{{Type: C.RuleTypeDefault, DefaultOptions: option.DefaultHeadlessRule{Domain: []string{host}}}}}, C.RuleSetVersionCurrent)
	if err != nil {
		t.Fatal(err)
	}
	return buf.Bytes()
}

func TestRemoteRulesUpdateAndWatch(t *testing.T) {
	ruleDirs(t)
	good := ruleBinary(t, "example.org")
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		if req.URL.RawQuery != "v=a,b&flag=on" {
			t.Error("query parameters changed")
		}
		w.Write(good)
	}))
	defer srv.Close()
	link := srv.URL + "/demo.srs?v=a,b&flag=on"
	path := RemoteRulePath("demo", link)
	if path == RemoteRulePath("demo", link+"2") {
		t.Fatal("different sources share a file")
	}
	options := []option.RuleSet{
		{Tag: []string{"demo"}, Type: C.RuleSetTypeRemote, Format: C.RuleSetFormatBinary, RemoteOptions: option.RemoteRuleSet{URL: link, InitialPath: path}},
		{Tag: []string{"user"}, Type: C.RuleSetTypeRemote, RemoteOptions: option.RemoteRuleSet{URL: link, InitialPath: "user.srs"}},
	}
	managed, err := prepareManagedRules(options)
	if err != nil || len(managed) != 1 || !lastRuleUpdate(path).IsZero() || options[1].Type != C.RuleSetTypeRemote {
		t.Fatalf("invalid bootstrap: %v, %v", managed, err)
	}
	ctx := context.Background()
	set, err := rule.NewLocalRuleSet(ctx, logger.NOP(), "demo", options[0])
	if err != nil {
		t.Fatal(err)
	}
	set.IncRef()
	defer set.DecRef()
	updater := rule.NewRuleSetUpdater(ctx, logger.NOP(), []adapter.RuleSet{set})
	updater.Start()
	defer updater.Close()
	if err = RefreshRuleSet(nil, "demo", link); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(3 * time.Second)
	for !set.Match(&adapter.InboundContext{Domain: "example.org"}) {
		if time.Now().After(deadline) {
			t.Fatal("live sing-box rule did not reload")
		}
		time.Sleep(20 * time.Millisecond)
	}
	// With auto-update off, even a very old valid file causes no network request.
	old := time.Now().Add(-72 * time.Hour)
	if err = os.Chtimes(path, old, old); err != nil {
		t.Fatal(err)
	}
	(&BoxInstance{rulesContext: ctx, remoteRules: managed}).updateRemoteRules()
	for _, bad := range [][]byte{nil, bytes.Repeat([]byte("error page"), 50), good[:8]} {
		if writeRule(context.Background(), path, bytes.NewReader(bad), time.Now(), true) == nil {
			t.Fatal("invalid data replaced working rules")
		}
	}
	if data, _ := os.ReadFile(path); !bytes.Equal(data, good) {
		t.Fatal("last valid rules lost")
	}
}

func TestRemoteJSONValidation(t *testing.T) {
	ruleDirs(t)
	link := "https://example.org/rules.json?hash=1"
	path := RemoteRulePath("json", link)
	options := []option.RuleSet{{Tag: []string{"json"}, Type: C.RuleSetTypeRemote, Format: C.RuleSetFormatSource, RemoteOptions: option.RemoteRuleSet{URL: link, InitialPath: path}}}
	if _, err := prepareManagedRules(options); err != nil {
		t.Fatal(err)
	}
	if _, err := rule.NewLocalRuleSet(context.Background(), logger.NOP(), "json", options[0]); err != nil {
		t.Fatal(err)
	}
	for _, item := range []struct {
		value string
		ok    bool
	}{
		{`{"version":3,"rules":[{"domain":["example.org"]}]}`, true},
		{`{"version":3,"rules":[]}`, false},
		{`{"version":3,"rules":[{"domain_regex":["("]}]}`, false},
		{`{"version":999,"rules":[{"domain":["example.org"]}]}`, false},
	} {
		if err := writeRule(context.Background(), path, bytes.NewBufferString(item.value), time.Now(), true); (err == nil) != item.ok {
			t.Errorf("%q: %v", item.value, err)
		}
	}
}

func TestSelectiveRuleCleanup(t *testing.T) {
	root := ruleDirs(t)
	path := filepath.Join(root, "cache", "cache.db")
	db, err := bbolt.Open(path, 0600, nil)
	if err != nil {
		t.Fatal(err)
	}
	err = db.Update(func(tx *bbolt.Tx) error {
		for _, k := range []string{"rule_set", "dns_cache", "selected", "fakeip"} {
			b, e := tx.CreateBucket([]byte(k))
			if e != nil {
				return e
			}
			if e = b.Put([]byte("key"), []byte("keep")); e != nil {
				return e
			}
		}
		return nil
	})
	if err != nil {
		t.Fatal(err)
	}
	db.Close()
	keep := []string{"geosite.db", "rulesets/rulesets/my.srs", "srs/geoip_cn.srs", "srs/imported.srs"}
	gone := []string{"srs/geosite-cn.srs", "srs/my-srs-abcd1234.srs"}
	for _, name := range append(keep, gone...) {
		p := filepath.Join(externalAssetsPath, name)
		os.MkdirAll(filepath.Dir(p), 0700)
		if err = os.WriteFile(p, []byte("test"), 0600); err != nil {
			t.Fatal(err)
		}
	}
	if err = os.MkdirAll(remoteDir(), 0700); err != nil {
		t.Fatal(err)
	}
	lock, err := lockRuleCache(false)
	if err != nil {
		t.Fatal(err)
	}
	if cleared, e := ClearRemoteRuleCache(false); e != nil || cleared {
		t.Fatalf("active box not protected: %v", e)
	}
	if _, e := os.Stat(pendingRuleClear()); e != nil {
		t.Fatal(e)
	}
	if _, e := os.Stat(remoteDir()); e != nil {
		t.Fatal(e)
	}
	lock.Close()
	if cleared, e := ClearRemoteRuleCache(false); e != nil || !cleared {
		t.Fatal(e)
	}
	for _, p := range []string{remoteDir(), pendingRuleClear()} {
		if _, e := os.Stat(p); !os.IsNotExist(e) {
			t.Errorf("still present: %s", p)
		}
	}
	for _, name := range keep {
		if _, e := os.Stat(filepath.Join(externalAssetsPath, name)); e != nil {
			t.Fatal(e)
		}
	}
	for _, name := range gone {
		if _, e := os.Stat(filepath.Join(externalAssetsPath, name)); !os.IsNotExist(e) {
			t.Errorf("still present: %s", name)
		}
	}
	db, err = bbolt.Open(path, 0600, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	if err = db.View(func(tx *bbolt.Tx) error {
		if tx.Bucket([]byte("rule_set")) != nil {
			t.Fatal("stale rule data")
		}
		for _, k := range []string{"dns_cache", "selected", "fakeip"} {
			if string(tx.Bucket([]byte(k)).Get([]byte("key"))) != "keep" {
				t.Error(k)
			}
		}
		return nil
	}); err != nil {
		t.Fatal(err)
	}
}

func TestRemoteLegacyCacheAndCancellation(t *testing.T) {
	ruleDirs(t)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	link := "https://example.org/main.srs?list=a,b"
	tag := fmt.Sprintf("main-srs-%08x", crc32.ChecksumIEEE([]byte(link)))
	path := RemoteRulePath(tag, link)
	if err := os.MkdirAll(remoteDir(), 0700); err != nil {
		t.Fatal(err)
	}
	good := ruleBinary(t, "example.org")
	if err := os.WriteFile(filepath.Join(externalAssetsPath, "srs", tag+".srs"), good, 0600); err != nil {
		t.Fatal(err)
	}
	r := remoteRule{tag: tag, link: link, path: path}
	(&BoxInstance{rulesContext: ctx, remoteRules: []remoteRule{r}}).updateRemoteRules()
	if data, _ := os.ReadFile(path); !bytes.Equal(data, good) {
		t.Fatal("valid legacy rule not adopted")
	}
	r.link += "2"
	r.path = RemoteRulePath(tag, r.link)
	r.restore(ctx)
	if _, err := os.Stat(r.path); !os.IsNotExist(err) {
		t.Fatal("old rule reused after source change")
	}
	cancel()
	if err := writeRule(ctx, path, bytes.NewReader(ruleBinary(t, "other.org")), time.Now(), true); err == nil {
		t.Fatal("cancelled write published")
	}
	if data, _ := os.ReadFile(path); !bytes.Equal(data, good) {
		t.Fatal("cancelled update replaced valid rule")
	}
}

func TestRemoteClearDuringDownload(t *testing.T) {
	ruleDirs(t)
	good := ruleBinary(t, "example.org")
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if done, err := ClearRemoteRuleCache(false); err != nil || !done {
			t.Error("clear failed", err)
		}
		if err := os.MkdirAll(remoteDir(), 0700); err != nil {
			t.Error(err)
		}
		w.Write(good)
	}))
	defer srv.Close()
	link := srv.URL + "/test.srs"
	if err := RefreshRuleSet(nil, "test", link); err == nil {
		t.Fatal("request ignored cleanup")
	}
	if _, err := os.Stat(RemoteRulePath("test", link)); !os.IsNotExist(err) {
		t.Fatal("obsolete download restored cleared cache")
	}
}
