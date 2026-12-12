package libcore

import (
	"context"
	"crypto/tls"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"github.com/miekg/dns"
	sbDNS "github.com/sagernet/sing-box/dns"
	"github.com/sagernet/sing-box/dns/transport"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/transport/v2raygrpclite"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type loopbackTLSDialer struct {
	N.Dialer
	config *tls.Config
}

func (d loopbackTLSDialer) DialContext(ctx context.Context, network string, addr M.Socksaddr) (net.Conn, error) {
	return (&tls.Dialer{Config: d.config}).DialContext(ctx, network, addr.String())
}

// Exercise the actual upstream DoH transport without relying on public resolvers.
func TestDoHNegotiationAndReset(t *testing.T) {
	for _, h2 := range []bool{true, false} {
		t.Run(fmt.Sprintf("http2=%t", h2), func(t *testing.T) {
			srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				defer r.Body.Close()
				data, err := io.ReadAll(r.Body)
				var q dns.Msg
				if err != nil || q.Unpack(data) != nil || len(q.Question) != 1 || r.URL.Path != "/dns-query" || (r.ProtoMajor == 2) != h2 {
					http.Error(w, "invalid DNS request or negotiated protocol", 400)
					return
				}
				reply := new(dns.Msg).SetReply(&q)
				packet, err := reply.Pack()
				if err != nil {
					t.Error(err)
					return
				}
				w.Header().Set("Content-Type", transport.MimeType)
				w.Write(packet)
			}))
			srv.EnableHTTP2 = h2
			srv.StartTLS()
			defer srv.Close()
			target, err := url.Parse(srv.URL + "/dns-query")
			if err != nil {
				t.Fatal(err)
			}
			cfg := srv.Client().Transport.(*http.Transport).TLSClientConfig.Clone()
			cfg.NextProtos = []string{"h2", "http/1.1"}
			resolver := transport.NewHTTPSRaw(sbDNS.TransportAdapter{}, nil, loopbackTLSDialer{N.SystemDialer, cfg}, target, make(http.Header), M.ParseSocksaddr(target.Host), nil)
			defer resolver.Reset()
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			defer cancel()
			for i, qtype := range []uint16{dns.TypeA, dns.TypeAAAA, dns.TypeA} {
				if i == 2 {
					resolver.Reset()
				}
				query := new(dns.Msg).SetQuestion("ownbox.test.", qtype)
				reply, err := resolver.Exchange(ctx, query)
				if err != nil {
					t.Fatal(err)
				}
				if !reply.Response || len(reply.Question) != 1 || reply.Question[0] != query.Question[0] {
					t.Fatalf("unexpected DNS reply: %v", reply)
				}
			}
		})
	}
}

// A server may send an empty gRPC frame before the first nonempty payload.
func TestGRPCLiteEmptyFrame(t *testing.T) {
	srv := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer r.Body.Close()
		var request [8]byte
		if _, err := io.ReadFull(r.Body, request[:]); err != nil || r.ProtoMajor != 2 || r.URL.Path != "/test/Tun" || request[7] != 'Q' {
			http.Error(w, "unexpected gRPC stream", 400)
			return
		}
		w.Header().Set("Content-Type", "application/grpc")
		w.Write([]byte{0, 0, 0, 0, 0, 0, 0, 0, 0, 3, 10, 1, 'R'})
		w.(http.Flusher).Flush()
	}))
	srv.Config.Protocols = new(http.Protocols)
	srv.Config.Protocols.SetUnencryptedHTTP2(true)
	srv.Start()
	defer srv.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	client := v2raygrpclite.NewClient(ctx, N.SystemDialer, M.ParseSocksaddr(srv.Listener.Addr().String()), option.V2RayGRPCOptions{ServiceName: "test"}, nil)
	defer client.Close()
	conn, err := client.DialContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	if _, err = conn.Write([]byte{'Q'}); err != nil {
		t.Fatal(err)
	}
	var response [1]byte
	if _, err = io.ReadFull(conn, response[:]); err != nil || response[0] != 'R' {
		t.Fatalf("gRPC reply %q, err %v", response, err)
	}
}
