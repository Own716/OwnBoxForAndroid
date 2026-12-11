package libcore

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestAgeGenerateAndEncryptDecryptText(t *testing.T) {
	keyJson := AgeGenerateKey()
	var kp AgeKeyPairResult
	if err := json.Unmarshal([]byte(keyJson), &kp); err != nil {
		t.Fatal(err)
	}
	if kp.Error != "" || !strings.HasPrefix(kp.Public, "age1") || !strings.HasPrefix(kp.Secret, "AGE-SECRET-KEY-1") {
		t.Fatalf("unexpected generated key pair: %+v", kp)
	}

	plaintext := "OwnBox Stage 2 Age secret payload 测试内容 🚀"
	encParams, _ := json.Marshal(AgeCryptParams{
		Mode: "encrypt",
		Data: plaintext,
		Keys: []string{kp.Public},
	})
	var encRes AgeCryptResult
	_ = json.Unmarshal([]byte(AgeCrypt(string(encParams))), &encRes)
	if encRes.Error != "" || !strings.Contains(encRes.Data, "BEGIN AGE ENCRYPTED FILE") {
		t.Fatalf("encrypt failed: %+v", encRes)
	}

	decParams, _ := json.Marshal(AgeCryptParams{
		Mode: "decrypt",
		Data: encRes.Data,
		Keys: []string{kp.Secret},
	})
	var decRes AgeCryptResult
	_ = json.Unmarshal([]byte(AgeCrypt(string(decParams))), &decRes)
	if decRes.Error != "" || decRes.Data != plaintext {
		t.Fatalf("decrypt mismatch: got %+v, want %q", decRes, plaintext)
	}

	// Passphrase round-trip
	encPass, _ := json.Marshal(AgeCryptParams{
		Mode:       "encrypt",
		Data:       plaintext,
		Passphrase: "correct-horse-battery",
	})
	_ = json.Unmarshal([]byte(AgeCrypt(string(encPass))), &encRes)
	if encRes.Error != "" {
		t.Fatalf("passphrase encrypt failed: %s", encRes.Error)
	}
	decPass, _ := json.Marshal(AgeCryptParams{
		Mode:       "decrypt",
		Data:       encRes.Data,
		Passphrase: "correct-horse-battery",
	})
	_ = json.Unmarshal([]byte(AgeCrypt(string(decPass))), &decRes)
	if decRes.Error != "" || decRes.Data != plaintext {
		t.Fatalf("passphrase decrypt mismatch: %+v", decRes)
	}

	// Non-age input rejected cleanly
	badDec, _ := json.Marshal(AgeCryptParams{Mode: "decrypt", Data: "not age data", Keys: []string{kp.Secret}})
	_ = json.Unmarshal([]byte(AgeCrypt(string(badDec))), &decRes)
	if decRes.Error == "" {
		t.Fatalf("expected error on non-age data")
	}
}

func TestAgeCryptFileRoundTrip(t *testing.T) {
	var kp AgeKeyPairResult
	_ = json.Unmarshal([]byte(AgeGenerateKey()), &kp)

	dir := t.TempDir()
	srcPath := filepath.Join(dir, "plain.bin")
	encPath := filepath.Join(dir, "plain.bin.age")
	outPath := filepath.Join(dir, "restored.bin")

	raw := make([]byte, 32*1024)
	_, _ = rand.Read(raw)
	if err := os.WriteFile(srcPath, raw, 0600); err != nil {
		t.Fatal(err)
	}

	encReq, _ := json.Marshal(AgeFileCryptParams{
		Mode:       "encrypt",
		InputPath:  srcPath,
		OutputPath: encPath,
		Keys:       []string{kp.Public},
		Armor:      false,
	})
	var res AgeFileCryptResult
	_ = json.Unmarshal([]byte(AgeCryptFile(string(encReq))), &res)
	if res.Error != "" || res.Bytes != int64(len(raw)) {
		t.Fatalf("file encrypt failed: %+v", res)
	}

	decReq, _ := json.Marshal(AgeFileCryptParams{
		Mode:       "decrypt",
		InputPath:  encPath,
		OutputPath: outPath,
		Keys:       []string{kp.Secret},
	})
	_ = json.Unmarshal([]byte(AgeCryptFile(string(decReq))), &res)
	if res.Error != "" || res.Bytes != int64(len(raw)) {
		t.Fatalf("file decrypt failed: %+v", res)
	}

	got, err := os.ReadFile(outPath)
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(got, raw) {
		t.Fatalf("decrypted file content mismatch")
	}
}

func TestAgeHybridPQAndDerivePublicKey(t *testing.T) {
	keyJson := AgeGenerateKeyWithType("mlkem768-x25519")
	var kp AgeKeyPairResult
	if err := json.Unmarshal([]byte(keyJson), &kp); err != nil {
		t.Fatal(err)
	}
	if kp.Error != "" || kp.KeyType != "mlkem768-x25519" ||
		!strings.HasPrefix(kp.Public, "age1pq1") ||
		!strings.HasPrefix(kp.Secret, "AGE-SECRET-KEY-PQ-1") {
		t.Fatalf("unexpected PQ key pair: %+v", kp)
	}

	// Derive public key from secret key (both PQ and X25519)
	var derivedPQ AgeKeyPairResult
	_ = json.Unmarshal([]byte(AgeDerivePublicKey(kp.Secret)), &derivedPQ)
	if derivedPQ.Error != "" || derivedPQ.Public != kp.Public || derivedPQ.KeyType != "mlkem768-x25519" {
		t.Fatalf("derive PQ public failed: %+v", derivedPQ)
	}

	var xkp AgeKeyPairResult
	_ = json.Unmarshal([]byte(AgeGenerateKeyWithType("x25519")), &xkp)
	var derivedX AgeKeyPairResult
	_ = json.Unmarshal([]byte(AgeDerivePublicKey(xkp.Secret)), &derivedX)
	if derivedX.Error != "" || derivedX.Public != xkp.Public || derivedX.KeyType != "x25519" {
		t.Fatalf("derive X25519 public failed: %+v", derivedX)
	}

	// Encrypt & decrypt with hybrid PQ key
	msg := "post-quantum ownbox age test"
	encReq, _ := json.Marshal(AgeCryptParams{Mode: "encrypt", Data: msg, Keys: []string{kp.Public}})
	var encRes AgeCryptResult
	_ = json.Unmarshal([]byte(AgeCrypt(string(encReq))), &encRes)
	if encRes.Error != "" || !strings.Contains(encRes.Data, "BEGIN AGE ENCRYPTED FILE") {
		t.Fatalf("PQ encrypt failed: %+v", encRes)
	}
	decReq, _ := json.Marshal(AgeCryptParams{Mode: "decrypt", Data: encRes.Data, Keys: []string{kp.Secret}})
	var decRes AgeCryptResult
	_ = json.Unmarshal([]byte(AgeCrypt(string(decReq))), &decRes)
	if decRes.Error != "" || decRes.Data != msg {
		t.Fatalf("PQ decrypt mismatch: %+v", decRes)
	}
}

func TestIperf3LoopbackTCPAndUDP(t *testing.T) {
	srvInfoJson := StartIperfServer(`{"port":0}`, nil)
	var info IperfServerInfo
	if err := json.Unmarshal([]byte(srvInfoJson), &info); err != nil {
		t.Fatal(err)
	}
	if info.Error != "" || !info.Running || info.Port <= 0 {
		t.Fatalf("StartIperfServer failed: %+v", info)
	}
	defer StopIperfServer()

	// 1. TCP Upload
	reqUp, _ := json.Marshal(IperfClientParams{
		Host:      "127.0.0.1",
		Port:      info.Port,
		Protocol:  "tcp",
		Direction: "upload",
		Parallel:  2,
		Duration:  1,
	})
	var upState IperfState
	if err := json.Unmarshal([]byte(StartIperfClient(string(reqUp), nil)), &upState); err != nil {
		t.Fatal(err)
	}
	if upState.Error != "" || upState.Bytes <= 0 || upState.AvgSpeed <= 0 {
		t.Fatalf("iPerf3 TCP upload failed: %+v", upState)
	}

	// Wait briefly for server cleanup between sessions
	time.Sleep(100 * time.Millisecond)

	// 2. TCP Download (Reverse)
	reqDown, _ := json.Marshal(IperfClientParams{
		Host:      "127.0.0.1",
		Port:      info.Port,
		Protocol:  "tcp",
		Direction: "download",
		Parallel:  2,
		Duration:  1,
	})
	var downState IperfState
	if err := json.Unmarshal([]byte(StartIperfClient(string(reqDown), nil)), &downState); err != nil {
		t.Fatal(err)
	}
	if downState.Error != "" || downState.Bytes <= 0 || downState.AvgSpeed <= 0 {
		t.Fatalf("iPerf3 TCP download failed: %+v", downState)
	}

	time.Sleep(100 * time.Millisecond)

	// 3. TCP Bidirectional
	reqBidir, _ := json.Marshal(IperfClientParams{
		Host:      "127.0.0.1",
		Port:      info.Port,
		Protocol:  "tcp",
		Direction: "bidirectional",
		Parallel:  1,
		Duration:  1,
	})
	var bidirState IperfState
	if err := json.Unmarshal([]byte(StartIperfClient(string(reqBidir), nil)), &bidirState); err != nil {
		t.Fatal(err)
	}
	if bidirState.Error != "" || bidirState.UploadBytes <= 0 || bidirState.DownloadBytes <= 0 {
		t.Fatalf("iPerf3 TCP bidirectional failed: %+v", bidirState)
	}

	time.Sleep(100 * time.Millisecond)

	// 4. UDP Upload
	if info.UDP {
		reqUDP, _ := json.Marshal(IperfClientParams{
			Host:      "127.0.0.1",
			Port:      info.Port,
			Protocol:  "udp",
			Direction: "upload",
			Parallel:  1,
			Duration:  1,
			Bandwidth: 10,
		})
		var udpState IperfState
		if err := json.Unmarshal([]byte(StartIperfClient(string(reqUDP), nil)), &udpState); err != nil {
			t.Fatal(err)
		}
		if udpState.Error != "" || udpState.Bytes <= 0 || udpState.Packets <= 0 {
			t.Fatalf("iPerf3 UDP upload failed: %+v", udpState)
		}
	}
}

func TestToolboxSpeedTestAgainstLoopbackHTTP(t *testing.T) {
	chunk := bytes.Repeat([]byte("A"), 256*1024)
	var seenTruncatedUA bool
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("User-Agent") == "Mozilla/5.0" {
			seenTruncatedUA = true
		}
		switch r.URL.Path {
		case "/latency":
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("ok"))
		case "/download":
			w.WriteHeader(http.StatusOK)
			for range 4 {
				if _, err := w.Write(chunk); err != nil {
					return
				}
			}
		case "/upload":
			buf := make([]byte, 32*1024)
			for {
				_, err := r.Body.Read(buf)
				if err != nil {
					break
				}
			}
			w.WriteHeader(http.StatusOK)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer ts.Close()

	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{
		Provider: "cloudflare",
		Streams:  2,
		Duration: 3, // normalized minimum 3s
		Protocol: "h1",
	}, true, nil)
	tester.baseURL = ts.URL

	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	tester.run(ctx)
	snap := tester.snapshot()
	if snap.Error != "" || snap.Phase != tbSpeedPhaseDone {
		t.Fatalf("loopback speedtest failed: %+v", snap)
	}
	if seenTruncatedUA {
		t.Fatalf("unexpected truncated Mozilla/5.0 User-Agent sent by speedtest client")
	}
	if snap.Latency < 0 || snap.Download <= 0 || snap.Upload <= 0 || snap.Bytes <= 0 {
		t.Fatalf("unexpected loopback speedtest metrics: %+v", snap)
	}
	if len(snap.DownloadSamples) == 0 || len(snap.UploadSamples) == 0 {
		t.Fatalf("expected separate DownloadSamples and UploadSamples, got dl=%d ul=%d", len(snap.DownloadSamples), len(snap.UploadSamples))
	}
	if cc, colo := parseAppleEndpoint("uslax-edge-01.example.com"); cc != "US" || colo != "LAX" {
		t.Fatalf("parseAppleEndpoint mismatch: %s %s", cc, colo)
	}
	if cloudflareColoCountry["HKG"] != "HK" {
		t.Fatalf("unexpected cloudflareColoCountry[HKG]=%q", cloudflareColoCountry["HKG"])
	}
	norm := normalizeToolboxSpeedParams(ToolboxSpeedTestParams{})
	if norm.Protocol != tbSpeedProtoH1 || norm.Streams != 8 {
		t.Fatalf("expected default protocol h1 and 8 streams, got %+v", norm)
	}
	samples := []tbSpeedSample{
		{at: 0, bytes: 0},
		{at: 300 * time.Millisecond, bytes: 1_000_000},
		{at: 1000 * time.Millisecond, bytes: 8_000_000},
	}
	if w := tbWindowSpeedMbps(samples, 700*time.Millisecond); w <= 0 {
		t.Fatalf("expected positive window speed, got %v", w)
	}
	if st := tbStableSpeedMbps(samples); st <= 0 {
		t.Fatalf("expected positive stable speed discarding ramp-up, got %v", st)
	}
}

func TestToolboxSpeedRejectsUnacknowledgedUpload(t *testing.T) {
	chunk := bytes.Repeat([]byte("X"), 256*1024)
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/latency":
			w.WriteHeader(http.StatusNoContent)
		case "/download":
			_, _ = w.Write(chunk)
		case "/upload":
			_, _ = io.Copy(io.Discard, r.Body)
			w.WriteHeader(http.StatusForbidden)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer server.Close()

	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Duration: 3, Streams: 1}, true, nil)
	tester.baseURL = server.URL
	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	tester.run(ctx)

	result := tester.snapshot()
	if result.Error != tbSpeedUploadIncomplete || result.Download <= 0 || result.Upload != 0 {
		t.Fatalf("rejected upload must not count as a successful result: %+v", result)
	}
}

func TestToolboxSpeedProbeDoesNotPolluteGlobalState(t *testing.T) {
	sentinel := ToolboxSpeedTestState{
		Serial:   999,
		Phase:    tbSpeedPhaseDownload,
		Download: 456.7,
		Bytes:    12345678,
	}
	tbSpeedState.Store(&sentinel)
	tbSpeedActiveSerial.Store(999)
	t.Cleanup(func() {
		tbSpeedState.Store(nil)
		tbSpeedActiveSerial.Store(0)
	})

	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/cdn-cgi/trace":
			w.Header().Set("cf-ray", "test-ray")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("ip=1.2.3.4\ncolo=NRT\nloc=JP\n"))
		case "/__down":
			w.Header().Set("cf-meta-city", "Tokyo")
			w.WriteHeader(http.StatusOK)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer ts.Close()

	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "cloudflare"}, true, nil)
	tester.cfDownBaseURL = ts.URL
	tester.probeOnly(context.Background())

	got := tbSpeedState.Load()
	if got == nil || got.Phase != tbSpeedPhaseDownload || got.Download != 456.7 || got.Serial != 999 {
		t.Fatalf("probeOnly polluted global tbSpeedState: %+v", got)
	}
	if tester.snapshot().Server == nil || tester.snapshot().Server.City != "Tokyo" {
		t.Fatalf("expected probeOnly to capture server city, got %+v", tester.snapshot().Server)
	}
}

func TestToolboxSpeedCancelPreventsStaleOverwrite(t *testing.T) {
	_, serial1, finish1 := beginToolboxSpeedTest()
	defer finish1()

	tester1 := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "cloudflare"}, true, nil)
	tester1.serial = serial1
	tester1.publishGlobal = true
	tester1.update(func(s *ToolboxSpeedTestState) {
		s.Phase = tbSpeedPhaseDownload
		s.Download = 321.0
	})
	if cur := tbSpeedState.Load(); cur == nil || cur.Serial != serial1 {
		t.Fatalf("expected serial1 in global state, got %+v", cur)
	}

	CancelToolboxSpeedTest()

	fresh := ToolboxSpeedTestState{Phase: tbSpeedPhaseConnecting, Serial: serial1 + 10}
	tbSpeedState.Store(&fresh)

	tester1.update(func(s *ToolboxSpeedTestState) {
		s.Phase = tbSpeedPhaseDone
		s.Error = tbSpeedErrorCancelled
	})

	after := tbSpeedState.Load()
	if after == nil || after.Error != "" || after.Phase != tbSpeedPhaseConnecting {
		t.Fatalf("stale tester overwrote global state after cancel: %+v", after)
	}
}

func TestToolboxSpeedSmootherRampsAndDamps(t *testing.T) {
	var smoother tbSpeedSmoother
	s1 := smoother.Update(500.0, true)
	if s1 <= 0 || s1 >= 500.0 {
		t.Fatalf("expected initial sample to ramp smoothly below 500, got %v", s1)
	}
	s2 := smoother.Update(500.0, true)
	s3 := smoother.Update(500.0, true)
	if !(s2 > s1 && s3 > s2) {
		t.Fatalf("expected smooth upward ramp: %v -> %v -> %v", s1, s2, s3)
	}
	held := smoother.Update(0.0, true)
	if held != s3 {
		t.Fatalf("expected speed to hold steady when bytesGrowing=true, got %v vs %v", held, s3)
	}
	damped := smoother.Update(50.0, true)
	if damped < s3*0.85 {
		t.Fatalf("expected strong downward damping on transient dip, dropped too sharply from %v to %v", s3, damped)
	}
}

func TestToolboxSpeedCloudflare429Downgrade(t *testing.T) {
	payload5MB := bytes.Repeat([]byte("C"), 512*1024)
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/cdn-cgi/trace":
			w.Header().Set("cf-ray", "test-ray")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("ip=1.2.3.4\ncolo=NRT\nloc=JP\n"))
		case "/__down":
			bytesParam := r.URL.Query().Get("bytes")
			switch bytesParam {
			case "0":
				w.Header().Set("cf-meta-city", "Tokyo")
				w.WriteHeader(http.StatusOK)
			case "25000000":
				w.WriteHeader(http.StatusTooManyRequests)
			case "5000000", "2000000", "1000000":
				w.WriteHeader(http.StatusOK)
				for range 4 {
					if _, err := w.Write(payload5MB); err != nil {
						return
					}
				}
			default:
				w.WriteHeader(http.StatusBadRequest)
			}
		case "/__up":
			_, _ = io.Copy(io.Discard, r.Body)
			w.WriteHeader(http.StatusOK)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer ts.Close()

	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{
		Provider: "cloudflare",
		Streams:  2,
		Duration: 3,
		Protocol: "h1",
	}, true, nil)
	tester.cfDownBaseURL = ts.URL

	ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
	defer cancel()
	tester.run(ctx)
	snap := tester.snapshot()
	if snap.Error != "" || snap.Phase != tbSpeedPhaseDone || snap.Download <= 0 || snap.Upload <= 0 {
		t.Fatalf("expected Cloudflare 429 auto-downgrade to succeed, got %+v", snap)
	}
}

func TestToolboxSpeedCloudflareAll429ReportsRateLimited(t *testing.T) {
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/cdn-cgi/trace":
			w.Header().Set("cf-ray", "test-ray")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("ip=1.2.3.4\ncolo=NRT\nloc=JP\n"))
		case "/__down":
			if r.URL.Query().Get("bytes") == "0" {
				w.WriteHeader(http.StatusOK)
				return
			}
			w.WriteHeader(http.StatusTooManyRequests)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer ts.Close()

	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{
		Provider: "cloudflare",
		Streams:  2,
		Duration: 3,
		Protocol: "h1",
	}, true, nil)
	tester.cfDownBaseURL = ts.URL

	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	tester.run(ctx)
	snap := tester.snapshot()
	if snap.Error != tbSpeedErrorRateLimited || snap.Phase != tbSpeedPhaseDone {
		t.Fatalf("expected ratelimited error when all CF chunks return 429, got %+v", snap)
	}
}

func TestToolboxSpeedtestAutoPickSkipsBrokenDownloadServer(t *testing.T) {
	broken := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/latency.txt" {
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("test=test"))
			return
		}
		w.WriteHeader(http.StatusInternalServerError)
	}))
	defer broken.Close()

	healthy := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/latency.txt":
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte("test=test"))
		case "/download":
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write(bytes.Repeat([]byte("D"), 8192))
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	defer healthy.Close()

	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest"}, true, nil)
	defer tester.close()
	servers := []toolboxSpeedtestNetServer{
		{Host: broken.URL, Name: "BrokenNode", Cc: "JP", Sponsor: "Broken", Latency: 5.0},
		{Host: healthy.URL, Name: "HealthyNode", Cc: "JP", Sponsor: "Healthy", Latency: 12.0},
	}
	picked, ok := tester.selectHealthySpeedtestServer(context.Background(), servers)
	if !ok || picked.Host != healthy.URL {
		t.Fatalf("expected healthy server %s, got ok=%v picked=%+v", healthy.URL, ok, picked)
	}
}

func TestMainlandSpeedtestCandidatesUseNearbyLocationAndCarrier(t *testing.T) {
	const kunshan = `{"host":"kunshan.invalid","name":"Kunshan","cc":"CN","sponsor":"China Mobile","distance":0,"lat":31.38,"lon":120.98}`
	cases := []struct {
		name      string
		geo       string
		manual    string
		query     string
		nearby    string
		wantFirst string
	}{
		{
			name:  "Beijing with Unicom",
			geo:   `{"ip":"192.0.2.1","country_code":"CN","city":"北京市","latitude":39.9042,"longitude":116.4074,"isp":"China Unicom"}`,
			query: "Beijing",
			nearby: `{"host":"mobile.invalid","name":"Beijing","cc":"CN","sponsor":"China Mobile","lat":39.905,"lon":116.4074},
				{"host":"unicom.invalid","name":"Beijing","cc":"CN","sponsor":"中国联通","lat":39.92,"lon":116.4074}`,
			wantFirst: "unicom.invalid",
		},
		{
			name:      "Changji when nearest available is Urumqi",
			geo:       `{"ip":"192.0.2.1","country_code":"CN","city":"昌吉市","region":"Xinjiang","latitude":44.016,"longitude":87.304}`,
			query:     "Urumqi",
			nearby:    `{"host":"urumqi.invalid","name":"乌鲁木齐","cc":"CN","sponsor":"China Telecom"}`,
			wantFirst: "urumqi.invalid",
		},
		{
			name:      "Manual Beijing takes precedence over IP location",
			geo:       `{"ip":"192.0.2.1","country_code":"CN","city":"Kunshan","latitude":31.38,"longitude":120.98}`,
			manual:    "北京",
			query:     "Beijing",
			nearby:    `{"host":"beijing.invalid","name":"Beijing","cc":"CN","sponsor":"China Mobile"}`,
			wantFirst: "beijing.invalid",
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			tester := newToolboxSpeedTester(ToolboxSpeedTestParams{
				Provider: "speedtest", ServerCountry: "auto", ServerCity: tc.manual,
			}, true, nil)
			defer tester.close()
			tester.client = &http.Client{Transport: toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
				body := "[]"
				switch {
				case req.URL.Hostname() == "api-ipv4.ip.sb":
					body = tc.geo
				case req.URL.Query().Get("search") == tc.query:
					body = "[" + tc.nearby + "]"
				case req.URL.Query().Get("search") == "", req.URL.Query().Get("search") == "China":
					body = "[" + kunshan + "]"
				}
				return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(body))}, nil
			})}
			servers, err := tester.speedtestNetCandidates(context.Background(), "")
			if err != nil || len(servers) < 2 || servers[0].Host != tc.wantFirst {
				t.Fatalf("incorrect nearby priority: %+v, %v", servers, err)
			}
			if servers[len(servers)-1].Distance == nil || *servers[len(servers)-1].Distance < 500 {
				t.Fatalf("directory distance was not recomputed for Kunshan: %+v", servers)
			}
		})
	}
}

func TestMainlandSpeedtestWithoutLocationFallsBackToMeasuredLatency(t *testing.T) {
	tester := newToolboxSpeedTester(ToolboxSpeedTestParams{Provider: "speedtest", ServerCountry: "CN"}, true, nil)
	defer tester.close()
	tester.client = &http.Client{Transport: toolboxRegionTransport(func(req *http.Request) (*http.Response, error) {
		switch req.URL.Hostname() {
		case "api-ipv4.ip.sb":
			return &http.Response{StatusCode: http.StatusServiceUnavailable, Body: io.NopCloser(strings.NewReader(""))}, nil
		case "www.speedtest.net":
			body := `[{"host":"kunshan.invalid","cc":"CN","distance":0},{"host":"beijing.invalid","cc":"CN","distance":1200}]`
			return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(body))}, nil
		default:
			return &http.Response{StatusCode: http.StatusOK, Body: io.NopCloser(strings.NewReader(strings.Repeat("x", 4096)))}, nil
		}
	})}
	servers, err := tester.speedtestNetCandidates(context.Background(), "")
	if err != nil || len(servers) != 2 || servers[0].Distance != nil || servers[1].Distance != nil {
		t.Fatalf("unverified directory distances leaked into fallback: %+v, %v", servers, err)
	}
	servers[0].Latency, servers[1].Latency = 90, 12
	picked, ok := tester.selectHealthySpeedtestServer(context.Background(), servers)
	if !ok || picked.Host != "beijing.invalid" {
		t.Fatalf("expected fastest reachable server, got %+v", picked)
	}
}
