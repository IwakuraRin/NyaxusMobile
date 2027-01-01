package transport

import (
	"crypto/tls"
	"github.com/quic-go/quic-go"
)

func TLS() *tls.Config {
	return &tls.Config{MinVersion: tls.VersionTLS13, CurvePreferences: []tls.CurveID{tls.X25519MLKEM768}, SessionTicketsDisabled: true}
}
func QUIC() *quic.Config { return &quic.Config{Versions: []quic.Version{quic.Version1}} }
