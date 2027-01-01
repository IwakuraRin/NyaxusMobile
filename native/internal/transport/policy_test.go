package transport

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"net"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/quic-go/quic-go/http3"
)

func TestHandshake(t *testing.T) {
	fixture := httptest.NewTLSServer(http.NotFoundHandler())
	fixture.Close()
	roots := x509.NewCertPool()
	roots.AddCert(fixture.Certificate())
	socket, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	config := TLS()
	config.Certificates = fixture.TLS.Certificates
	server := &http3.Server{TLSConfig: config, QUICConfig: QUIC(), Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.TLS.CurveID != tls.X25519MLKEM768 || r.TLS.Version != tls.VersionTLS13 || r.ProtoMajor != 3 {
			t.Error("unexpected transport")
		}
		w.WriteHeader(204)
	})}
	go server.Serve(socket)
	defer socket.Close()
	defer server.Close()
	for _, test := range []struct {
		name     string
		group    tls.CurveID
		roots    *x509.CertPool
		hostname string
		ok       bool
	}{
		{"hybrid", tls.X25519MLKEM768, roots, "", true}, {"classical", tls.X25519, roots, "", false}, {"untrusted", tls.X25519MLKEM768, x509.NewCertPool(), "", false}, {"wrong-host", tls.X25519MLKEM768, roots, "wrong.invalid", false},
	} {
		t.Run(test.name, func(t *testing.T) {
			cfg := TLS()
			cfg.RootCAs = test.roots
			cfg.CurvePreferences = []tls.CurveID{test.group}
			cfg.ServerName = test.hostname
			tr := &http3.Transport{TLSClientConfig: cfg, QUICConfig: QUIC()}
			defer tr.Close()
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			defer cancel()
			req, _ := http.NewRequestWithContext(ctx, "GET", "https://"+socket.LocalAddr().String(), nil)
			res, err := tr.RoundTrip(req)
			if err == nil {
				defer res.Body.Close()
				if res.StatusCode != 204 {
					t.Fatal(res.Status)
				}
			}
			if (err == nil) != test.ok {
				t.Fatalf("unexpected handshake outcome: %v", err)
			}
		})
	}
}
