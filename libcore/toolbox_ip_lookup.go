package libcore

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"net/url"
	"strings"
	"sync"
	"time"
)

type toolboxIPDetailResult struct {
	IP          string `json:"ip"`
	Country     string `json:"country"`
	CountryCode string `json:"countryCode"`
	Region      string `json:"region"`
	City        string `json:"city"`
	ISP         string `json:"isp"`
	Org         string `json:"org"`
	ASN         string `json:"asn"`
	Source      string `json:"source"`
	LatencyMs   int64  `json:"latencyMs"`
	Error       string `json:"error,omitempty"`
	latitude    *float64
	longitude   *float64
}

func newProtectedHTTPClientWithFamily(timeout time.Duration, ipv4Only bool) *http.Client {
	dialer := newProtectedDirectDialer(timeout)
	dialNetwork := "tcp"
	if ipv4Only {
		dialNetwork = "tcp4"
	}
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			targetNet := network
			if ipv4Only {
				targetNet = dialNetwork
			}
			host, port, err := net.SplitHostPort(addr)
			if err != nil {
				return dialer.DialContext(ctx, targetNet, addr)
			}
			if ip, parseErr := netip.ParseAddr(host); parseErr == nil && ip.IsValid() {
				unmapped := ip.Unmap()
				if ipv4Only && !unmapped.Is4() {
					return nil, fmt.Errorf("ipv4-only client skipped %s", unmapped)
				}
				return dialer.DialContext(ctx, targetNet, net.JoinHostPort(unmapped.String(), port))
			}
			addrs, resErr := resolveProtectedDirectAddrs(ctx, host, dialer)
			if resErr != nil || len(addrs) == 0 {
				return dialer.DialContext(ctx, targetNet, addr)
			}
			var lastErr error
			for _, a := range addrs {
				unmapped := a.Unmap()
				if ipv4Only && !unmapped.Is4() {
					continue
				}
				conn, dialErr := dialer.DialContext(ctx, targetNet, net.JoinHostPort(unmapped.String(), port))
				if dialErr == nil {
					return conn, nil
				}
				lastErr = dialErr
			}
			if lastErr != nil {
				return nil, lastErr
			}
			return nil, fmt.Errorf("dial %s failed", addr)
		},
		ForceAttemptHTTP2: true,
		DisableKeepAlives: true,
	}
	return &http.Client{
		Transport: transport,
		Timeout:   timeout,
	}
}

func newProtectedHTTPClient(timeout time.Duration) *http.Client {
	return newProtectedHTTPClientWithFamily(timeout, false)
}

func newProtectedIPv4HTTPClient(timeout time.Duration) *http.Client {
	return newProtectedHTTPClientWithFamily(timeout, true)
}

func fetchDirectJSON(ctx context.Context, client *http.Client, targetURL string, maxBytes int64) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, targetURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", browserUserAgent)
	req.Header.Set("Accept", "application/json")
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("http %d", resp.StatusCode)
	}
	return io.ReadAll(io.LimitReader(resp.Body, maxBytes))
}

func marshalIPDetailError(err error) string {
	out, _ := json.Marshal(toolboxIPDetailResult{Error: err.Error()})
	return string(out)
}

func queryIpSbDirect(ctx context.Context, client *http.Client, targetIP string) (*toolboxIPDetailResult, error) {
	u := "https://api-ipv4.ip.sb/geoip"
	if targetIP != "" {
		u = "https://api.ip.sb/geoip/" + url.PathEscape(targetIP)
	}
	started := time.Now()
	body, err := fetchDirectJSON(ctx, client, u, 64*1024)
	if err != nil {
		return nil, err
	}
	var raw struct {
		Latitude     *float64 `json:"latitude"`
		Longitude    *float64 `json:"longitude"`
		IP           string   `json:"ip"`
		Country      string   `json:"country"`
		CountryCode  string   `json:"country_code"`
		Region       string   `json:"region"`
		City         string   `json:"city"`
		ISP          string   `json:"isp"`
		Organization string   `json:"organization"`
		ASN          int64    `json:"asn"`
		ASNOrg       string   `json:"asn_organization"`
	}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, err
	}
	if strings.TrimSpace(raw.IP) == "" {
		return nil, fmt.Errorf("empty ip")
	}
	asn := ""
	if raw.ASN > 0 {
		asn = fmt.Sprintf("AS%d", raw.ASN)
	}
	org := firstNonEmpty(raw.Organization, raw.ASNOrg, raw.ISP)
	return &toolboxIPDetailResult{
		IP:          strings.TrimSpace(raw.IP),
		Country:     strings.TrimSpace(raw.Country),
		CountryCode: strings.ToUpper(strings.TrimSpace(raw.CountryCode)),
		Region:      strings.TrimSpace(raw.Region),
		City:        strings.TrimSpace(raw.City),
		ISP:         firstNonEmpty(raw.ISP, raw.ASNOrg, org),
		Org:         org,
		ASN:         asn,
		Source:      "ip.sb",
		latitude:    raw.Latitude,
		longitude:   raw.Longitude,
		LatencyMs:   max(1, time.Since(started).Milliseconds()),
	}, nil
}

func queryIpipNetDirect(ctx context.Context, client *http.Client) (*toolboxIPDetailResult, error) {
	started := time.Now()
	body, err := fetchDirectJSON(ctx, client, "https://myip.ipip.net/json", 32*1024)
	if err != nil {
		return nil, err
	}
	var raw struct {
		Ret  string `json:"ret"`
		Data struct {
			IP       string   `json:"ip"`
			Location []string `json:"location"`
		} `json:"data"`
	}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, err
	}
	ip := strings.TrimSpace(raw.Data.IP)
	if ip == "" {
		return nil, fmt.Errorf("empty ip")
	}
	loc := raw.Data.Location
	country := ""
	region := ""
	city := ""
	isp := ""
	if len(loc) > 0 {
		country = strings.TrimSpace(loc[0])
	}
	if len(loc) > 1 {
		region = strings.TrimSpace(loc[1])
	}
	if len(loc) > 2 {
		city = strings.TrimSpace(loc[2])
	}
	if len(loc) > 4 {
		isp = strings.TrimSpace(loc[4])
	} else if len(loc) > 3 {
		isp = strings.TrimSpace(loc[3])
	}
	cc := ""
	if country == "中国" || strings.EqualFold(country, "China") {
		cc = "CN"
	}
	return &toolboxIPDetailResult{
		IP:          ip,
		Country:     country,
		CountryCode: cc,
		Region:      region,
		City:        city,
		ISP:         isp,
		Org:         isp,
		Source:      "ipip.net",
		LatencyMs:   max(1, time.Since(started).Milliseconds()),
	}, nil
}

func queryIpInfoDirect(ctx context.Context, client *http.Client, targetIP string) (*toolboxIPDetailResult, error) {
	u := "https://ipinfo.io/json"
	if targetIP != "" {
		u = "https://ipinfo.io/" + url.PathEscape(targetIP) + "/json"
	}
	started := time.Now()
	body, err := fetchDirectJSON(ctx, client, u, 64*1024)
	if err != nil {
		return nil, err
	}
	var raw struct {
		IP      string `json:"ip"`
		Country string `json:"country"`
		Region  string `json:"region"`
		City    string `json:"city"`
		Org     string `json:"org"`
	}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, err
	}
	if strings.TrimSpace(raw.IP) == "" {
		return nil, fmt.Errorf("empty ip")
	}
	asn := ""
	orgName := strings.TrimSpace(raw.Org)
	if strings.HasPrefix(strings.ToUpper(orgName), "AS") {
		if sp := strings.IndexByte(orgName, ' '); sp > 0 {
			asn = orgName[:sp]
			orgName = strings.TrimSpace(orgName[sp+1:])
		}
	}
	cc := strings.ToUpper(strings.TrimSpace(raw.Country))
	return &toolboxIPDetailResult{
		IP:          strings.TrimSpace(raw.IP),
		Country:     cc,
		CountryCode: cc,
		Region:      strings.TrimSpace(raw.Region),
		City:        strings.TrimSpace(raw.City),
		ISP:         orgName,
		Org:         orgName,
		ASN:         asn,
		Source:      "ipinfo.io",
		LatencyMs:   max(1, time.Since(started).Milliseconds()),
	}, nil
}

func queryIpApiDirect(ctx context.Context, client *http.Client, targetIP string) (*toolboxIPDetailResult, error) {
	u := "http://ip-api.com/json/?lang=zh-CN&fields=status,message,country,countryCode,regionName,city,isp,org,as,query"
	if targetIP != "" {
		u = "http://ip-api.com/json/" + url.PathEscape(targetIP) + "?lang=zh-CN&fields=status,message,country,countryCode,regionName,city,isp,org,as,query"
	}
	started := time.Now()
	body, err := fetchDirectJSON(ctx, client, u, 64*1024)
	if err != nil {
		return nil, err
	}
	var raw struct {
		Status      string `json:"status"`
		Message     string `json:"message"`
		Country     string `json:"country"`
		CountryCode string `json:"countryCode"`
		RegionName  string `json:"regionName"`
		City        string `json:"city"`
		ISP         string `json:"isp"`
		Org         string `json:"org"`
		AS          string `json:"as"`
		Query       string `json:"query"`
	}
	if err := json.Unmarshal(body, &raw); err != nil {
		return nil, err
	}
	if raw.Status != "success" || strings.TrimSpace(raw.Query) == "" {
		return nil, fmt.Errorf("ip-api: %s", raw.Message)
	}
	asn := strings.TrimSpace(raw.AS)
	if sp := strings.IndexByte(asn, ' '); sp > 0 {
		asn = asn[:sp]
	}
	return &toolboxIPDetailResult{
		IP:          strings.TrimSpace(raw.Query),
		Country:     strings.TrimSpace(raw.Country),
		CountryCode: strings.ToUpper(strings.TrimSpace(raw.CountryCode)),
		Region:      strings.TrimSpace(raw.RegionName),
		City:        strings.TrimSpace(raw.City),
		ISP:         firstNonEmpty(raw.ISP, raw.Org),
		Org:         firstNonEmpty(raw.Org, raw.ISP),
		ASN:         asn,
		Source:      "ip-api.com",
		LatencyMs:   max(1, time.Since(started).Milliseconds()),
	}, nil
}

func raceDirectIPQueries(timeout time.Duration, fns []func(context.Context) (*toolboxIPDetailResult, error)) (*toolboxIPDetailResult, error) {
	if timeout <= 0 {
		timeout = 6 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()

	ch := make(chan *toolboxIPDetailResult, len(fns))
	var wg sync.WaitGroup
	for _, fn := range fns {
		fn := fn
		wg.Add(1)
		go func() {
			defer wg.Done()
			res, err := fn(ctx)
			if err == nil && res != nil && res.IP != "" {
				select {
				case ch <- res:
				default:
				}
			}
		}()
	}
	go func() {
		wg.Wait()
		close(ch)
	}()

	select {
	case res, ok := <-ch:
		if ok && res != nil {
			return res, nil
		}
		return nil, fmt.Errorf("all direct IP queries failed")
	case <-ctx.Done():
		return nil, ctx.Err()
	}
}

// QueryDirectExitIPJSON queries the direct domestic/local ISP exit IP bypassing the VPN TUN.
// Prefers IPv4 first so mobile networks don't wrap long IPv6 addresses, falling back to dual-stack if IPv4 is unavailable.
func QueryDirectExitIPJSON(timeoutMs int32) string {
	timeout := 6 * time.Second
	if timeoutMs > 0 {
		timeout = time.Duration(timeoutMs) * time.Millisecond
	}
	v4Timeout := max(2*time.Second, timeout*2/3)
	v4Client := newProtectedIPv4HTTPClient(v4Timeout)
	res, err := raceDirectIPQueries(v4Timeout, []func(context.Context) (*toolboxIPDetailResult, error){
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpipNetDirect(ctx, v4Client) },
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpApiDirect(ctx, v4Client, "") },
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpSbDirect(ctx, v4Client, "") },
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpInfoDirect(ctx, v4Client, "") },
	})
	if err == nil && res != nil && res.IP != "" {
		out, _ := json.Marshal(res)
		return string(out)
	}
	client := newProtectedHTTPClient(timeout)
	res, err = raceDirectIPQueries(timeout, []func(context.Context) (*toolboxIPDetailResult, error){
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpipNetDirect(ctx, client) },
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpApiDirect(ctx, client, "") },
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpSbDirect(ctx, client, "") },
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpInfoDirect(ctx, client, "") },
	})
	if err != nil {
		return marshalIPDetailError(err)
	}
	out, _ := json.Marshal(res)
	return string(out)
}

// LookupIPDetailDirectJSON looks up detail for an arbitrary IP directly via protected sockets.
func LookupIPDetailDirectJSON(ip string, timeoutMs int32) string {
	clean := strings.TrimSpace(strings.Trim(ip, "[]"))
	addr, err := netip.ParseAddr(clean)
	if err != nil || !addr.IsValid() {
		return marshalIPDetailError(fmt.Errorf("invalid ip address"))
	}
	clean = addr.Unmap().String()
	timeout := 6 * time.Second
	if timeoutMs > 0 {
		timeout = time.Duration(timeoutMs) * time.Millisecond
	}
	client := newProtectedHTTPClient(timeout)
	res, err := raceDirectIPQueries(timeout, []func(context.Context) (*toolboxIPDetailResult, error){
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpApiDirect(ctx, client, clean) },
		func(ctx context.Context) (*toolboxIPDetailResult, error) { return queryIpSbDirect(ctx, client, clean) },
		func(ctx context.Context) (*toolboxIPDetailResult, error) {
			return queryIpInfoDirect(ctx, client, clean)
		},
	})
	if err != nil {
		return marshalIPDetailError(err)
	}
	out, _ := json.Marshal(res)
	return string(out)
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if s := strings.TrimSpace(v); s != "" {
			return s
		}
	}
	return ""
}
