package libcore

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
	"time"

	M "github.com/sagernet/sing/common/metadata"
	"golang.org/x/net/http2"
)

type toolboxHTTPProbeResult struct {
	StatusCode  int               `json:"statusCode"`
	FinalURL    string            `json:"finalUrl"`
	BodySnippet string            `json:"bodySnippet"`
	Headers     map[string]string `json:"headers"`
	LatencyMs   int64             `json:"latencyMs"`
	Error       string            `json:"error,omitempty"`
}

func newBoxProbeHTTPClient(instance *BoxInstance, followRedirects bool, timeout time.Duration) (*http.Client, *http.Transport, error) {
	if instance == nil || instance.Box == nil || instance.Outbound() == nil {
		return nil, nil, fmt.Errorf("no active box instance")
	}
	outbound := instance.Outbound().Default()
	if outbound == nil {
		return nil, nil, fmt.Errorf("no default outbound")
	}

	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			return outbound.DialContext(ctx, network, M.ParseSocksaddr(addr))
		},
		TLSClientConfig: &tls.Config{
			NextProtos: []string{"h2", "http/1.1"},
		},
		ForceAttemptHTTP2: true,
		DisableKeepAlives: true,
		MaxIdleConns:      2,
	}
	_ = http2.ConfigureTransport(transport)

	client := &http.Client{
		Transport: transport,
		Timeout:   timeout,
	}
	if !followRedirects {
		client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
			return http.ErrUseLastResponse
		}
	}
	return client, transport, nil
}

func doBoxHTTPProbe(client *http.Client, urlStr string, userAgent string) toolboxHTTPProbeResult {
	started := time.Now()
	req, err := http.NewRequest(http.MethodGet, urlStr, nil)
	if err != nil {
		return toolboxHTTPProbeResult{Error: err.Error()}
	}
	ua := strings.TrimSpace(userAgent)
	if ua == "" {
		ua = browserUserAgent
	}
	req.Header.Set("User-Agent", ua)
	req.Header.Set("Accept-Language", "en-US,en;q=0.9")

	resp, err := client.Do(req)
	if err != nil {
		return toolboxHTTPProbeResult{
			LatencyMs: max(1, time.Since(started).Milliseconds()),
			Error:     err.Error(),
		}
	}
	defer resp.Body.Close()

	bodyBytes, _ := io.ReadAll(io.LimitReader(resp.Body, 128*1024))
	latency := max(1, time.Since(started).Milliseconds())

	headers := make(map[string]string, len(resp.Header))
	for k, vals := range resp.Header {
		if len(vals) > 0 {
			headers[strings.ToLower(k)] = strings.Join(vals, "; ")
		}
	}

	finalURL := ""
	if resp.Request != nil && resp.Request.URL != nil {
		finalURL = resp.Request.URL.String()
	}

	return toolboxHTTPProbeResult{
		StatusCode:  resp.StatusCode,
		FinalURL:    finalURL,
		BodySnippet: string(bodyBytes),
		Headers:     headers,
		LatencyMs:   latency,
	}
}

// ProbeHTTPWithBox issues a single HTTP GET through an isolated or active BoxInstance outbound
// and returns a JSON payload for per-node connectivity / unlock batch checking.
func ProbeHTTPWithBox(instance *BoxInstance, urlStr string, userAgent string, followRedirects bool, timeoutMs int32) string {
	timeout := 8 * time.Second
	if timeoutMs > 0 {
		timeout = time.Duration(timeoutMs) * time.Millisecond
	}
	client, transport, err := newBoxProbeHTTPClient(instance, followRedirects, timeout)
	if err != nil {
		out, _ := json.Marshal(toolboxHTTPProbeResult{Error: err.Error()})
		return string(out)
	}
	defer transport.CloseIdleConnections()

	res := doBoxHTTPProbe(client, urlStr, userAgent)
	out, _ := json.Marshal(res)
	return string(out)
}
