package libcore

import (
	"bytes"
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"hash/crc32"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/srs"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/route/rule"
	"github.com/sagernet/sing/common/json"
	M "github.com/sagernet/sing/common/metadata"
	"github.com/sagernet/sing/service"
)

// OwnBox-generated rules use one file for the picker, manual updates and the running
// core. The URL is part of its identity even for catalog entries with a stable tag.
func remoteDir() string { return filepath.Join(internalAssetsPath, "remote-rules") }

func RemoteRulePath(tag, link string) string {
	safe := strings.NewReplacer(":", "-", "/", "_", "\\", "_").Replace(tag)
	if len(safe) > 160 {
		safe = safe[:160]
	}
	ext := ".srs"
	if u, err := url.Parse(link); err == nil && strings.HasSuffix(strings.ToLower(u.Path), ".json") {
		ext = ".json"
	}
	h := sha256.Sum256([]byte(link))
	return filepath.Join(remoteDir(), fmt.Sprintf("%s--%x%s", safe, h[:12], ext))
}

type remoteRule struct {
	tag, link, path, detour string
	interval                time.Duration
}

// The official local rule-set watcher reloads atomically replaced files in place.
// Keep plain JSON configs on the official remote loader, including their initial_path.
func prepareManagedRules(sets []option.RuleSet) ([]remoteRule, error) {
	return prepareBoundRules(sets, "")
}

// Ignore local listen ports, logging and UI state. Bind to the endpoints,
// actual outbound definitions, DNS and route defaults, not just display tags.
// Only a digest is used in the file name. If JSON extensions are present,
// scope to the exact input instead of guessing equivalence.
func ruleConfigScope(config string) string {
	var fields map[string]json.RawMessage
	h := sha256.New()
	if json.Unmarshal([]byte(config), &fields) != nil {
		h.Write([]byte(config))
	} else {
		for _, key := range []string{"outbounds", "endpoints", "dns", "route", "http_clients", "certificate", "certificate_providers"} {
			h.Write(fields[key])
			h.Write([]byte{0})
		}
	}
	return fmt.Sprintf("%x", h.Sum(nil))
}

func scopedRuleFile(base, tag, link, format, detour, scope string) string {
	if scope == "" && detour == "" {
		return base
	}
	ext := filepath.Ext(base)
	sum := sha256.Sum256([]byte(strings.Join([]string{tag, link, format, detour, scope}, "\x00")))
	return fmt.Sprintf("%s--%x%s", strings.TrimSuffix(base, ext), sum[:16], ext)
}

func prepareBoundRules(sets []option.RuleSet, scope string) (out []remoteRule, err error) {
	return prepareRulesForProxy(sets, scope, "")
}

// A public GitHub raw file is identified by its full URL, not the selected
// proxy. Keep private/signed URLs, special transports and custom trust scoped.
func publicRuleURL(link string) bool {
	u, err := url.Parse(link)
	if err != nil || u.Scheme != "https" || u.Host != "raw.githubusercontent.com" ||
		u.User != nil || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" || u.RawPath != "" {
		return false
	}
	parts := strings.Split(strings.TrimPrefix(u.Path, "/"), "/")
	if len(parts) < 4 || !(strings.HasSuffix(u.Path, ".srs") || strings.HasSuffix(u.Path, ".json")) {
		return false
	}
	for _, part := range parts {
		if part == "" || part == "." || part == ".." || strings.Contains(part, "\\") {
			return false
		}
	}
	return true
}

func prepareRuntimeRules(options *option.Options, config string) ([]remoteRule, error) {
	route := options.Route
	var mainTag string
	if options.Certificate == nil && len(options.CertificateProviders) == 0 &&
		len(options.HTTPClients) == 0 && route.DefaultHTTPClient == "" && len(route.Final.Parameters) == 0 {
		mainTag = route.Final.Tag
	}
	return prepareRulesForProxy(route.RuleSet, ruleConfigScope(config), mainTag)
}

func prepareRulesForProxy(sets []option.RuleSet, scope, mainTag string) (out []remoteRule, err error) {
	for i := range sets {
		rs := &sets[i]
		opt := rs.RemoteOptions
		if rs.Type != C.RuleSetTypeRemote || len(rs.Tag) != 1 {
			continue
		}
		managedMarker := opt.InitialPath != "" && opt.InitialPath == RemoteRulePath(rs.Tag[0], opt.URL)
		if opt.HTTPClient != nil && !opt.HTTPClient.IsEmpty() {
			if opt.DownloadDetour.Tag != "" || len(opt.DownloadDetour.Parameters) > 0 {
				return nil, errors.New("rule-set http_client and download_detour cannot be combined")
			}
			if managedMarker {
				rs.RemoteOptions.InitialPath = ""
			}
			continue
		}
		if len(opt.DownloadDetour.Parameters) > 0 {
			if managedMarker {
				rs.RemoteOptions.InitialPath = ""
			}
			continue
		}
		if !managedMarker {
			continue
		}
		if err = os.MkdirAll(remoteDir(), 0700); err != nil {
			return nil, err
		}
		cacheDetour, cacheScope := opt.DownloadDetour.Tag, scope
		if mainTag != "" && cacheDetour == mainTag && publicRuleURL(opt.URL) {
			// Normalize just the file identity. Downloads still use the real detour.
			cacheDetour, cacheScope = "main", "public-github-v1"
		}
		path := scopedRuleFile(opt.InitialPath, rs.Tag[0], opt.URL, rs.Format, cacheDetour, cacheScope)
		// Epoch marks the zero-rule bootstrap, never a valid downloaded copy.
		if _, e := os.Stat(path); errors.Is(e, os.ErrNotExist) {
			var empty bytes.Buffer
			if rs.Format == C.RuleSetFormatSource {
				empty.WriteString(`{"version":3,"rules":[]}`)
			} else if err = srs.Write(&empty, option.PlainRuleSet{}, C.RuleSetVersionCurrent); err != nil {
				return nil, err
			}
			if err = writeRule(context.Background(), path, &empty, time.Unix(0, 0), false); err != nil {
				return nil, err
			}
		} else if e != nil {
			return nil, e
		}
		out = append(out, remoteRule{rs.Tag[0], opt.URL, path, opt.DownloadDetour.Tag, time.Duration(opt.UpdateInterval)})
		rs.Type = C.RuleSetTypeLocal
		rs.LocalOptions.Path = path
		rs.RemoteOptions = option.RemoteRuleSet{}
	}
	return
}

func validateRuleFile(path string, source bool) (err error) {
	defer func() {
		if recover() != nil {
			err = errors.New("invalid rule-set")
		}
	}()
	f, err := os.Open(path)
	if err != nil {
		return err
	}
	defer f.Close()
	var set option.PlainRuleSetCompat
	if source {
		content, e := io.ReadAll(f)
		if e != nil {
			return e
		}
		set, err = json.UnmarshalExtended[option.PlainRuleSetCompat](content)
	} else {
		set, err = srs.Read(f, false)
	}
	if err != nil {
		return err
	}
	plain, err := set.Upgrade()
	if err != nil {
		return err
	}
	if len(plain.Rules) == 0 {
		return errors.New("empty rule-set")
	}
	for _, r := range plain.Rules {
		if _, err = rule.NewHeadlessRule(context.Background(), r); err != nil {
			return err
		}
	}
	return nil
}

var ruleWriteMu sync.Mutex

func writeRule(ctx context.Context, path string, source io.Reader, stamp time.Time, check bool) error {
	f, err := os.CreateTemp(filepath.Dir(path), ".download-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	written, err := io.Copy(f, io.LimitReader(source, maxHTTPWriteBytes+1))
	closeErr := f.Close()
	if err != nil {
		return err
	}
	if closeErr != nil {
		return closeErr
	}
	if written == 0 || written > maxHTTPWriteBytes {
		return errors.New("invalid rule-set size")
	}
	if check {
		if err = validateRuleFile(f.Name(), strings.HasSuffix(path, ".json")); err != nil {
			return err
		}
	}
	if err = os.Chtimes(f.Name(), stamp, stamp); err != nil {
		return err
	}
	ruleWriteMu.Lock()
	defer ruleWriteMu.Unlock()
	if err = ctx.Err(); err != nil {
		return err
	}
	// A newer manual download may have finished while this request was in flight.
	if old, e := os.Stat(path); e == nil && old.ModTime().After(stamp) {
		return nil
	}
	return os.Rename(f.Name(), path)
}

// RefreshRuleSet uses the VPN process for connected users (including TUN-only).
func RefreshRuleSet(b *BoxInstance, tag, link string) error {
	ctx := context.Background()
	r := remoteRule{tag: tag, link: link, path: RemoteRulePath(tag, link)}
	if b != nil {
		if b.rulesContext == nil || b.rulesContext.Err() != nil || b.Box == nil {
			return errors.New("rule-set instance unavailable")
		}
		ctx = b.rulesContext
		matched := false
		for _, current := range b.remoteRules {
			if current.tag != tag || current.link != link {
				continue
			}
			if matched {
				return errors.New("ambiguous rule-set download policy")
			}
			r = current
			matched = true
		}
		if !matched {
			return errors.New("rule-set absent from the active policy")
		}
	}
	if err := os.MkdirAll(remoteDir(), 0700); err != nil {
		return err
	}
	return r.download(ctx, b)
}

func (r remoteRule) download(ctx context.Context, b *BoxInstance) error {
	if b == nil && r.detour != "" {
		return errors.New("rule-set outbound unavailable")
	}
	if err := ctx.Err(); err != nil {
		return err
	}
	started := time.Now()
	dir, err := os.Open(filepath.Dir(r.path))
	if err != nil {
		return err
	}
	defer dir.Close()
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, r.link, nil)
	if err != nil || req.URL.User != nil || (req.URL.Scheme != "https" && req.URL.Scheme != "http") {
		return errors.New("invalid rule-set URL")
	}
	tr := &http.Transport{ForceAttemptHTTP2: true}
	if b != nil {
		out := b.Outbound().Default()
		if r.detour != "" {
			out, _ = b.Outbound().Outbound(r.detour)
		}
		if out == nil {
			return errors.New("rule-set outbound unavailable")
		}
		tr.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
			return out.DialContext(ctx, network, M.ParseSocksaddr(addr))
		}
	}
	defer tr.CloseIdleConnections()
	client := &http.Client{Transport: tr, Timeout: 35 * time.Second,
		CheckRedirect: func(next *http.Request, via []*http.Request) error {
			if len(via) >= 10 || next.URL.User != nil || (req.URL.Scheme == "https" && next.URL.Scheme != "https") {
				return http.ErrUseLastResponse
			}
			return nil
		}}
	res, err := client.Do(req)
	if err != nil {
		return errors.New("rule-set download failed")
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("HTTP %d", res.StatusCode)
	}
	before, err := dir.Stat()
	current, statErr := os.Stat(filepath.Dir(r.path))
	if err != nil || statErr != nil || !os.SameFile(before, current) {
		return errors.New("rule cache cleared")
	}
	return writeRule(ctx, r.path, res.Body, started, true)
}

func lastRuleUpdate(path string) time.Time {
	if info, err := os.Stat(path); err == nil && info.ModTime().UnixMilli() > 0 {
		return info.ModTime()
	}
	return time.Time{}
}

// Adopt only a matching URL, or an old manual file bound to the URL by
// its generated filename. Never request the previous mirror to populate a cache.
func (r remoteRule) restore(ctx context.Context) {
	// Legacy entries prove at most a URL. A scoped cache also requires the
	// original outbound identity, which a tag-only or URL-only copy lacks.
	if r.detour != "" || r.path != RemoteRulePath(r.tag, r.link) {
		return
	}
	if cache := service.FromContext[adapter.CacheFile](ctx); cache != nil {
		if old := cache.LoadRuleSet(r.tag); old != nil {
			h := sha256.Sum256([]byte(r.link))
			if bytes.Equal(h[:], old.URLHash) && !old.LastUpdated.IsZero() {
				_ = writeRule(ctx, r.path, bytes.NewReader(old.Content), old.LastUpdated, true)
			}
		}
	}
	tag := strings.ReplaceAll(r.tag, ":", "-")
	group, code, _ := strings.Cut(tag, "-")
	named := (group == "geoip" || group == "geosite") && r.link == "https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/sing/geo/"+group+"/"+code+".srs"
	if !named && !strings.HasSuffix(tag, fmt.Sprintf("-%08x", crc32.ChecksumIEEE([]byte(r.link)))) {
		return
	}
	if filepath.Base(tag) != tag {
		return
	}
	file, err := os.Open(filepath.Join(externalAssetsPath, "srs", tag+".srs"))
	if err != nil {
		return
	}
	defer file.Close()
	if info, err := file.Stat(); err == nil && info.ModTime().After(lastRuleUpdate(r.path)) {
		_ = writeRule(ctx, r.path, file, info.ModTime(), true)
	}
}

// Limit concurrent network requests and decoder memory. A slow source must
// not delay every other rule. No timer remains when auto-update is disabled.
func (b *BoxInstance) updateRemoteRules() {
	slots := make(chan struct{}, 3)
	var updates sync.WaitGroup
	for _, r := range b.remoteRules {
		updates.Go(func() { r.update(b, slots) })
	}
	updates.Wait()
}

func (r remoteRule) update(b *BoxInstance, slots chan struct{}) {
	ctx := b.rulesContext
	attempts := 0
	var retry time.Time
	for ctx.Err() == nil {
		last := lastRuleUpdate(r.path)
		if !last.IsZero() && r.interval <= 0 {
			return
		}
		due := last.Add(r.interval)
		if retry.After(due) {
			due = retry
		}
		if wait := time.Until(due); wait > 0 {
			select {
			case <-ctx.Done():
				return
			case <-time.After(wait):
				continue
			}
		}
		select {
		case <-ctx.Done():
			return
		case slots <- struct{}{}:
		}
		if last.IsZero() && attempts == 0 {
			r.restore(ctx)
		}
		// A manual update may have finished while we waited for a slot.
		if lastRuleUpdate(r.path).After(last) {
			<-slots
			continue
		}
		err := r.download(ctx, b)
		<-slots
		if ctx.Err() != nil {
			return
		}
		retry = time.Time{}
		if err == nil {
			continue
		}
		log.Printf("Rule-set %s: %v", r.tag, err)
		if last.IsZero() {
			attempts++
			if attempts < 3 {
				retry = time.Now().Add(time.Duration(attempts) * 5 * time.Second)
				continue
			}
			if attempts == 3 && intfNB4A != nil {
				intfNB4A.RuleSetUnavailable(r.tag)
			}
		}
		if r.interval <= 0 {
			return
		}
		retry = time.Now().Add(r.interval)
	}
}
