//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the API gateway lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	gw "tutorials/system-design/patterns/api-gateway"
	"tutorials/system-design/patterns/api-gateway/internal/scenarios"
	"tutorials/system-design/patterns/api-gateway/internal/services"
)

// TestGoldenFiles re-runs every worked example and the load-test
// simulation and compares with the committed JSON. A failure means
// behaviour changed; if that was intended, run `make golden` and review
// the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// TestLoadTestHeadlines pins the claims the README makes about the
// simulation, so a change that breaks a claim fails with a clear message.
func TestLoadTestHeadlines(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("golden", "load_test_simulation.json"))
	if err != nil {
		t.Fatal(err)
	}
	var g struct {
		Instances  []map[string]any `json:"instances"`
		RateLimits []map[string]any `json:"rate_limits"`
		Isolation  []map[string]any `json:"isolation"`
	}
	_ = json.Unmarshal(raw, &g)
	f := func(m map[string]any, k string) float64 { return m[k].(float64) }
	if one, four := f(g.Instances[0], "overhead_p99_ms"), f(g.Instances[1], "overhead_p99_ms"); four >= one {
		t.Errorf("4 instances should cut overhead p99: %v vs %v", four, one)
	}
	if nopool, pool := f(g.Instances[2], "overhead_p50_ms"), f(g.Instances[1], "overhead_p50_ms"); nopool <= pool {
		t.Errorf("no pooling should add overhead: %v vs %v", nopool, pool)
	}
	if lost, failed := f(g.Instances[3], "lost_to_instance_crash"), f(g.Instances[3], "error_pct"); lost <= 0 || failed >= 5 {
		t.Errorf("one crash of four: %v requests lost, %v%% errors, want some and under 5%%", lost, failed)
	}
	if acc := f(g.RateLimits[1], "rate_limit_accuracy"); acc < 3.5 {
		t.Errorf("local buckets on 4 instances should let about 4x through, got %v", acc)
	}
	if acc := f(g.RateLimits[2], "rate_limit_accuracy"); acc > 1.1 {
		t.Errorf("synced buckets should stay within 10%% of the limit, got %v", acc)
	}
	if none, full := f(g.Isolation[0], "healthy_routes_error_pct"), f(g.Isolation[2], "healthy_routes_error_pct"); full != 0 || none < 10 {
		t.Errorf("healthy routes: %v%% errors unprotected, %v%% protected", none, full)
	}
}

func newGateway(t *testing.T, edit func(*gw.Options, *gw.Config)) (*gw.Gateway, *services.Set, *gw.KeyRing) {
	t.Helper()
	svc := services.NewSet()
	mem := svc.Memory()
	keys := gw.NewKeyRing(nil)
	_ = keys.Rotate("k1", []byte("regression-secret-01"), 0)
	u := services.MemoryURLs()
	cfg := gw.DemoConfig(u["users"], u["orders"], u["catalog"])
	opts := gw.Options{Keys: keys, Cache: gw.NewResponseCache(100, 64<<10, nil),
		NewTransport: func(gw.UpstreamSpec) http.RoundTripper { return mem },
		Sleep:        func(context.Context, time.Duration) error { return nil }}
	if edit != nil {
		edit(&opts, &cfg)
	}
	g, err := gw.New(cfg, opts)
	if err != nil {
		t.Fatal(err)
	}
	return g, svc, keys
}

func send(g *gw.Gateway, method, target, token, body string, hdr ...string) *httptest.ResponseRecorder {
	var rd io.Reader
	if body != "" {
		rd = strings.NewReader(body)
	}
	req := httptest.NewRequest(method, target, rd)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for i := 0; i+1 < len(hdr); i += 2 {
		req.Header.Set(hdr[i], hdr[i+1])
	}
	rec := httptest.NewRecorder()
	g.Handler().ServeHTTP(rec, req)
	return rec
}

func token(t *testing.T, k *gw.KeyRing, sub string) string {
	tok, err := k.Sign(gw.Claims{Subject: sub, Expiry: time.Now().Add(time.Hour).Unix()})
	if err != nil {
		t.Fatal(err)
	}
	return tok
}

// Bug: routes were matched with strings.HasPrefix, so /api/v1/usersx/7
// (another service's path) was sent to the users service.
func TestRegression_PrefixMatchRespectsSegmentBoundary(t *testing.T) {
	g, _, _ := newGateway(t, nil)
	if _, err := g.Table().Match("", "GET", "/api/v1/usersx/7"); err == nil {
		t.Fatal("/api/v1/usersx must not match the /api/v1/users route")
	}
}

// Bug: the cache key had no client in it, so the first client's GET
// /api/v1/users/me response was served to everyone after it.
func TestRegression_CacheKeyIncludesClientOnAuthenticatedRoutes(t *testing.T) {
	g, svc, keys := newGateway(t, nil)
	send(g, "GET", "/api/v1/users/1", token(t, keys, "alice"), "")
	rec := send(g, "GET", "/api/v1/users/1", token(t, keys, "bob"), "")
	if rec.Header().Get("X-Cache") == "HIT" || svc.Users.Calls.Load() != 2 {
		t.Fatal("bob was served alice's cached response")
	}
}

// Bug: a retried PUT reached the upstream with an empty body, because the
// first attempt had consumed the request body.
func TestRegression_RetryResendsRequestBody(t *testing.T) {
	g, svc, keys := newGateway(t, nil)
	svc.Users.Faults.FailNext(1)
	rec := send(g, "PUT", "/api/v1/users/3", token(t, keys, "alice"), `{"name":"Three"}`)
	if rec.Code != 200 || !strings.Contains(rec.Body.String(), "Three") || svc.Users.Calls.Load() != 2 {
		t.Fatalf("retried PUT: %d %s (calls %d)", rec.Code, rec.Body, svc.Users.Calls.Load())
	}
}

// Bug: the retry loop retried every method after a timeout, so a slow
// orders service created the same order up to three times.
func TestRegression_PostNotRetriedAfterTimeout(t *testing.T) {
	g, svc, keys := newGateway(t, func(_ *gw.Options, c *gw.Config) {
		for i := range c.Routes {
			if c.Routes[i].Name == "orders" {
				c.Routes[i].TryTimeoutMs, c.Routes[i].TimeoutMs = 50, 500
			}
		}
	})
	svc.Orders.Faults.SetDelayAfter(200 * time.Millisecond)
	send(g, "POST", "/api/v1/orders", token(t, keys, "alice"), `{"user":"1","total_cents":1}`)
	if svc.Orders.Created.Load() != 1 || svc.Orders.Calls.Load() != 1 {
		t.Fatalf("created %d orders in %d calls", svc.Orders.Created.Load(), svc.Orders.Calls.Load())
	}
}

// Bug: the bulkhead slot was released only on errors, so after
// MaxConcurrent successful requests the upstream looked full forever.
func TestRegression_BulkheadSlotReleasedWhenBodyClosed(t *testing.T) {
	g, _, keys := newGateway(t, func(o *gw.Options, c *gw.Config) {
		o.Cache = nil
		c.Upstreams[1].MaxConcurrent = 2 // orders
	})
	tok := token(t, keys, "alice")
	for i := 0; i < 10; i++ {
		if rec := send(g, "GET", "/api/v1/orders?user=1", tok, ""); rec.Code != 200 {
			t.Fatalf("request %d: %d %s", i, rec.Code, rec.Header().Get("X-Gateway-Error"))
		}
	}
	if n := g.Upstream("orders").Bulkhead.InUse(); n != 0 {
		t.Fatalf("%d slots still taken", n)
	}
}

// Bug: when the client of a half-open probe disconnected, the probe slot
// was never freed and the breaker stayed half-open, refusing everything.
func TestRegression_HalfOpenProbeFreedOnClientCancel(t *testing.T) {
	clock := gw.NewManualClock(time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC))
	g, svc, keys := newGateway(t, func(o *gw.Options, c *gw.Config) {
		o.Clock = clock.Now
		o.Cache = nil
		o.Breaker = gw.BreakerConfig{ConsecutiveFailures: 1, Window: 1, OpenFor: time.Second, HalfOpenProbes: 1}
		for i := range c.Routes {
			c.Routes[i].Retries = 0
		}
	})
	_ = keys
	tok := token(t, keys, "alice")
	svc.Users.Faults.FailNext(1)
	send(g, "GET", "/api/v1/users/1", tok, "")
	clock.Advance(time.Second)
	svc.Users.Faults.SetHang(true)
	ctx, cancel := context.WithCancel(context.Background())
	req := httptest.NewRequest("GET", "/api/v1/users/1", nil).WithContext(ctx)
	req.Header.Set("Authorization", "Bearer "+tok)
	done := make(chan struct{})
	go func() { g.Handler().ServeHTTP(httptest.NewRecorder(), req); close(done) }()
	time.Sleep(20 * time.Millisecond)
	cancel()
	<-done
	svc.Users.Faults.Reset()
	if rec := send(g, "GET", "/api/v1/users/1", tok, ""); rec.Code != 200 {
		t.Fatalf("after a cancelled probe the next probe must go through: %d %s", rec.Code, rec.Header().Get("X-Gateway-Error"))
	}
}

// Bug: SyncedLimiter clamped drained buckets at zero tokens, so when
// four instances all spent their buckets, the debt was forgotten and the
// client got four times the limit.
func TestRegression_SyncedLimiterKeepsDebt(t *testing.T) {
	store := gw.NewSyncStore()
	start := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	var ls []*gw.SyncedLimiter
	for _, id := range []string{"a", "b", "c", "d"} {
		ls = append(ls, gw.NewSyncedLimiter(id, gw.Limits{Rate: 10, Burst: 10}, store, 0))
	}
	allowed := 0
	for i := 0; i < 4000; i++ { // 400 req/s for 10 s against a 10 req/s limit
		now := start.Add(time.Duration(i) * 2500 * time.Microsecond)
		if i%40 == 0 {
			for _, l := range ls {
				l.Sync(now)
			}
		}
		if ls[i%4].Allow("x", "", now).Allowed {
			allowed++
		}
	}
	if allowed > 140 { // exact: 10 + 10 s x 10/s = 110
		t.Fatalf("allowed %d, the limit is about 110", allowed)
	}
}

// Bug: a reload with an unknown upstream replaced the table anyway, and
// every route started answering 502.
func TestRegression_BadReloadKeepsOldTable(t *testing.T) {
	g, _, _ := newGateway(t, nil)
	cfg := g.Table().Config
	cfg.Version = 2
	cfg.Routes = append([]gw.RouteSpec(nil), cfg.Routes...)
	cfg.Routes[0].Upstream = "ghost"
	if g.Apply(cfg) == nil || g.Table().Version != 1 {
		t.Fatal("bad config accepted")
	}
	if rec := send(g, "GET", "/api/v1/catalog/sku-1", "", ""); rec.Code != 200 {
		t.Fatalf("old table should still serve: %d", rec.Code)
	}
}

// Bug: the client's X-Request-Id went into logs and headers unchecked, so
// a value with a newline split one log line in two.
func TestRegression_RequestIDIsSanitized(t *testing.T) {
	g, _, _ := newGateway(t, nil)
	rec := send(g, "GET", "/api/v1/catalog/sku-1", "", "", "X-Request-Id", "abc\ninjected")
	if id := rec.Header().Get("X-Request-Id"); strings.ContainsAny(id, "\n ") || id == "" {
		t.Fatalf("request id %q", id)
	}
}
