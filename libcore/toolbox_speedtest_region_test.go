package libcore

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"strings"
	"testing"
	"time"
)

type toolboxRegionTransport func(*http.Request) (*http.Response, error)

func (f toolboxRegionTransport) RoundTrip(req *http.Request) (*http.Response, error) {
	return f(req)
}

func TestToolboxSpeedSearchUsesLocalCityAlias(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest", ServerCountry: "CN"}, true, nil)
	defer tester.close()
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.Host == "api-ipv4.ip.sb" {
			return toolboxRegionResponse(http.StatusServiceUnavailable, ""), nil
		}
		if search := req.URL.Query().Get("search"); search != "Urumqi" {
			t.Errorf("expected directory search for Urumqi, got %q", search)
		}
		return toolboxRegionResponse(http.StatusOK, `[
			{"host":"urumqi.test","name":"Urumqi","cc":"CN","distance":35},
			{"host":"foreign.test","name":"Abroad","cc":"KZ","distance":10}]`), nil
	})

	servers, err := tester.speedtestNetCandidates(context.Background(), " 乌鲁木齐市 ")
	if err != nil || len(servers) != 1 || servers[0].Name != "Urumqi" {
		t.Fatalf("expected the local mainland result, got %v (%v)", servers, err)
	}
}

func TestToolboxSpeedNearbyCitySearchExcludesDistantAndForeignServers(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest", ServerCountry: "auto"}, true, nil)
	defer tester.close()
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		switch req.URL.Query().Get("search") {
		case "Urumqi", "Xinjiang":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"urumqi.test","cc":"CN","name":"Urumqi","distance":0},
				{"host":"foreign.test","cc":"KZ","name":"Abroad","lat":44.1,"lon":87.3}]`), nil
		case "China":
			return toolboxRegionResponse(http.StatusOK, `[{"host":"kunshan.test","cc":"CN","lat":31.38,"lon":120.98,"distance":0}]`), nil
		default:
			return toolboxRegionResponse(http.StatusOK, "[]"), nil
		}
	})

	servers := tester.nearbySpeedtestSearch(context.Background(), "昌吉")
	if len(servers) != 1 || servers[0].Host != "urumqi.test" ||
		servers[0].Distance == nil || *servers[0].Distance < 25 || *servers[0].Distance > 60 {
		t.Fatalf("expected only Urumqi with distance from Changji, got %+v", servers)
	}
	if servers = tester.nearbySpeedtestSearch(context.Background(), "Beijing"); len(servers) != 0 {
		t.Fatalf("distant server should not become a search suggestion: %+v", servers)
	}
}

func TestToolboxSpeedServerListPreservesLegacyShape(t *testing.T) {
	legacy := encodeSpeedtestServerList(nil, "timeout", false)
	if legacy != "[]" {
		t.Fatalf("expected the legacy empty array, got %q", legacy)
	}
	var result struct {
		Status  string                      `json:"status"`
		Servers []toolboxSpeedtestNetServer `json:"servers"`
	}
	if err := json.Unmarshal([]byte(encodeSpeedtestServerList(nil, "timeout", true)), &result); err != nil {
		t.Fatal(err)
	}
	if result.Status != "timeout" || result.Servers == nil || len(result.Servers) != 0 {
		t.Fatalf("expected timeout with an empty server array, got %+v", result)
	}
}

func toolboxRegionResponse(status int, body string) *http.Response {
	return &http.Response{StatusCode: status, Header: make(http.Header), Body: io.NopCloser(strings.NewReader(body))}
}

func TestToolboxSpeedMainlandSelectsNearestReachableDomesticServer(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "cloudflare", ServerCountry: "CN"}, true, nil)
	defer tester.close()
	nearDownloadUnavailable := false
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		switch req.URL.Host {
		case "api-ipv4.ip.sb":
			return toolboxRegionResponse(http.StatusOK, `{"ip":"192.0.2.1","country_code":"CN","city":"Urumqi","latitude":43.83,"longitude":87.62}`), nil
		case "www.speedtest.net":
			if req.URL.Query().Get("search") == "China" {
				return toolboxRegionResponse(http.StatusOK, `[
					{"host":"farther.test","cc":"CN","name":"Kunshan","lat":31.38,"lon":120.98,"distance":3000},
					{"host":"mainland.test","cc":"cn","name":"Urumqi","distance":35},
					{"host":"https://mainland.test/","cc":"CN"},
					{"host":"http://no-tls.test","cc":"CN"},
					{"host":"hong-kong.test","cc":"HK"}]`), nil
			}
			return toolboxRegionResponse(http.StatusOK, `[{"host":"nearby.test","cc":"KZ","distance":15}]`), nil
		case "mainland.test":
			// A farther domestic server can have a lower RTT.
			time.Sleep(time.Millisecond)
			if nearDownloadUnavailable && req.URL.Path != "/latency.txt" {
				return toolboxRegionResponse(http.StatusServiceUnavailable, ""), nil
			}
			return toolboxRegionResponse(http.StatusOK, strings.Repeat("\x01", 4096)), nil
		case "farther.test":
			return toolboxRegionResponse(http.StatusOK, strings.Repeat("\x01", 4096)), nil
		default:
			t.Errorf("unexpected request to %s", req.URL)
			return toolboxRegionResponse(http.StatusNotFound, ""), nil
		}
	})

	candidates, err := tester.speedtestNetCandidates(context.Background(), "")
	if err != nil || len(candidates) != 2 || candidates[0].Name != "Urumqi" || candidates[0].Cc != "CN" {
		t.Fatalf("expected Urumqi ahead of Kunshan and no foreign candidates, got %v (%v)", candidates, err)
	}
	tester.probeOnly(context.Background())
	state := tester.snapshot()
	if state.Provider != "speedtest" || state.Error != "" || state.Server == nil ||
		state.Server.Country != "CN" || state.Server.City != "Urumqi" {
		t.Fatalf("unexpected mainland probe result: %+v", state)
	}
	nearDownloadUnavailable = true
	target, err := tester.prepareTarget(context.Background())
	if err != nil || target.server.City != "Kunshan" {
		t.Fatalf("expected the next reachable mainland server, got %v (%v)", target, err)
	}
}

func TestToolboxSpeedMainlandDoesNotFallBackAbroad(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{ServerCountry: "CN"}, true, nil)
	defer tester.close()
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.Host == "api-ipv4.ip.sb" {
			return toolboxRegionResponse(http.StatusServiceUnavailable, ""), nil
		}
		if req.URL.Host != "www.speedtest.net" {
			t.Errorf("unexpected request to %s", req.URL)
		}
		return toolboxRegionResponse(http.StatusOK, `[{"host":"nearby.test","cc":"KZ"}]`), nil
	})
	tester.probeOnly(context.Background())
	if state := tester.snapshot(); state.Error != tbSpeedErrorNoMainland || state.Server != nil {
		t.Fatalf("unexpected foreign-only discovery result: %+v", state)
	}
	tester.params.Server = &ToolboxSpeedServer{Host: "nearby.test", Country: "KZ"}
	if _, err := tester.prepareTarget(context.Background()); err == nil || err.Error() != tbSpeedErrorNoMainland {
		t.Fatalf("expected stale manual selection to be rejected, got %v", err)
	}
}

func TestToolboxSpeedGlobalDirectAlsoPrefersGeographicDistance(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest"}, true, nil)
	defer tester.close()
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		switch req.URL.Host {
		case "api-ipv4.ip.sb":
			return toolboxRegionResponse(http.StatusOK, `{"ip":"192.0.2.1","country_code":"JP","city":"Tokyo","latitude":35.68,"longitude":139.69}`), nil
		case "www.speedtest.net":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"farther.test","cc":"KR","name":"Seoul","lat":37.57,"lon":126.98,"distance":10},
				{"host":"nearer.test","cc":"JP","name":"Tokyo","lat":35.69,"lon":139.70,"distance":950}]`), nil
		case "nearer.test":
			time.Sleep(time.Millisecond)
			return toolboxRegionResponse(http.StatusOK, strings.Repeat("\x01", 4096)), nil
		case "farther.test":
			return toolboxRegionResponse(http.StatusOK, strings.Repeat("\x01", 4096)), nil
		default:
			t.Errorf("unexpected request to %s", req.URL)
			return toolboxRegionResponse(http.StatusNotFound, ""), nil
		}
	})
	target, err := tester.prepareTarget(context.Background())
	if err != nil || target.server.City != "Tokyo" {
		t.Fatalf("expected the geographically nearest server, got %v (%v)", target, err)
	}
}

func TestToolboxSpeedDownloadRejectsEmptyAndHTML(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest"}, true, nil)
	defer tester.close()
	for _, body := range []string{"", "<html>" + strings.Repeat(" ", 4096), strings.Repeat("\x00", 4095)} {
		tester.client.Transport = toolboxRegionTransport(func(*http.Request) (*http.Response, error) {
			return toolboxRegionResponse(http.StatusOK, body), nil
		})
		if tester.probeSpeedtestDownloadURL(context.Background(), "https://example.test") {
			t.Fatalf("accepted an invalid download body of length %d", len(body))
		}
	}
}

func TestToolboxSpeedExplicitChangjiOverridesDirectoryDistance(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{ServerCountry: "CN", ServerCity: "Changji"}, true, nil)
	defer tester.close()
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.Host == "api-ipv4.ip.sb" {
			return toolboxRegionResponse(http.StatusServiceUnavailable, ""), nil
		}
		if req.URL.Query().Get("search") == "Urumqi" {
			return toolboxRegionResponse(http.StatusOK, `[{"host":"urumqi.test","name":"Urumqi","cc":"CN","distance":3000}]`), nil
		}
		return toolboxRegionResponse(http.StatusOK, `[
			{"host":"kunshan.test","name":"Kunshan","cc":"CN","lat":"31.39","lon":"120.98","distance":1},
			{"host":"kz.test","name":"Almaty","cc":"KZ","lat":43.24,"lon":76.89,"distance":0}]`), nil
	})
	servers, err := tester.speedtestNetCandidates(context.Background(), "")
	if err != nil || len(servers) != 2 || servers[0].Name != "Urumqi" ||
		servers[0].Distance == nil || *servers[0].Distance > 65 {
		t.Fatalf("expected local Urumqi first, got %v (%v)", servers, err)
	}
}

func TestToolboxRequestsCancelOnlyMatchingID(t *testing.T) {
	const first = "d8205af9-a04f-45b9-84ce-636214b7bbf7"
	const second = "84df5801-d99d-4daa-90ec-66c83fe47dc9"
	one, finishOne := beginToolboxRequest(first, time.Second)
	defer finishOne()
	two, finishTwo := beginToolboxRequest(second, time.Second)
	defer finishTwo()
	CancelToolboxRequest(first)
	if one.Err() != context.Canceled || two.Err() != nil {
		t.Fatalf("wrong cancellation state: %v, %v", one.Err(), two.Err())
	}
}

func TestToolboxRequestCanBeCancelledBeforeRegistration(t *testing.T) {
	const id = "48681a51-3741-4b5f-974f-6c8c067ab293"
	CancelToolboxRequest(id)
	ctx, finish := beginToolboxRequest(id, time.Second)
	defer finish()
	if ctx.Err() != context.Canceled {
		t.Fatalf("early cancellation was lost: %v", ctx.Err())
	}
}
