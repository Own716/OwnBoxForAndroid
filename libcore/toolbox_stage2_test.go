package libcore

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/json"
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
