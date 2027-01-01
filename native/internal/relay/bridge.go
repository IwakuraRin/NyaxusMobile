// Package relay connects the local phone proxy to a paired desktop relay.
package relay

import (
	"context"
	"crypto/x509"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"sync"
	"time"

	policy "conesaas.local/mobile/internal/transport"
	"github.com/quic-go/quic-go"
)

const phoneRole byte = 0
const protocol = "cone-remote-relay/1"

var errMissingLocalPeer = errors.New("prebound local UDP peer required")

type Config struct {
	Address     string
	Token       string
	Certificate string
}

func token(s string) ([]byte, error) {
	b, e := hex.DecodeString(s)
	if e != nil || len(b) != 32 {
		return nil, errors.New("route token must contain 32 random bytes")
	}
	return b, nil
}
func ReadConfig(path string) (Config, error) {
	var c Config
	b, e := os.ReadFile(path)
	if e == nil {
		e = json.Unmarshal(b, &c)
	}
	return c, e
}
func outer() *quic.Config {
	q := policy.QUIC()
	q.KeepAlivePeriod = 5 * time.Second
	q.MaxIncomingStreams = 1
	q.MaxIncomingUniStreams = -1
	return q
}

// Bridge exposes an ephemeral loopback socket and exchanges datagrams only
// with the caller's prebound local UDP peer.
func Bridge(ctx context.Context, cfg Config, remote *net.UDPAddr) (*net.UDPAddr, func(), <-chan struct{}, error) {
	if remote == nil {
		return nil, nil, nil, errMissingLocalPeer
	}
	key, e := token(cfg.Token)
	if e != nil {
		return nil, nil, nil, e
	}
	roots := x509.NewCertPool()
	if !roots.AppendCertsFromPEM([]byte(cfg.Certificate)) {
		return nil, nil, nil, errors.New("missing relay CA")
	}
	tc := policy.TLS()
	tc.NextProtos = []string{protocol}
	tc.RootCAs = roots
	conn, e := quic.DialAddr(ctx, cfg.Address, tc, outer())
	if e != nil {
		return nil, nil, nil, e
	}
	local, e := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if e != nil {
		conn.CloseWithError(1, "socket")
		return nil, nil, nil, e
	}
	finished := make(chan struct{})
	var once sync.Once
	stop := func() { once.Do(func() { local.Close(); conn.CloseWithError(0, "closed"); close(finished) }) }
	s, e := conn.OpenStreamSync(ctx)
	if e != nil {
		stop()
		return nil, nil, nil, e
	}
	s.SetDeadline(time.Now().Add(5 * time.Second))
	_, e = s.Write(append([]byte{phoneRole}, key...))
	var ack [1]byte
	if e == nil {
		_, e = io.ReadFull(s, ack[:])
	}
	if e != nil || ack[0] != 1 {
		stop()
		return nil, nil, nil, fmt.Errorf("route registration failed: %v", e)
	}
	s.SetDeadline(time.Time{})
	go func() {
		defer stop()
		buf := make([]byte, 65537)
		for {
			n, addr, e := local.ReadFromUDP(buf[2:])
			if e != nil {
				return
			}
			if addr.String() != remote.String() || n == 0 {
				continue
			}
			binary.BigEndian.PutUint16(buf, uint16(n))
			if _, e = s.Write(buf[:n+2]); e != nil {
				return
			}
		}
	}()
	go func() {
		defer stop()
		buf := make([]byte, 65535)
		for {
			var size [2]byte
			if _, e := io.ReadFull(s, size[:]); e != nil {
				return
			}
			n := int(binary.BigEndian.Uint16(size[:]))
			if n == 0 {
				return
			}
			if _, e := io.ReadFull(s, buf[:n]); e != nil {
				return
			}
			if _, e := local.WriteToUDP(buf[:n], remote); e != nil {
				return
			}
		}
	}()
	go func() {
		select {
		case <-ctx.Done():
		case <-conn.Context().Done():
		}
		stop()
	}()
	return local.LocalAddr().(*net.UDPAddr), stop, finished, nil
}
