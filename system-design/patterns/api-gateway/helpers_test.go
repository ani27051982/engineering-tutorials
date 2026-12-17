// Shared test helpers: a gateway in front of the in-memory fake services,
// with a manual clock, a fixed signing key, counted request ids and a
// backoff sleep that returns at once (and records how long it would wait).
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"tutorials/system-design/patterns/api-gateway/internal/services"
)

var t0 = time.Date(2026, 1, 1, 12, 0, 0, 0, time.UTC)

type rig struct {
	g      *Gateway
	clock  *ManualClock
	keys   *KeyRing
	svc    *services.Set
	mem    *services.MemoryTransport
	cache  *ResponseCache
	sleeps []time.Duration
	mu     sync.Mutex
}

// newRig builds a gateway; edit may change the options and config first.
func newRig(t *testing.T, edit func(*Options, *Config)) *rig {
	t.Helper()
	r := &rig{clock: NewManualClock(t0), svc: services.NewSet()}
	r.mem = r.svc.Memory()
	r.keys = NewKeyRing(r.clock.Now)
	if err := r.keys.AddKey("k1", []byte("0123456789abcdef-k1")); err != nil {
		t.Fatal(err)
	}
	_ = r.keys.Activate("k1")
	r.cache = NewResponseCache(1000, 64<<10, r.clock.Now)
	var ids atomic.Int64
	opts := Options{
		Instance: "gw-test", Clock: r.clock.Now, Keys: r.keys,
		Limiter: NewLocalLimiter(Limits{Rate: 100, Burst: 100}), Cache: r.cache,
		NewTransport: func(UpstreamSpec) http.RoundTripper { return r.mem },
		Backoff:      NewBackoff(25*time.Millisecond, time.Second, 7),
		Sleep: func(_ context.Context, d time.Duration) error {
			r.mu.Lock()
			r.sleeps = append(r.sleeps, d)
			r.mu.Unlock()
			return nil
		},
		RequestID:  func() string { return fmt.Sprintf("req-%d", ids.Add(1)) },
		AdminToken: "admin-secret",
	}
	u := services.MemoryURLs()
	cfg := DemoConfig(u["users"], u["orders"], u["catalog"])
	if edit != nil {
		edit(&opts, &cfg)
	}
	g, err := New(cfg, opts)
	if err != nil {
		t.Fatal(err)
	}
	r.g = g
	return r
}

func (r *rig) token(t *testing.T, sub string) string {
	t.Helper()
	tok, err := r.keys.Sign(Claims{Subject: sub, Expiry: r.clock.Now().Add(time.Hour).Unix()})
	if err != nil {
		t.Fatal(err)
	}
	return tok
}

// do sends one request through the gateway's full handler.
func (r *rig) do(method, target, token, body string, hdr ...string) *httptest.ResponseRecorder {
	var rd io.Reader
	if body != "" {
		rd = strings.NewReader(body)
	}
	req := httptest.NewRequest(method, target, rd)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for i := 0; i+1 < len(hdr); i += 2 {
		if hdr[i] == "Host" {
			req.Host = hdr[i+1]
			continue
		}
		req.Header.Set(hdr[i], hdr[i+1])
	}
	rec := httptest.NewRecorder()
	r.g.Handler().ServeHTTP(rec, req)
	return rec
}

func metricsText(g *Gateway) string { return g.M.Registry.String() }
