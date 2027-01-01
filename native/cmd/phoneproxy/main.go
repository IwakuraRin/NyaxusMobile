package main

import (
	"bytes"
	"conesaas.local/mobile/internal/relay"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/pem"
	"errors"
	"flag"
	"fmt"
	"github.com/quic-go/quic-go"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"time"

	policy "conesaas.local/mobile/internal/transport"
	"github.com/quic-go/quic-go/http3"
)

func main() {
	authority := flag.String("authority", "", "only permitted HTTPS host:port")
	ca := flag.String("ca", "", "explicit trust bundle for private deployments")
	route := flag.String("relay-config", "", "force the guest connection through a paired relay")
	flag.Parse()
	if _, _, err := net.SplitHostPort(*authority); err != nil {
		log.Fatal(err)
	}
	ln, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		log.Fatal(err)
	}
	clientTLS := policy.TLS()
	var pairedKey []byte
	if *route != "" && *ca == "" {
		log.Fatal("paired guest certificate required")
	}
	if *ca != "" {
		bundle, err := os.ReadFile(*ca)
		if err != nil {
			log.Fatal(err)
		}
		clientTLS.RootCAs = x509.NewCertPool()
		if !clientTLS.RootCAs.AppendCertsFromPEM(bundle) {
			log.Fatal("invalid CA")
		}
		if *route != "" {
			block, rest := pem.Decode(bundle)
			if block == nil || block.Type != "CERTIFICATE" || len(bytes.TrimSpace(rest)) != 0 {
				log.Fatal("expected one guest certificate")
			}
			cert, err := x509.ParseCertificate(block.Bytes)
			if err != nil {
				log.Fatal(err)
			}
			pairedKey = cert.RawSubjectPublicKeyInfo
		}
	}
	clientTLS.VerifyConnection = func(cs tls.ConnectionState) error {
		if pairedKey != nil && (len(cs.PeerCertificates) == 0 || !bytes.Equal(cs.PeerCertificates[0].RawSubjectPublicKeyInfo, pairedKey)) {
			return errors.New("guest public key mismatch")
		}
		if cs.CurveID != tls.X25519MLKEM768 || cs.NegotiatedProtocol != "h3" {
			return errors.New("unexpected handshake")
		}
		log.Printf("QUIC TLS 1.3 %s %s", cs.NegotiatedProtocol, cs.CurveID)
		return nil
	}
	h3 := &http3.Transport{TLSClientConfig: clientTLS, QUICConfig: policy.QUIC()}
	if *route != "" {
		cfg, err := relay.ReadConfig(*route)
		if err != nil {
			log.Fatal(err)
		}
		// Bind the inner QUIC socket before starting the bridge so no other
		// loopback process can claim the relay's local peer by sending first.
		peer, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
		if err != nil {
			log.Fatal(err)
		}
		defer peer.Close()
		bridge, stop, _, err := relay.Bridge(context.Background(), cfg, peer.LocalAddr().(*net.UDPAddr))
		if err != nil {
			log.Fatal(err)
		}
		defer stop()
		transport := &quic.Transport{Conn: peer}
		defer transport.Close()
		h3.Dial = func(ctx context.Context, _ string, tc *tls.Config, q *quic.Config) (*quic.Conn, error) {
			return transport.Dial(ctx, bridge, tc, q)
		}
	}
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != "CONNECT" || !strings.EqualFold(r.Host, *authority) {
			http.Error(w, "destination denied", 403)
			return
		}
		ctx, cancel := context.WithCancel(r.Context())
		defer cancel()
		reader, writer := io.Pipe()
		defer reader.Close()
		defer writer.Close()
		req := &http.Request{Method: "CONNECT", URL: &url.URL{Scheme: "https", Host: *authority}, Host: *authority, Header: make(http.Header), Body: reader, ContentLength: -1}
		res, err := h3.RoundTrip(req.WithContext(ctx))
		if err != nil {
			log.Printf("QUIC handshake or CONNECT failed: %v", err)
			http.Error(w, "secure transport unavailable", 502)
			return
		}
		defer res.Body.Close()
		if res.StatusCode != 200 {
			http.Error(w, "tunnel refused", 502)
			return
		}
		conn, buf, err := http.NewResponseController(w).Hijack()
		if err != nil {
			return
		}
		defer conn.Close()
		fmt.Fprint(buf, "HTTP/1.1 200 Connection Established\r\n\r\n")
		if buf.Flush() != nil {
			return
		}
		go func() { _, err := io.Copy(writer, buf.Reader); writer.CloseWithError(err) }()
		io.Copy(conn, res.Body)
	})
	fmt.Println(ln.Addr().(*net.TCPAddr).Port)
	go func() { io.Copy(io.Discard, os.Stdin); os.Exit(0) }()
	log.Fatal((&http.Server{Handler: handler, ReadHeaderTimeout: 8 * time.Second}).Serve(ln))
}
