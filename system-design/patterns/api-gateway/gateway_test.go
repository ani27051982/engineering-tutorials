// Unit tests for gateway.go, upstream.go and aggregate.go: the whole
// pipeline in front of the in-memory services, one edge concern per test.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"encoding/json"
	"net/http"
	"strings"
	"testing"
	"time"
)

func TestForwardsWithRewriteRequestIDAndClientID(t *testing.T) {
	r := newRig(t, nil)
	rec := r.do("GET", "/api/v1/users/7", r.token(t, "alice"), "", "X-Request-Id", "trace-abc")
	if rec.Code != 200 {
		t.Fatalf("code %d body %s", rec.Code, rec.Body)
	}
	var body map[string]any
	_ = json.Unmarshal(rec.Body.Bytes(), &body)
	if body["id"] != "7" || body["api"] != "v1" {
		t.Fatalf("body %v", body)
	}
	if rec.Header().Get("X-Request-Id") != "trace-abc" || rec.Header().Get("X-Seen-Request-Id") != "trace-abc" {
		t.Fatalf("request id not kept end to end: %v", rec.Header())
	}
	seen := r.svc.Users.LastHeaders()
	if seen.Get("X-Client-Id") != "alice" || seen.Get("Authorization") != "" {
		t.Fatalf("upstream saw %v", seen)
	}
}

func TestBadClientRequestIDIsReplaced(t *testing.T) {
	r := newRig(t, nil)
	rec := r.do("GET", "/api/v1/catalog/sku-1", "", "", "X-Request-Id", "bad id with spaces")
	if got := rec.Header().Get("X-Request-Id"); got != "req-1" {
		t.Fatalf("request id %q", got)
	}
}

func TestVersionedRoutesAndDeprecation(t *testing.T) {
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	v2 := r.do("GET", "/api/v2/users/7", tok, "")
	if !strings.Contains(v2.Body.String(), `"api":"v2"`) || !strings.Contains(v2.Body.String(), "display_name") {
		t.Fatalf("v2 %s", v2.Body)
	}
	legacy := r.do("GET", "/api/users/7", tok, "")
	if legacy.Header().Get("Deprecation") != "true" || !strings.Contains(legacy.Body.String(), `"api":"v1"`) {
		t.Fatalf("legacy %v %s", legacy.Header(), legacy.Body)
	}
}

func TestHostRouting(t *testing.T) {
	r := newRig(t, nil)
	if rec := r.do("GET", "/items/sku-3", "", "", "Host", "shop.example.com"); rec.Code != 200 || rec.Header().Get("X-Served-By") != "catalog" {
		t.Fatalf("shop host: %d %v", rec.Code, rec.Header())
	}
	if rec := r.do("GET", "/items/sku-3", "", "", "Host", "other.example.com"); rec.Code != 404 {
		t.Fatalf("other host should not match: %d", rec.Code)
	}
	// Wildcard host route is not public: it needs a token.
	if rec := r.do("GET", "/catalog/sku-3", "", "", "Host", "acme.partners.example.com"); rec.Code != 401 {
		t.Fatalf("partner without token: %d", rec.Code)
	}
	if rec := r.do("GET", "/catalog/sku-3", r.token(t, "acme"), "", "Host", "acme.partners.example.com"); rec.Code != 200 {
		t.Fatalf("partner with token: %d %s", rec.Code, rec.Body)
	}
}

func TestNoRouteAndMethodNotAllowed(t *testing.T) {
	r := newRig(t, nil)
	if rec := r.do("GET", "/nope", "", ""); rec.Code != 404 || rec.Header().Get("X-Gateway-Error") != "no_route" {
		t.Fatalf("got %d", rec.Code)
	}
	if rec := r.do("DELETE", "/api/v1/users/7", r.token(t, "a"), ""); rec.Code != 405 {
		t.Fatalf("got %d", rec.Code)
	}
}

func TestAuthenticationRejections(t *testing.T) {
	r := newRig(t, nil)
	good := r.token(t, "alice")
	cases := map[string]struct {
		token  string
		reason string
	}{
		"missing":  {"", "no_token"},
		"garbage":  {"abc", "malformed"},
		"tampered": {good[:len(good)-2] + "AA", "bad_signature"},
		"unknown":  {"k9." + strings.SplitN(good, ".", 2)[1], "unknown_key"},
	}
	for name, c := range cases {
		rec := r.do("GET", "/api/v1/users/7", c.token, "")
		if rec.Code != 401 || rec.Header().Get("X-Gateway-Error") != c.reason {
			t.Errorf("%s: %d %q", name, rec.Code, rec.Header().Get("X-Gateway-Error"))
		}
	}
	r.clock.Advance(2 * time.Hour)
	if rec := r.do("GET", "/api/v1/users/7", good, ""); rec.Header().Get("X-Gateway-Error") != "expired" {
		t.Fatalf("expired: %d %v", rec.Code, rec.Header())
	}
	if got := r.g.M.Rejections.Value("users-v1", "no_token"); got != 1 {
		t.Fatalf("rejections metric %v", got)
	}
}

func TestRateLimitPerClientWithRetryAfter(t *testing.T) {
	r := newRig(t, func(o *Options, _ *Config) { o.Limiter = NewLocalLimiter(Limits{Rate: 2, Burst: 3}) })
	alice, bob := r.token(t, "alice"), r.token(t, "bob")
	codes := []int{}
	for i := 0; i < 5; i++ {
		codes = append(codes, r.do("GET", "/api/v2/users/1", alice, "").Code)
	}
	if want := []int{200, 200, 200, 429, 429}; !equalInts(codes, want) {
		t.Fatalf("codes %v want %v", codes, want)
	}
	rec := r.do("GET", "/api/v2/users/1", alice, "")
	if rec.Header().Get("Retry-After") != "1" {
		t.Fatalf("Retry-After %q", rec.Header().Get("Retry-After"))
	}
	if r.do("GET", "/api/v2/users/1", bob, "").Code != 200 {
		t.Fatal("bob must have his own bucket")
	}
	r.clock.Advance(500 * time.Millisecond)
	if r.do("GET", "/api/v2/users/1", alice, "").Code != 200 {
		t.Fatal("one token refilled after 0.5 s at 2/s")
	}
}

func equalInts(a, b []int) bool {
	if len(a) != len(b) {
		return false
	}
	for i := range a {
		if a[i] != b[i] {
			return false
		}
	}
	return true
}

func TestBodySizeLimit(t *testing.T) {
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	big := `{"name":"` + strings.Repeat("x", 5000) + `"}`
	rec := r.do("PUT", "/api/v1/users/7", tok, big)
	if rec.Code != 413 || r.svc.Users.Calls.Load() != 0 {
		t.Fatalf("code %d, upstream calls %d", rec.Code, r.svc.Users.Calls.Load())
	}
	if rec := r.do("PUT", "/api/v1/users/7", tok, `{"name":"Al"}`); rec.Code != 200 {
		t.Fatalf("small body: %d %s", rec.Code, rec.Body)
	}
}

func TestRetriesIdempotentGetWithBackoff(t *testing.T) {
	r := newRig(t, nil)
	r.svc.Users.Faults.FailNext(2)
	rec := r.do("GET", "/api/v1/users/7", r.token(t, "alice"), "")
	if rec.Code != 200 || r.svc.Users.Calls.Load() != 3 {
		t.Fatalf("code %d calls %d", rec.Code, r.svc.Users.Calls.Load())
	}
	if len(r.sleeps) != 2 || r.sleeps[0] > 25*time.Millisecond || r.sleeps[1] > 50*time.Millisecond {
		t.Fatalf("backoff sleeps %v (full jitter under 25 ms then 50 ms)", r.sleeps)
	}
	if got := r.g.M.Retries.Value("users-v1", "retried"); got != 2 {
		t.Fatalf("retries metric %v", got)
	}
}

func TestPostIsNotRetriedUnlessIdempotencyKey(t *testing.T) {
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	r.svc.Orders.Faults.FailNext(1)
	rec := r.do("POST", "/api/v1/orders", tok, `{"user":"7","total_cents":500}`)
	if rec.Code != 503 || r.svc.Orders.Calls.Load() != 1 {
		t.Fatalf("POST: code %d calls %d (must not retry)", rec.Code, r.svc.Orders.Calls.Load())
	}
	r.svc.Orders.Faults.FailNext(1)
	rec = r.do("POST", "/api/v1/orders", tok, `{"user":"7","total_cents":500}`, "Idempotency-Key", "k-1")
	if rec.Code != 201 || r.svc.Orders.Calls.Load() != 3 || r.svc.Orders.Created.Load() != 1 {
		t.Fatalf("POST with key: code %d calls %d created %d", rec.Code, r.svc.Orders.Calls.Load(), r.svc.Orders.Created.Load())
	}
}

func TestRouteTimeoutGives504(t *testing.T) {
	r := newRig(t, nil)
	r.svc.Catalog.Faults.SetHang(true)
	start := time.Now()
	rec := r.do("GET", "/api/v1/catalog/sku-1", "", "")
	if rec.Code != 504 || rec.Header().Get("X-Gateway-Error") != "timeout" {
		t.Fatalf("code %d %v", rec.Code, rec.Header())
	}
	// The catalog route allows 1 s in total and 400 ms per try: two tries
	// time out, the third is cut short by the route budget.
	if took := time.Since(start); took > 3*time.Second {
		t.Fatalf("took %v", took)
	}
}

func TestBreakerOpensFailsFastAndRecovers(t *testing.T) {
	r := newRig(t, func(o *Options, c *Config) {
		o.Breaker = BreakerConfig{ConsecutiveFailures: 3, Window: 10, MinCalls: 10, FailureRatio: 0.5, OpenFor: 5 * time.Second, HalfOpenProbes: 2}
		o.Cache = nil
	})
	tok := r.token(t, "alice")
	r.svc.Users.Faults.FailEvery(1)
	if rec := r.do("GET", "/api/v1/users/7", tok, ""); rec.Code != 503 {
		t.Fatalf("first: %d", rec.Code)
	}
	// 3 attempts (1 + 2 retries) failed: the breaker is open.
	if st := r.g.Upstream("users").Breaker.State(); st != Open {
		t.Fatalf("state %v", st)
	}
	calls := r.svc.Users.Calls.Load()
	rec := r.do("GET", "/api/v1/users/7", tok, "")
	if rec.Header().Get("X-Gateway-Error") != "breaker_open" || r.svc.Users.Calls.Load() != calls {
		t.Fatalf("open breaker must fail fast: %d %v", rec.Code, rec.Header())
	}
	r.svc.Users.Faults.Reset()
	r.clock.Advance(5 * time.Second)
	for i := 0; i < 2; i++ {
		if rec := r.do("GET", "/api/v1/users/7", tok, ""); rec.Code != 200 {
			t.Fatalf("probe %d: %d", i, rec.Code)
		}
	}
	if st := r.g.Upstream("users").Breaker.State(); st != Closed {
		t.Fatalf("after probes: %v", st)
	}
	// Other upstreams were never affected.
	if r.g.Upstream("catalog").Breaker.State() != Closed {
		t.Fatal("catalog breaker moved")
	}
}

func TestCacheHitMissAndInvalidateOnWrite(t *testing.T) {
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	first := r.do("GET", "/api/v1/catalog/sku-5", "", "")
	second := r.do("GET", "/api/v1/catalog/sku-5", "", "")
	if first.Header().Get("X-Cache") != "MISS" || second.Header().Get("X-Cache") != "HIT" || r.svc.Catalog.Calls.Load() != 1 {
		t.Fatalf("cache: %q %q calls %d", first.Header().Get("X-Cache"), second.Header().Get("X-Cache"), r.svc.Catalog.Calls.Load())
	}
	if first.Body.String() != second.Body.String() {
		t.Fatal("cached body differs")
	}
	// The catalog says max-age=30, shorter than the route's 60 s.
	r.clock.Advance(31 * time.Second)
	if rec := r.do("GET", "/api/v1/catalog/sku-5", "", ""); rec.Header().Get("X-Cache") != "MISS" {
		t.Fatal("entry should have expired after max-age")
	}
	// Read-your-writes on this instance: PUT invalidates the path.
	r.do("GET", "/api/v1/users/9", tok, "")
	if r.do("GET", "/api/v1/users/9", tok, "").Header().Get("X-Cache") != "HIT" {
		t.Fatal("expected hit")
	}
	r.do("PUT", "/api/v1/users/9", tok, `{"name":"Nine"}`)
	after := r.do("GET", "/api/v1/users/9", tok, "")
	if after.Header().Get("X-Cache") != "MISS" || !strings.Contains(after.Body.String(), "Nine") {
		t.Fatalf("after write: %q %s", after.Header().Get("X-Cache"), after.Body)
	}
}

func TestCacheIsPerClientOnAuthenticatedRoutes(t *testing.T) {
	r := newRig(t, nil)
	r.do("GET", "/api/v1/users/1", r.token(t, "alice"), "")
	if rec := r.do("GET", "/api/v1/users/1", r.token(t, "bob"), ""); rec.Header().Get("X-Cache") != "MISS" {
		t.Fatal("bob must not get alice's cached response")
	}
}

func TestOpenBreakerStillServesCachedResponses(t *testing.T) {
	r := newRig(t, nil)
	r.do("GET", "/api/v1/catalog/sku-1", "", "")
	r.svc.Catalog.Faults.FailEvery(1)
	for i := 0; i < 3; i++ {
		r.do("GET", "/api/v1/catalog/sku-2", "", "")
	}
	if r.g.Upstream("catalog").Breaker.State() != Open {
		t.Fatal("catalog breaker should be open")
	}
	if rec := r.do("GET", "/api/v1/catalog/sku-1", "", ""); rec.Code != 200 || rec.Header().Get("X-Cache") != "HIT" {
		t.Fatalf("cached item: %d %q", rec.Code, rec.Header().Get("X-Cache"))
	}
}

func TestAggregateFullAndPartial(t *testing.T) {
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	rec := r.do("GET", "/api/v1/profile/7", tok, "")
	var out AggregateResponse
	if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil || rec.Code != 200 || out.Partial || len(out.Parts) != 2 {
		t.Fatalf("full: %d %s", rec.Code, rec.Body)
	}
	r.svc.Orders.Faults.SetHang(true)
	start := time.Now()
	rec = r.do("GET", "/api/v1/profile/7", tok, "")
	out = AggregateResponse{}
	_ = json.Unmarshal(rec.Body.Bytes(), &out)
	if rec.Code != 200 || !out.Partial || out.Errors["orders"] != "timeout" || out.Parts["user"] == nil || rec.Header().Get("X-Partial") != "true" {
		t.Fatalf("partial: %d %s", rec.Code, rec.Body)
	}
	if took := time.Since(start); took > 2*time.Second {
		t.Fatalf("deadline not respected: %v", took)
	}
	// The required part failing fails the call.
	r.svc.Orders.Faults.Reset()
	r.svc.Users.Faults.SetHang(true)
	if rec := r.do("GET", "/api/v1/profile/7", tok, ""); rec.Code != http.StatusGatewayTimeout {
		t.Fatalf("required part missing: %d %s", rec.Code, rec.Body)
	}
	if got := r.g.M.AggregateParts.Value("profile", "orders", "timeout"); got != 1 {
		t.Fatalf("parts metric %v", got)
	}
}

func TestMetricsPerRoute(t *testing.T) {
	r := newRig(t, nil)
	r.do("GET", "/api/v1/catalog/sku-1", "", "")
	r.do("GET", "/api/v1/catalog/sku-1", "", "")
	r.do("GET", "/api/v1/users/1", "", "")
	m := r.do("GET", "/metrics", "", "").Body.String()
	for _, want := range []string{
		`gateway_requests_total{route="catalog",code="200"} 2`,
		`gateway_requests_total{route="users-v1",code="401"} 1`,
		`gateway_cache_total{route="catalog",result="hit"} 1`,
		`gateway_request_duration_seconds_count{route="catalog"} 2`,
		`gateway_overhead_seconds_count{route="catalog"} 2`,
		`gateway_breaker_state{upstream="orders"} 0`,
		`gateway_routes_version 1`,
	} {
		if !strings.Contains(m, want) {
			t.Errorf("missing %q", want)
		}
	}
}

func TestAdminReloadTokensAndRotation(t *testing.T) {
	r := newRig(t, nil)
	if rec := r.do("GET", "/admin/routes", "", ""); rec.Code != 401 {
		t.Fatalf("admin without token: %d", rec.Code)
	}
	rec := r.do("POST", "/admin/tokens?sub=carol", "", "", "X-Admin-Token", "admin-secret")
	var tok map[string]string
	_ = json.Unmarshal(rec.Body.Bytes(), &tok)
	if r.do("GET", "/api/v1/users/1", tok["token"], "").Code != 200 {
		t.Fatal("issued token rejected")
	}
	rec = r.do("POST", "/admin/keys/rotate?kid=k2&grace_s=60", "", "", "X-Admin-Token", "admin-secret")
	if !strings.Contains(rec.Body.String(), `"active": "k2"`) {
		t.Fatalf("rotate: %s", rec.Body)
	}
	if r.do("GET", "/api/v1/users/1", tok["token"], "").Code != 200 {
		t.Fatal("old token must work during the grace period")
	}
	r.clock.Advance(61 * time.Second)
	if r.do("GET", "/api/v1/users/1", tok["token"], "").Header().Get("X-Gateway-Error") != "retired_key" {
		t.Fatal("old key should be retired after the grace period")
	}
	cfg := r.g.Table().Config
	cfg.Version = 2
	cfg.Routes = cfg.Routes[:1]
	body, _ := json.Marshal(cfg)
	if rec := r.do("PUT", "/admin/routes", "", string(body), "X-Admin-Token", "admin-secret"); rec.Code != 200 {
		t.Fatalf("reload: %d %s", rec.Code, rec.Body)
	}
	if r.do("GET", "/api/v1/catalog/sku-1", "", "").Code != 404 {
		t.Fatal("catalog route should be gone in version 2")
	}
	if rec := r.do("PUT", "/admin/routes", "", string(body), "X-Admin-Token", "admin-secret"); rec.Code != 400 {
		t.Fatal("same version must be rejected")
	}
}

func TestReloadKeepsUpstreamStateWhenUnchanged(t *testing.T) {
	r := newRig(t, nil)
	before := r.g.Upstream("users")
	cfg := r.g.Table().Config
	cfg.Version = 2
	if err := r.g.Apply(cfg); err != nil {
		t.Fatal(err)
	}
	if r.g.Upstream("users") != before {
		t.Fatal("unchanged upstream should be reused (pool and breaker kept)")
	}
	cfg.Version = 3
	cfg.Upstreams[0].URL = "http://users2.internal"
	if err := r.g.Apply(cfg); err != nil {
		t.Fatal(err)
	}
	if r.g.Upstream("users") == before {
		t.Fatal("changed URL should create a new upstream")
	}
	cfg.Version = 4
	cfg.Routes[0].Upstream = "ghost"
	if err := r.g.Apply(cfg); err == nil || r.g.Table().Version != 3 {
		t.Fatal("bad config must be rejected and leave version 3 in place")
	}
}
