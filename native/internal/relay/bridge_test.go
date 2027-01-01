package relay

import (
	"context"
	"errors"
	"strings"
	"testing"
)

func TestPhoneBridgeRequiresPreboundLocalPeer(t *testing.T) {
	cfg := Config{Token: strings.Repeat("00", 32)}
	_, _, _, err := Bridge(context.Background(), cfg, nil)
	if !errors.Is(err, errMissingLocalPeer) {
		t.Fatalf("expected a prebound local peer error, got %v", err)
	}
}
