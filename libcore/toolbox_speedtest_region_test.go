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

func TestToolboxSpeedSearchUsesProvidedAliasWithoutUnfilteredResults(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest", ServerCountry: "CN"}, true, nil)
	defer tester.close()
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.Host == "ipinfo.io" {
			return toolboxRegionResponse(http.StatusServiceUnavailable, ""), nil
		}
		switch search := req.URL.Query().Get("search"); search {
		case "青岛市":
			return toolboxRegionResponse(http.StatusOK, "[]"), nil
		case "Qingdao":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"qingdao.test","name":"Qingdao","cc":"CN","distance":35},
				{"host":"foreign.test","name":"Abroad","cc":"KR","distance":10}]`), nil
		default:
			t.Errorf("unexpected directory search %q", search)
			return toolboxRegionResponse(http.StatusBadRequest, ""), nil
		}
	})

	servers, err := tester.speedtestNetCandidates(context.Background(), " 青岛市 ", "Qingdao")
	if err != nil || len(servers) != 1 || servers[0].Name != "Qingdao" {
		t.Fatalf("expected the local mainland result, got %v (%v)", servers, err)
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
		case "ipinfo.io":
			return toolboxRegionResponse(http.StatusServiceUnavailable, ""), nil
		case "www.speedtest.net":
			if req.URL.Query().Get("search") == "China" {
				return toolboxRegionResponse(http.StatusOK, `[
					{"host":"farther.test","cc":"CN","name":"Kunshan","distance":3000},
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
		if req.URL.Host == "ipinfo.io" {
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
		case "ipinfo.io":
			return toolboxRegionResponse(http.StatusServiceUnavailable, ""), nil
		case "www.speedtest.net":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"farther.test","cc":"KR","name":"Seoul","distance":950},
				{"host":"nearer.test","cc":"JP","name":"Tokyo","distance":10}]`), nil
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

func TestToolboxSpeedUsesCurrentDeviceCoordinatesForDifferentCities(t *testing.T) {
	tester := newToolboxSpeedTesterFromJSON(`{
		"server-country":"CN","origin":{"latitude":36.07,"longitude":103.82,"region":"Gansu"}}`, true, nil)
	defer tester.close()
	if tester.origin == nil || !tester.origin.hasCoordinates() || tester.origin.Region != "Gansu" {
		t.Fatal("device location was not decoded from the Android request")
	}
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.Host != "www.speedtest.net" || req.URL.Query().Has("lat") || req.URL.Query().Has("lon") {
			t.Errorf("unexpected request to %s", req.URL)
		}
		switch req.URL.Query().Get("search") {
		case "Gansu":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"west.test","name":"Lanzhou","cc":"CN","lat":36.06,"lon":103.83,"distance":3000}]`), nil
		case "Zhejiang":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"east.test","name":"Hangzhou","cc":"CN","lat":"30.25","lon":"120.17","distance":3000}]`), nil
		default:
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"west.test","cc":"CN","lat":36.06,"lon":103.83,"distance":3000},
				{"host":"east.test","cc":"CN","lat":"30.25","lon":"120.17","distance":1},
				{"host":"unknown.test","cc":"CN","distance":0}]`), nil
		}
	})
	for _, tc := range []struct {
		lat, lon float64
		region   string
		closest  string
	}{
		{36.07, 103.82, "Gansu", "west.test"},
		{30.26, 120.16, "Zhejiang", "east.test"},
	} {
		tester.origin = &toolboxSpeedOrigin{Latitude: &tc.lat, Longitude: &tc.lon, Region: tc.region}
		servers, err := tester.speedtestNetCandidates(context.Background(), "")
		if err != nil || len(servers) != 3 || servers[0].Host != tc.closest ||
			servers[0].Distance == nil || *servers[0].Distance > 5 || servers[2].Distance != nil {
			t.Fatalf("expected the local %s first, got %v (%v)", tc.closest, servers, err)
		}
	}
}

func TestToolboxSpeedDiscoversNearbyServersFromCurrentDirectIP(t *testing.T) {
	var params ToolboxSpeedTestParams
	if err := json.Unmarshal([]byte(`{"server-country":"CN","server-city":"UnusedLegacyCity"}`), &params); err != nil {
		t.Fatal(err)
	}
	tester := newToolboxSpeedTester(params, true, nil)
	defer tester.close()
	tester.client.Transport = toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		if req.URL.Host == "ipinfo.io" {
			return toolboxRegionResponse(http.StatusOK, `{
				"ip":"192.0.2.1","loc":"30.67,104.07","city":"Chengdu","region":"Sichuan","country":"CN"}`), nil
		}
		switch req.URL.Query().Get("search") {
		case "Chengdu", "Sichuan":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"local.test","cc":"CN","lat":30.67,"lon":104.12,"distance":1000}]`), nil
		case "", "China":
			return toolboxRegionResponse(http.StatusOK, `[
				{"host":"distant.test","cc":"CN","lat":31.23,"lon":121.47,"distance":2}]`), nil
		default:
			t.Errorf("unexpected search from legacy config: %s", req.URL)
			return toolboxRegionResponse(http.StatusBadRequest, ""), nil
		}
	})
	servers, err := tester.speedtestNetCandidates(context.Background(), "")
	if err != nil || len(servers) != 2 || servers[0].Host != "local.test" ||
		servers[0].Distance == nil || *servers[0].Distance > 10 {
		t.Fatalf("expected dynamically discovered local server, got %v (%v)", servers, err)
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
