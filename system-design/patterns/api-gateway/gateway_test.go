// Unit tests for gateway.go, upstream.go and aggregate.go: the whole
// pipeline in front of the in-memory services, one edge concern per test.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"sort"
	"strings"
	"sync"
	"testing"
	"testing/iotest"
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

func TestUnsafePathIsRefusedBeforeRouting(t *testing.T) {
	r := newRig(t, nil)
	for _, target := range []string{"/api/v1/catalog/../../../admin", "/api/v1/catalog/%2e%2e/x", "/api/v1/catalog/..%2fx", "/api/v1/catalog//x"} {
		rec := r.do("GET", target, "", "")
		if rec.Code != 400 || rec.Header().Get("X-Gateway-Error") != "bad_path" {
			t.Errorf("%s: %d %q", target, rec.Code, rec.Header().Get("X-Gateway-Error"))
		}
	}
	if n := r.svc.Catalog.Calls.Load(); n != 0 {
		t.Errorf("%d of them reached the catalog", n)
	}
	if got := r.g.M.Rejections.Value("none", "bad_path"); got != 4 {
		t.Errorf("rejections metric %v", got)
	}
}

// seenURLs records the URL of every upstream call.
type seenURLs struct {
	mu   sync.Mutex
	urls []string
}

func (s *seenURLs) RoundTrip(req *http.Request) (*http.Response, error) {
	s.mu.Lock()
	s.urls = append(s.urls, req.URL.RequestURI())
	s.mu.Unlock()
	return &http.Response{StatusCode: 200, Header: http.Header{}, Body: io.NopCloser(strings.NewReader("{}")), Request: req}, nil
}

func TestAggregateEscapesWhatTheClientSends(t *testing.T) {
	for target, want := range map[string]string{
		"/api/v1/profile/7&user=8&admin=true": "/orders?user=7%26user%3D8%26admin%3Dtrue /users/7&user=8&admin=true",
		"/api/v1/profile/a+b":                 "/orders?user=a%2Bb /users/a+b",
		"/api/v1/profile/a%20b%3Fc%23d":       "/orders?user=a+b%3Fc%23d /users/a%20b%3Fc%23d",
		"/api/v1/profile/7/orders":            "/orders?user=7%2Forders /users/7%2Forders",
	} {
		up := &seenURLs{}
		r := newRig(t, func(o *Options, _ *Config) { o.NewTransport = func(UpstreamSpec) http.RoundTripper { return up } })
		r.do("GET", target, r.token(t, "alice"), "")
		sort.Strings(up.urls)
		if got := strings.Join(up.urls, " "); got != want {
			t.Errorf("%s: upstreams saw %s, want %s", target, got, want)
		}
	}
}

func TestRejectionsCarryTheHeadersHTTPAsksFor(t *testing.T) {
	r := newRig(t, nil)
	if got := r.do("DELETE", "/api/v1/users/7", "", "").Header().Get("Allow"); got != "GET, PUT" {
		t.Errorf("405: Allow %q", got)
	}
	if got := r.do("GET", "/api/v1/users/7", "", "").Header().Get("WWW-Authenticate"); got != "Bearer" {
		t.Errorf("401: WWW-Authenticate %q", got)
	}
}

// answer is an upstream that always sends the same thing.
type answer func(w http.ResponseWriter)

func (a answer) RoundTrip(req *http.Request) (*http.Response, error) {
	rec := httptest.NewRecorder()
	a(rec)
	resp := rec.Result()
	resp.Request = req
	return resp, nil
}

func TestGatewayHeadersReplaceTheUpstreams(t *testing.T) {
	r := newRig(t, func(o *Options, _ *Config) {
		o.NewTransport = func(UpstreamSpec) http.RoundTripper {
			return answer(func(w http.ResponseWriter) {
				for _, h := range gatewayHeaders {
					w.Header().Set(h, "from upstream")
				}
			})
		}
	})
	h := r.do("GET", "/api/v1/catalog/sku-1", "", "", "X-Request-Id", "id-1").Header()
	for name, want := range map[string]string{"X-Request-Id": "id-1", "X-Cache": "MISS", "X-Ratelimit-Limit": "100", "X-Ratelimit-Remaining": "99", "X-Gateway-Error": ""} {
		if got := strings.Join(h.Values(name), ", "); got != want {
			t.Errorf("%s: %q, want %q", name, got, want)
		}
	}
}

func TestStatusAfterEarlyHintsIsTheOneThatCounts(t *testing.T) {
	w := &statusWriter{ResponseWriter: httptest.NewRecorder()}
	w.WriteHeader(http.StatusEarlyHints)
	w.WriteHeader(http.StatusInternalServerError)
	if w.code != 500 {
		t.Fatalf("103 and then 500 is remembered as %d", w.code)
	}
}

func TestPanicIsAnsweredAndCounted(t *testing.T) {
	r := newRig(t, func(o *Options, _ *Config) {
		o.NewTransport = func(UpstreamSpec) http.RoundTripper { return answer(func(http.ResponseWriter) { panic("boom") }) }
	})
	rec := r.do("GET", "/api/v1/orders?user=7", r.token(t, "alice"), "")
	if rec.Code != 500 || rec.Header().Get("X-Gateway-Error") != "panic" || strings.Contains(rec.Body.String(), "boom") {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
	if got := r.g.M.Requests.Value("orders", "500"); got != 1 {
		t.Fatalf("counted as 500: %v", got)
	}
	// The parts of an aggregate route run in goroutines of their own, where
	// nobody else would catch the panic.
	if rec := r.do("GET", "/api/v1/profile/7", r.token(t, "alice"), ""); rec.Code != 502 {
		t.Fatalf("profile: %d %s", rec.Code, rec.Body)
	}
	if n := r.g.Upstream("orders").Bulkhead.InUse(); n != 0 {
		t.Fatalf("%d bulkhead slots lost", n)
	}
}

// brokenBody gives a few bytes and then fails, like an upstream that dies
// (or hangs until the deadline) in the middle of its answer.
type brokenBody struct{ err error }

func (b brokenBody) RoundTrip(req *http.Request) (*http.Response, error) {
	return &http.Response{StatusCode: 200, Header: http.Header{}, Request: req, ContentLength: 100,
		Body: io.NopCloser(io.MultiReader(strings.NewReader("partial"), iotest.ErrReader(b.err)))}, nil
}

func TestAnswerThatBreaksOffIsAFailure(t *testing.T) {
	r := newRig(t, func(o *Options, _ *Config) {
		o.NewTransport = func(UpstreamSpec) http.RoundTripper { return brokenBody{io.ErrUnexpectedEOF} }
		o.Breaker = BreakerConfig{ConsecutiveFailures: 3, Window: 10, OpenFor: time.Minute, HalfOpenProbes: 1}
	})
	for i := 0; i < 3; i++ {
		if rec := r.do("GET", "/api/v1/catalog/sku-1", "", ""); rec.Header().Get("X-Cache") == "HIT" {
			t.Fatal("half an answer was cached")
		}
	}
	if st := r.g.Upstream("catalog").Breaker.State(); st != Open {
		t.Errorf("after three broken answers the breaker is %v", st)
	}
	ok, failed := r.g.M.UpstreamAttempts.Value("catalog", "ok"), r.g.M.UpstreamAttempts.Value("catalog", "transport_error")
	if ok != 0 || failed != 3 {
		t.Errorf("attempts: ok %v, transport_error %v", ok, failed)
	}
}

// The overhead metric must hold the gateway's own time only. Each of the
// three requests waits a second, and none of that is the gateway's work.
func TestOverheadLeavesOutEveryWait(t *testing.T) {
	type line struct {
		Route    string  `json:"route"`
		Cache    string  `json:"cache"`
		Overhead float64 `json:"overhead_ms"`
		Total    float64 `json:"duration_ms"`
	}
	var mu sync.Mutex
	var log bytes.Buffer
	r := newRig(t, func(o *Options, c *Config) {
		o.Logger = slog.New(slog.NewJSONHandler(writerFunc(func(p []byte) (int, error) {
			mu.Lock()
			defer mu.Unlock()
			return log.Write(p)
		}), nil))
		o.Sleep = func(context.Context, time.Duration) error { time.Sleep(time.Second); return nil }
		for i := range c.Routes {
			c.Routes[i].TimeoutMs, c.Routes[i].TryTimeoutMs = 20_000, 20_000
		}
	})
	tok := r.token(t, "alice")
	r.svc.Catalog.Faults.SetDelay(time.Second)
	r.svc.Users.Faults.SetDelay(time.Second)
	r.svc.Orders.Faults.SetDelay(time.Second)
	var wg sync.WaitGroup
	send := func(path, token string) {
		wg.Add(1)
		go func() { defer wg.Done(); r.do("GET", path, token, "") }()
	}
	send("/api/v1/catalog/sku-1", "") // one of the two waits for the other's answer
	send("/api/v1/catalog/sku-1", "")
	send("/api/v1/profile/7", tok) // two calls side by side
	wg.Wait()
	r.svc.Users.Faults.Reset()
	r.svc.Users.Faults.FailNext(1)
	r.do("GET", "/api/v1/users/7", tok, "") // one retry after a second of back-off
	lines := 0
	for _, raw := range strings.Split(strings.TrimSpace(log.String()), "\n") {
		var l line
		if err := json.Unmarshal([]byte(raw), &l); err != nil {
			t.Fatal(err)
		}
		lines++
		// The second catalog request starts a little later, so it waits less.
		if l.Total < 300 || l.Overhead <= 0 || l.Overhead > l.Total/2 {
			t.Errorf("%s %s: overhead %v ms of %v ms", l.Route, l.Cache, l.Overhead, l.Total)
		}
	}
	if lines != 4 {
		t.Fatalf("%d log lines", lines)
	}
}

type writerFunc func(p []byte) (int, error)

func (f writerFunc) Write(p []byte) (int, error) { return f(p) }

func TestLimiterStoreErrorsAreInTheMetrics(t *testing.T) {
	store := NewSyncStore()
	store.SetDown(true)
	r := newRig(t, func(o *Options, _ *Config) {
		o.Limiter = NewSyncedLimiter("gw-test", Limits{Rate: 50, Burst: 100}, store, time.Second)
	})
	r.do("GET", "/api/v1/catalog/sku-1", "", "")
	if m := r.do("GET", "/metrics", "", "").Body.String(); !strings.Contains(m, "\ngateway_limiter_store_errors_total 1\n") {
		t.Fatal("the store is down and /metrics does not say so")
	}
}

func TestAdminRefusesNumbersItCannotRead(t *testing.T) {
	r := newRig(t, nil)
	admin := func(method, target, body string) *httptest.ResponseRecorder {
		return r.do(method, target, "", body, "X-Admin-Token", "admin-secret")
	}
	for _, q := range []string{"", "&grace_s=", "&grace_s=10m", "&grace_s=-1", "&grace_s=10000000000"} {
		if rec := admin("POST", "/admin/keys/rotate?kid=k2"+q, ""); rec.Code != 400 || rec.Header().Get("X-Gateway-Error") != "bad_grace_s" {
			t.Errorf("rotate %q: %d %s", q, rec.Code, rec.Body)
		}
	}
	if got := strings.Join(r.keys.States(), " "); got != "k1=active" {
		t.Errorf("keys after refused rotations: %s", got)
	}
	for _, ttl := range []string{"", "abc", "0", "-5", "10000000000"} {
		if rec := admin("POST", "/admin/tokens?sub=a&ttl_s="+ttl, ""); rec.Code != 400 || rec.Header().Get("X-Gateway-Error") != "bad_ttl_s" {
			t.Errorf("ttl_s=%q: %d %s", ttl, rec.Code, rec.Body)
		}
	}
	for _, body := range []string{`{"version":2}`, `{"version":2,"upstreams":[{"name":"c","url":"http://catalog.internal"}],"routes":[{"name":"c","path_prefx":"/","path_prefix":"/c","upstream":"c"}]}`} {
		if rec := admin("PUT", "/admin/routes", body); rec.Code != 400 {
			t.Errorf("PUT /admin/routes %s: %d", body, rec.Code)
		}
	}
	if r.do("GET", "/api/v1/catalog/sku-1", "", "").Code != 200 {
		t.Error("the old table must stay in use")
	}
	if rec := r.do("GET", "/admin/breakers", "", "", "X-Admin-Token", "admin-secre"); rec.Code != 401 {
		t.Errorf("a prefix of the admin token: %d", rec.Code)
	}
}

func TestIdleConnectionsMatchTheBulkhead(t *testing.T) {
	r := newRig(t, func(o *Options, _ *Config) { o.NewTransport = nil })
	for _, spec := range r.g.Table().Config.Upstreams {
		if tr := r.g.Upstream(spec.Name).base.(*http.Transport); tr.MaxIdleConnsPerHost != 64 || tr.MaxIdleConnsPerHost < spec.MaxConcurrent {
			t.Errorf("%s: %d idle connections for a bulkhead of %d", spec.Name, tr.MaxIdleConnsPerHost, spec.MaxConcurrent)
		}
	}
}

func TestIdempotencyKeyBelongsToOneClientAndOneOrder(t *testing.T) {
	r := newRig(t, nil)
	post := func(client, body string) (int, string) {
		rec := r.do("POST", "/api/v1/orders", r.token(t, client), body, "Idempotency-Key", "k-1")
		return rec.Code, rec.Body.String()
	}
	_, first := post("alice", `{"user":"alice","total_cents":500}`)
	if code, again := post("alice", `{"user":"alice","total_cents":500}`); code != 200 || again != first {
		t.Errorf("the same order again: %d %s, want %s", code, again, first)
	}
	if code, _ := post("alice", `{"user":"alice","total_cents":900}`); code != 422 {
		t.Errorf("another order under the same key: %d", code)
	}
	if code, body := post("bob", `{"user":"bob","total_cents":500}`); code != 201 || body == first {
		t.Errorf("bob uses the same key by chance: %d %s", code, body)
	}
}
