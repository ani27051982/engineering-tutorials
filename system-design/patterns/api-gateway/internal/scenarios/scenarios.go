// Package scenarios holds the worked examples of the lesson. Each one runs
// the real gateway in front of the in-memory fake services (manual clock,
// counted request ids, no real sleeping between retries) and returns a
// value that is stored as tests/regression/golden/<name>.json. The demo
// prints them, the golden generator writes them, the regression tests run
// them again and compare. One place for the scripts means the three can
// never drift apart.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"time"

	gw "tutorials/system-design/patterns/api-gateway"
	"tutorials/system-design/patterns/api-gateway/internal/services"
	"tutorials/system-design/patterns/api-gateway/internal/sim"
)

// Golden maps a golden-file name (without .json) to its value.
type Golden map[string]any

// Names lists the scenarios in the order the demo prints them.
var Names = []string{"routing_and_reload", "auth_and_key_rotation", "rate_limiting", "resilience", "cache_and_aggregation"}

// All runs every worked example plus the load-test simulation.
func All() Golden {
	g := Golden{}
	for _, n := range Names {
		g[n] = Run(n)
	}
	g["load_test_simulation"] = LoadTestSimulation()
	return g
}

// Run runs one worked example by name.
func Run(name string) any {
	switch name {
	case "routing_and_reload":
		return RoutingAndReload()
	case "auth_and_key_rotation":
		return AuthAndKeyRotation()
	case "rate_limiting":
		return RateLimiting()
	case "resilience":
		return Resilience()
	case "cache_and_aggregation":
		return CacheAndAggregation()
	}
	panic("unknown scenario " + name)
}

// LoadTestSimulation runs the three simulated comparisons.
func LoadTestSimulation() map[string]any {
	return map[string]any{
		"workload":    sim.Workload(),
		"instances":   sim.RunAll(sim.Fleet()),
		"rate_limits": sim.RunAll(sim.RateLimits()),
		"isolation":   sim.RunAll(sim.Isolation()),
	}
}

// ---------------------------------------------------------------------------
// rig: one deterministic gateway over the in-memory services

var t0 = time.Date(2026, 1, 1, 12, 0, 0, 0, time.UTC)

type rig struct {
	g      *gw.Gateway
	clock  *gw.ManualClock
	keys   *gw.KeyRing
	svc    *services.Set
	mem    *services.MemoryTransport
	mu     sync.Mutex
	sleeps []time.Duration
}

func newRig(limits gw.Limits, edit func(*gw.Config)) *rig {
	r := &rig{clock: gw.NewManualClock(t0), svc: services.NewSet()}
	r.mem = r.svc.Memory()
	r.keys = gw.NewKeyRing(r.clock.Now)
	_ = r.keys.AddKey("k1", []byte("lesson-key-one-0001"))
	_ = r.keys.Activate("k1")
	u := services.MemoryURLs()
	cfg := gw.DemoConfig(u["users"], u["orders"], u["catalog"])
	// Shorter timeouts than the demo server, so examples with a hanging
	// upstream finish in a fraction of a second.
	for i := range cfg.Routes {
		switch cfg.Routes[i].Name {
		case "catalog":
			cfg.Routes[i].TimeoutMs, cfg.Routes[i].TryTimeoutMs = 350, 100
		case "profile":
			cfg.Routes[i].TimeoutMs, cfg.Routes[i].TryTimeoutMs = 150, 120
		}
	}
	if edit != nil {
		edit(&cfg)
	}
	ids := 0
	var idMu sync.Mutex
	g, err := gw.New(cfg, gw.Options{
		Instance: "gw-a", Clock: r.clock.Now, Keys: r.keys,
		Limiter: gw.NewLocalLimiter(limits), Cache: gw.NewResponseCache(1000, 64<<10, r.clock.Now),
		NewTransport: func(gw.UpstreamSpec) http.RoundTripper { return r.mem },
		Backoff:      gw.NewBackoff(25*time.Millisecond, time.Second, 7),
		Breaker:      gw.BreakerConfig{ConsecutiveFailures: 3, Window: 20, MinCalls: 10, FailureRatio: 0.5, OpenFor: 5 * time.Second, HalfOpenProbes: 2},
		Sleep: func(_ context.Context, d time.Duration) error {
			r.mu.Lock()
			r.sleeps = append(r.sleeps, d)
			r.mu.Unlock()
			return nil
		},
		RequestID: func() string {
			idMu.Lock()
			defer idMu.Unlock()
			ids++
			return fmt.Sprintf("req-%04d", ids)
		},
	})
	if err != nil {
		panic(err)
	}
	r.g = g
	return r
}

func (r *rig) token(sub string, ttl time.Duration) string {
	tok, err := r.keys.Sign(gw.Claims{Subject: sub, Expiry: r.clock.Now().Add(ttl).Unix()})
	if err != nil {
		panic(err)
	}
	return tok
}

// Step is one request and what came back.
type Step struct {
	At       string            `json:"at,omitempty"`
	Request  string            `json:"request"`
	Client   string            `json:"client,omitempty"`
	Status   int               `json:"status"`
	Reason   string            `json:"reason,omitempty"`
	ServedBy string            `json:"served_by,omitempty"`
	Cache    string            `json:"cache,omitempty"`
	Headers  map[string]string `json:"headers,omitempty"`
	Body     any               `json:"body,omitempty"`
	Note     string            `json:"note,omitempty"`
}

func do(g http.Handler, method, target, token, body string, hdr ...string) *httptest.ResponseRecorder {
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
		} else {
			req.Header.Set(hdr[i], hdr[i+1])
		}
	}
	rec := httptest.NewRecorder()
	g.ServeHTTP(rec, req)
	return rec
}

func (r *rig) step(method, target, client, token, body string, hdr ...string) Step {
	rec := do(r.g.Handler(), method, target, token, body, hdr...)
	s := Step{At: r.at(), Request: method + " " + target, Client: client,
		Status: rec.Code, Reason: rec.Header().Get("X-Gateway-Error"), Cache: rec.Header().Get("X-Cache")}
	if s.Cache != "HIT" { // a hit carries the stored copy's headers; the upstream was not called
		s.ServedBy = rec.Header().Get("X-Served-By")
	}
	return s
}

func (r *rig) at() string { return fmt.Sprintf("+%gs", r.clock.Now().Sub(t0).Seconds()) }

// nonEmpty keeps the headers that were set.
func nonEmpty(kv ...string) map[string]string {
	out := map[string]string{}
	for i := 0; i+1 < len(kv); i += 2 {
		if kv[i+1] != "" {
			out[kv[i]] = kv[i+1]
		}
	}
	if len(out) == 0 {
		return nil
	}
	return out
}

func decode(b []byte) any {
	var v any
	if json.Unmarshal(b, &v) != nil {
		return strings.TrimSpace(string(b))
	}
	return v
}

// ---------------------------------------------------------------------------
// 1. routing and hot reload

// RoutingAndReload shows which route serves which request (host, longest
// prefix, version, method) and a hot reload under traffic.
func RoutingAndReload() map[string]any {
	r := newRig(gw.Limits{Rate: 1000, Burst: 1000}, nil)
	tok := r.token("alice", time.Hour)
	type lookup struct {
		Host         string `json:"host,omitempty"`
		Request      string `json:"request"`
		Route        string `json:"route"`
		UpstreamPath string `json:"upstream_path,omitempty"`
		Status       int    `json:"status"`
		Note         string `json:"note"`
	}
	cases := []struct{ host, method, path, note string }{
		{"", "GET", "/api/v1/users/7", "prefix /api/v1/users, rewritten to /users"},
		{"", "GET", "/api/v2/users/7", "version 2 of the same resource"},
		{"", "GET", "/api/users/7", "unversioned path, served by v1 with a Deprecation header"},
		{"", "GET", "/api/v1/usersx/7", "prefixes match on segment boundaries only"},
		{"", "DELETE", "/api/v1/users/7", "the route exists but not for DELETE"},
		{"shop.example.com", "GET", "/items/sku-3", "exact host route"},
		{"acme.partners.example.com", "GET", "/catalog/sku-3", "wildcard host route"},
		{"", "GET", "/api/v1/profile/7", "aggregate route: users + orders"},
	}
	var lookups []lookup
	for _, c := range cases {
		l := lookup{Host: c.host, Request: c.method + " " + c.path, Note: c.note}
		if rt, err := r.g.Table().Match(c.host, c.method, c.path); err == nil {
			l.Route = rt.Name
			if len(rt.Aggregate) == 0 {
				l.UpstreamPath = rt.RewritePath(c.path)
			}
		} else {
			l.Route = "(" + err.Error() + ")"
		}
		l.Status = do(r.g.Handler(), c.method, c.path, tok, "", "Host", c.host).Code
		lookups = append(lookups, l)
	}

	// Hot reload under traffic: 20 config versions alternate the catalog
	// route between two rewrites while 400 requests run in 8 goroutines.
	served := map[string]int{}
	var mu sync.Mutex
	var wg sync.WaitGroup
	errors := 0
	var reloads sync.WaitGroup
	reloads.Add(1)
	go func() {
		defer reloads.Done()
		for v := 2; v <= 21; v++ {
			cfg := r.g.Table().Config
			cfg.Version = v
			cfg.Routes = append([]gw.RouteSpec(nil), cfg.Routes...)
			for i := range cfg.Routes {
				if cfg.Routes[i].Name == "users-v1" {
					cfg.Routes[i].Rewrite = map[bool]string{true: "/v2/users", false: "/users"}[v%2 == 0]
					cfg.Routes[i].CacheTTLMs = 0
				}
			}
			if err := r.g.Apply(cfg); err != nil {
				panic(err)
			}
			time.Sleep(time.Millisecond)
		}
	}()
	for c := 0; c < 8; c++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 50; i++ {
				rec := do(r.g.Handler(), "GET", "/api/v1/users/7", tok, "")
				mu.Lock()
				if rec.Code != 200 {
					errors++
				} else if strings.Contains(rec.Body.String(), `"api":"v2"`) || strings.Contains(rec.Body.String(), `"api":"v1"`) {
					served["ok"]++
				}
				mu.Unlock()
				time.Sleep(200 * time.Microsecond) // spread the requests over the reloads
			}
		}()
	}
	wg.Wait()
	reloads.Wait()
	bad := r.g.Apply(gw.Config{Version: 22, Upstreams: r.g.Table().Config.Upstreams,
		Routes: []gw.RouteSpec{{Name: "broken", PathPrefix: "/x", Upstream: "ghost"}}})
	return map[string]any{
		"lookups": lookups,
		"hot_reload": map[string]any{
			"versions_applied":          20,
			"requests_during_reload":    400,
			"errors":                    errors,
			"answered_200":              served["ok"],
			"bad_config_rejected":       bad != nil,
			"version_after_bad_config":  r.g.Table().Version,
			"gateway_route_reloads_ok":  r.g.M.Reloads.Value("ok"),
			"gateway_route_reloads_bad": r.g.M.Reloads.Value("rejected"),
		},
	}
}

// ---------------------------------------------------------------------------
// 2. authentication and key rotation

// AuthAndKeyRotation shows local token checks and a three-step rotation.
func AuthAndKeyRotation() map[string]any {
	r := newRig(gw.Limits{Rate: 1000, Burst: 1000}, nil)
	short := r.token("alice", time.Minute)
	oldTok := r.token("alice", time.Hour)
	var steps []Step
	add := func(note, token string) {
		s := r.step("GET", "/api/v1/users/7", "alice", token, "")
		s.Note = note
		steps = append(steps, s)
	}
	add("token signed with k1", oldTok)
	add("no token", "")
	add("payload changed after signing", tamper(oldTok))
	// Rotation: step 1 (every gateway learns k2), step 2 (the issuer signs
	// with k2), step 3 (k1 retires after the longest token lifetime, 60 min).
	_ = r.keys.AddKey("k2", []byte("lesson-key-two-0002"))
	_ = r.keys.Activate("k2")
	_ = r.keys.Retire("k1", time.Hour)
	newTok := r.token("alice", 2*time.Hour)
	add("after rotation: old k1 token still valid during the grace period", oldTok)
	add("after rotation: new k2 token", newTok)
	r.clock.Advance(2 * time.Minute)
	add("1-minute token, 2 minutes later (30 s clock skew allowed)", short)
	r.clock.Advance(59 * time.Minute)
	add("k1 token after k1 retired", oldTok)
	add("k2 token", newTok)

	// The wrong order: an instance that never got step 1.
	lagging := gw.NewKeyRing(r.clock.Now)
	_ = lagging.AddKey("k1", []byte("lesson-key-one-0001"))
	_, lagErr := lagging.Verify(newTok)
	parts := strings.SplitN(newTok, ".", 2)
	return map[string]any{
		"token_format":           "kid.payload.signature, HMAC-SHA256 over kid.payload",
		"new_token_kid":          parts[0],
		"steps":                  steps,
		"keys_now":               r.keys.States(),
		"lagging_instance_error": lagErr.Error(),
		"rejections": map[string]float64{
			"no_token":      r.g.M.Rejections.Value("users-v1", "no_token"),
			"bad_signature": r.g.M.Rejections.Value("users-v1", "bad_signature"),
			"expired":       r.g.M.Rejections.Value("users-v1", "expired"),
			"retired_key":   r.g.M.Rejections.Value("users-v1", "retired_key"),
		},
	}
}

// tamper swaps the payload of a token for another subject, keeping the
// original signature.
func tamper(tok string) string {
	p := strings.Split(tok, ".")
	payload, _ := json.Marshal(gw.Claims{Subject: "mallory", Expiry: t0.Add(time.Hour).Unix()})
	return p[0] + "." + base64.RawURLEncoding.EncodeToString(payload) + "." + p[2]
}

// ---------------------------------------------------------------------------
// 3. rate limiting

// RateLimiting shows one client's token bucket at the gateway and then the
// accuracy of local, synced and central limits across 4 instances.
func RateLimiting() map[string]any {
	r := newRig(gw.Limits{Rate: 5, Burst: 5}, nil)
	alice, bob := r.token("alice", time.Hour), r.token("bob", time.Hour)
	var steps []Step
	for i := 0; i < 7; i++ {
		rec := do(r.g.Handler(), "GET", "/api/v2/users/1", alice, "")
		steps = append(steps, Step{At: "+0s", Request: fmt.Sprintf("GET /api/v2/users/1 (#%d)", i+1), Client: "alice", Status: rec.Code,
			Reason:  rec.Header().Get("X-Gateway-Error"),
			Headers: nonEmpty("X-RateLimit-Remaining", rec.Header().Get("X-RateLimit-Remaining"), "Retry-After", rec.Header().Get("Retry-After"))})
	}
	rec := do(r.g.Handler(), "GET", "/api/v2/users/1", bob, "")
	steps = append(steps, Step{At: "+0s", Request: "GET /api/v2/users/1", Client: "bob", Status: rec.Code, Note: "each client has its own bucket"})
	r.clock.Advance(400 * time.Millisecond)
	for i := 0; i < 3; i++ {
		rec := do(r.g.Handler(), "GET", "/api/v2/users/1", alice, "")
		steps = append(steps, Step{At: "+0.4s", Request: "GET /api/v2/users/1", Client: "alice", Status: rec.Code, Reason: rec.Header().Get("X-Gateway-Error"),
			Note: "0.4 s x 5/s = 2 tokens refilled"})
	}

	// Distributed accuracy: one client, 600 req/s round robin over 4
	// instances for 10 s, limit 100/s with burst 100 (exact answer: 1,100).
	lim := gw.Limits{Rate: 100, Burst: 100}
	run := func(make func(i int) gw.Limiter, sync func(now time.Time)) int {
		var ls []gw.Limiter
		for i := 0; i < 4; i++ {
			ls = append(ls, make(i))
		}
		allowed := 0
		for i := 0; i < 6000; i++ {
			now := t0.Add(time.Duration(i) * time.Second / 600)
			if sync != nil && i%60 == 0 && i > 0 {
				sync(now)
			}
			if ls[i%4].Allow("abuser", "", now).Allowed {
				allowed++
			}
		}
		return allowed
	}
	local := run(func(int) gw.Limiter { return gw.NewLocalLimiter(lim) }, nil)
	store := gw.NewSyncStore()
	var synced []*gw.SyncedLimiter
	syncedN := run(func(i int) gw.Limiter {
		s := gw.NewSyncedLimiter(fmt.Sprintf("gw%d", i), lim, store, 0)
		synced = append(synced, s)
		return s
	}, func(now time.Time) {
		for _, s := range synced {
			s.Sync(now)
		}
	})
	central := gw.NewCentralStore()
	centralN := run(func(int) gw.Limiter { return gw.NewCentralLimiter(central, lim, 4) }, nil)
	return map[string]any{
		"bucket":   map[string]float64{"rate_per_s": 5, "burst": 5},
		"steps":    steps,
		"rejected": r.g.M.Rejections.Value("users-v2", "rate_limited"),
		"distributed": map[string]any{
			"setup":         "1 client, 600 req/s round robin over 4 instances for 10 s, limit 100/s burst 100",
			"exact_allowed": 1100,
			"local":         map[string]any{"allowed": local, "accuracy": ratio(local, 1100)},
			"synced_100ms":  map[string]any{"allowed": syncedN, "accuracy": ratio(syncedN, 1100), "store_calls": store.Calls},
			"central":       map[string]any{"allowed": centralN, "accuracy": ratio(centralN, 1100), "store_calls": central.Calls},
		},
	}
}

func ratio(a, b int) float64 { return float64(int(float64(a)/float64(b)*1000+0.5)) / 1000 }

// ---------------------------------------------------------------------------
// 4. resilience: retries, timeouts, circuit breaker

// Resilience shows retries only for idempotent requests, a timeout, and a
// circuit breaker opening, failing fast, probing and closing.
func Resilience() map[string]any {
	r := newRig(gw.Limits{Rate: 1000, Burst: 1000}, func(c *gw.Config) {
		for i := range c.Routes {
			c.Routes[i].CacheTTLMs = 0
		}
	})
	tok := r.token("alice", time.Hour)
	out := map[string]any{}

	r.svc.Users.Faults.FailNext(2)
	s := r.step("GET", "/api/v1/users/7", "alice", tok, "")
	s.Note = "two 503s from users, retried with jittered backoff"
	out["get_retried"] = map[string]any{"step": s, "upstream_calls": r.svc.Users.Calls.Load(), "backoff_ms": durationsMs(r.sleeps)}

	r.svc.Orders.Faults.FailNext(1)
	s = r.step("POST", "/api/v1/orders", "alice", tok, `{"user":"7","total_cents":500}`)
	s.Note = "POST is not idempotent: no retry"
	out["post_not_retried"] = map[string]any{"step": s, "upstream_calls": r.svc.Orders.Calls.Load()}

	// A good call in between, so that the three failures of this example are
	// not three in a row (that would open the orders breaker). The counter
	// starts again: the next number is the calls of the keyed POST alone.
	do(r.g.Handler(), "GET", "/api/v1/orders?user=7", tok, "")
	r.svc.Orders.Calls.Store(0)
	r.svc.Orders.Faults.FailNext(2)
	s = r.step("POST", "/api/v1/orders", "alice", tok, `{"user":"7","total_cents":500}`, "Idempotency-Key", "order-1")
	s.Note = "POST with an Idempotency-Key may be retried"
	out["post_with_key_retried"] = map[string]any{"step": s, "upstream_calls": r.svc.Orders.Calls.Load(), "orders_created": r.svc.Orders.Created.Load()}

	r.svc.Catalog.Faults.SetHang(true)
	s = r.step("GET", "/api/v1/catalog/sku-1", "anonymous", "", "")
	s.Note = "catalog hangs: 3 tries of 100 ms inside a 350 ms route budget"
	out["timeout"] = map[string]any{"step": s, "catalog_calls": r.svc.Catalog.Calls.Load()}
	r.svc.Catalog.Faults.Reset()

	// Breaker on users: 3 failures in a row open it for 5 s, then 2 good
	// probes close it.
	r.svc.Users.Faults.Reset()
	r.svc.Users.Calls.Store(0)
	r.svc.Users.Faults.FailEvery(1)
	var timeline []map[string]any
	call := func(note string) {
		before := r.svc.Users.Calls.Load()
		rec := do(r.g.Handler(), "GET", "/api/v2/users/7", tok, "")
		reason := rec.Header().Get("X-Gateway-Error")
		if reason == "" && rec.Code >= 500 {
			reason = "upstream answered 503"
		}
		timeline = append(timeline, map[string]any{
			"at": r.at(), "status": rec.Code, "reason": reason,
			"upstream_calls": r.svc.Users.Calls.Load() - before, "breaker_after": r.g.Upstream("users").Breaker.State().String(), "note": note})
	}
	r.clock.Advance(10 * time.Second)
	call("users fails every request: 3 attempts fail, breaker opens")
	r.clock.Advance(time.Second)
	call("open: fails fast without calling users")
	r.svc.Users.Faults.Reset()
	r.clock.Advance(time.Second)
	call("users has recovered, but the breaker is still open")
	r.clock.Advance(3 * time.Second)
	call("5 s later: half-open, first probe succeeds")
	call("second probe succeeds: closed")
	call("normal traffic")
	var transitions []string
	for _, t := range r.g.Upstream("users").Breaker.Transitions() {
		transitions = append(transitions, fmt.Sprintf("+%gs %s -> %s (%s)", t.At.Sub(t0).Seconds(), t.From, t.To, t.Reason))
	}
	out["breaker"] = map[string]any{"timeline": timeline, "transitions": transitions,
		"orders_breaker_meanwhile": r.g.Upstream("orders").Breaker.State().String()}
	out["retries_metric"] = map[string]float64{"users-v1 retried": r.g.M.Retries.Value("users-v1", "retried"), "orders retried": r.g.M.Retries.Value("orders", "retried")}
	return out
}

func durationsMs(ds []time.Duration) []float64 {
	out := make([]float64, len(ds))
	for i, d := range ds {
		out[i] = float64(d.Microseconds()) / 1000
	}
	return out
}

// ---------------------------------------------------------------------------
// 5. response cache and aggregation

// CacheAndAggregation shows GET caching with TTL, invalidation on write,
// a stale read from a second instance, and a fan-out with partial results.
func CacheAndAggregation() map[string]any {
	r := newRig(gw.Limits{Rate: 1000, Burst: 1000}, nil)
	tok := r.token("alice", time.Hour)
	var cache []Step
	add := func(note, method, target, token, body string) {
		s := r.step(method, target, "", token, body)
		s.Note = note
		cache = append(cache, s)
	}
	add("first read: miss, stored (catalog says max-age=30)", "GET", "/api/v1/catalog/sku-5", "", "")
	add("second read: hit, catalog not called", "GET", "/api/v1/catalog/sku-5", "", "")
	r.clock.Advance(31 * time.Second)
	add("31 s later: expired, miss", "GET", "/api/v1/catalog/sku-5", "", "")

	// A second gateway instance over the same services, with its own cache.
	u := services.MemoryURLs()
	peer, _ := gw.New(gw.DemoConfig(u["users"], u["orders"], u["catalog"]), gw.Options{Instance: "gw-b", Clock: r.clock.Now, Keys: r.keys,
		Cache: gw.NewResponseCache(1000, 64<<10, r.clock.Now), NewTransport: func(gw.UpstreamSpec) http.RoundTripper { return r.mem }})
	viaB := func(note string) Step {
		rec := do(peer.Handler(), "GET", "/api/v1/users/5", tok, "")
		return Step{At: r.at(), Request: "GET /api/v1/users/5 via instance B", Status: rec.Code,
			Cache: rec.Header().Get("X-Cache"), Body: decode(rec.Body.Bytes()), Note: note}
	}
	var ryw []Step
	s := r.step("GET", "/api/v1/users/5", "alice", tok, "")
	s.Note = "instance A caches user 5 (version 1)"
	ryw = append(ryw, s)
	ryw = append(ryw, viaB("instance B caches user 5 (version 1)"))
	s = r.step("PUT", "/api/v1/users/5", "alice", tok, `{"name":"Five"}`)
	s.Note = "write through A: A drops its copy"
	ryw = append(ryw, s)
	rec := do(r.g.Handler(), "GET", "/api/v1/users/5", tok, "")
	ryw = append(ryw, Step{At: r.at(), Request: "GET /api/v1/users/5 via instance A", Status: rec.Code, Cache: rec.Header().Get("X-Cache"), Body: decode(rec.Body.Bytes()),
		Note: "read-your-writes on A"})
	ryw = append(ryw, viaB("stale on B: bounded by the 30 s TTL"))
	r.clock.Advance(30 * time.Second)
	ryw = append(ryw, viaB("30 s later B sees the write"))

	var agg []Step
	addAgg := func(note string) {
		rec := do(r.g.Handler(), "GET", "/api/v1/profile/7", tok, "")
		agg = append(agg, Step{Request: "GET /api/v1/profile/7", Status: rec.Code, Body: decode(rec.Body.Bytes()),
			Headers: nonEmpty("X-Partial", rec.Header().Get("X-Partial")), Note: note})
	}
	addAgg("both parts in time")
	r.svc.Orders.Faults.SetHang(true)
	addAgg("orders hangs: the 150 ms deadline returns the user part alone")
	r.svc.Orders.Faults.Reset()
	r.svc.Users.Faults.SetHang(true)
	addAgg("users (required) hangs: the call fails")
	r.svc.Users.Faults.Reset()
	return map[string]any{
		"cache":                cache,
		"read_your_writes":     ryw,
		"aggregation":          agg,
		"catalog_calls":        r.svc.Catalog.Calls.Load(),
		"cache_metric_catalog": map[string]float64{"hit": r.g.M.Cache.Value("catalog", "hit"), "miss": r.g.M.Cache.Value("catalog", "miss")},
	}
}
