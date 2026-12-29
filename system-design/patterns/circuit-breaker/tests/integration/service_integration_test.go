//go:build integration

// Package integration runs the product API over real localhost HTTP
// (port 0) against the fake downstream, breaks the downstream on purpose
// and checks responses, headers, /breakers and /metrics. The breakers run
// on a manual clock, so open durations pass without sleeping. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	cb "tutorials/system-design/patterns/circuit-breaker"
	"tutorials/system-design/patterns/circuit-breaker/internal/sim"
)

type env struct {
	down  *cb.Downstream
	svc   *cb.Service
	url   string
	clock *cb.ManualClock
	logs  *syncBuffer
}

type syncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *syncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}

func newEnv(t *testing.T, mutate func(*cb.ServiceConfig)) *env {
	t.Helper()
	e := &env{down: cb.NewDownstream(300 * time.Millisecond), clock: cb.NewManualClock(cb.Epoch), logs: &syncBuffer{}}
	ds := httptest.NewServer(e.down.Handler())
	t.Cleanup(ds.Close)
	cfg := cb.ServiceConfig{
		DownstreamURL: ds.URL,
		Scope:         cb.PerEndpoint,
		Breaker:       cb.DefaultConfig(""),
		Clock:         e.clock,
		Timeout:       time.Second,
		Logger:        slog.New(slog.NewJSONHandler(e.logs, nil)),
	}
	if mutate != nil {
		mutate(&cfg)
	}
	svc, err := cb.NewService(cfg)
	if err != nil {
		t.Fatal(err)
	}
	e.svc = svc
	front := httptest.NewServer(svc.Handler())
	t.Cleanup(front.Close)
	e.url = front.URL
	return e
}

type reply struct {
	code    int
	source  string
	state   string
	header  http.Header
	body    string
	payload map[string]any
}

func (e *env) get(t *testing.T, path string, hdr ...string) reply {
	t.Helper()
	req, _ := http.NewRequest(http.MethodGet, e.url+path, nil)
	for i := 0; i+1 < len(hdr); i += 2 {
		req.Header.Set(hdr[i], hdr[i+1])
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	r := reply{code: resp.StatusCode, source: resp.Header.Get("X-Fallback"), state: resp.Header.Get("X-Breaker-State"), header: resp.Header, body: string(data)}
	_ = json.Unmarshal(data, &r.payload)
	return r
}

func (e *env) metrics(t *testing.T) string {
	t.Helper()
	return e.get(t, "/metrics").body
}

func TestHealthyRequestsAndHeaders(t *testing.T) {
	e := newEnv(t, nil)
	r := e.get(t, "/price/sku-1", "X-Request-Id", "req-42")
	if r.code != 200 || r.source != "primary" || r.state != "closed" || r.header.Get("X-Request-Id") != "req-42" || r.header.Get("X-Attempts") != "1" {
		t.Fatalf("%+v", r)
	}
	if v := r.payload["value"].(map[string]any); v["sku"] != "sku-1" {
		t.Fatal(r.body)
	}
	if e.get(t, "/stock/sku-1").code != 200 || e.get(t, "/recommendations/alice").source != "primary" {
		t.Fatal("other routes")
	}
	if e.get(t, "/health").body != "ok\n" {
		t.Fatal("health")
	}
	if !strings.Contains(e.logs.String(), `"request_id":"req-42"`) {
		t.Fatalf("no structured log line with the request id:\n%s", e.logs.String())
	}
}

func TestBreakerOpensServesCacheAndStopsLoad(t *testing.T) {
	e := newEnv(t, nil)
	e.get(t, "/price/sku-1") // cached
	_ = e.down.SetMode("price", cb.ModeFail)
	for i := 0; i < 19; i++ {
		r := e.get(t, "/price/sku-1")
		if r.code != 200 || r.source != "cache" {
			t.Fatalf("call %d: %+v", i, r)
		}
	}
	calls := e.down.Calls("price")
	r := e.get(t, "/price/sku-1")
	if r.state != "open" || r.source != "cache" || r.payload["stale_seconds"] == nil {
		t.Fatalf("%+v", r)
	}
	r = e.get(t, "/price/sku-9") // never cached, and price has no safe default
	if r.code != 503 || r.header.Get("Retry-After") != "1" || r.source != "none" {
		t.Fatalf("%+v", r)
	}
	if e.down.Calls("price") != calls {
		t.Fatal("an open breaker let calls reach the dependency")
	}
	m := e.metrics(t)
	for _, want := range []string{
		`circuit_breaker_state{breaker="` + e.svc.Breakers().Keys()[0] + `",state="open"} 1`,
		`fallback_responses_total{route="price",source="cache"} 20`,
		`fallback_responses_total{route="price",source="none"} 1`,
		`http_requests_total{route="price",code="503"} 1`,
		`circuit_breaker_transitions_total{breaker="` + e.svc.Breakers().Keys()[0] + `",from="closed",to="open"} 1`,
	} {
		if !strings.Contains(m, want) {
			t.Errorf("metrics lack %s\n%s", want, m)
		}
	}
	if !strings.Contains(e.logs.String(), `"msg":"breaker transition"`) {
		t.Error("no log line for the transition")
	}
}

func TestHalfOpenProbesCloseTheBreakerAfterRecovery(t *testing.T) {
	e := newEnv(t, nil)
	_ = e.down.SetMode("price", cb.ModeFail)
	for i := 0; i < 20; i++ {
		e.get(t, "/price/sku-1")
	}
	_ = e.down.SetMode("price", cb.ModeOK)
	if r := e.get(t, "/price/sku-1"); r.state != "open" {
		t.Fatalf("%+v", r)
	}
	e.clock.Advance(time.Second)
	for i := 0; i < 3; i++ {
		if r := e.get(t, "/price/sku-1"); r.source != "primary" {
			t.Fatalf("probe %d: %+v", i, r)
		}
	}
	snaps := e.svc.Breakers().Snapshots()
	if snaps[0].State != cb.Closed || snaps[0].Counters.Opens != 1 {
		t.Fatalf("%+v", snaps[0])
	}
}

func TestSlowDependencyTimesOutAndOpensTheBreaker(t *testing.T) {
	e := newEnv(t, func(c *cb.ServiceConfig) { c.Timeout = 30 * time.Millisecond })
	_ = e.down.SetMode("stock", cb.ModeSlow)
	for i := 0; i < 20; i++ {
		r := e.get(t, "/stock/sku-1")
		if r.code != 200 || r.source != "default" {
			t.Fatalf("call %d: %+v", i, r)
		}
	}
	r := e.get(t, "/stock/sku-1")
	if r.state != "open" || r.payload["value"].(map[string]any)["in_stock"] != nil {
		t.Fatalf("%+v", r)
	}
	if v := sim.SumMetricWhere(e.metrics(t), "circuit_breaker_calls_total", `outcome="failure"`); v != 20 {
		t.Fatalf("20 timeouts should be 20 failures, got %v", v)
	}
	if e.svc.Metrics().Inflight() != 0 {
		t.Fatal("timed-out attempts are still counted in flight")
	}
}

func TestPerEndpointIsolatesAndPerHostDoesNot(t *testing.T) {
	for _, scope := range []cb.Scope{cb.PerEndpoint, cb.PerHost} {
		e := newEnv(t, func(c *cb.ServiceConfig) { c.Scope = scope })
		_ = e.down.SetMode("price", cb.ModeFail)
		for i := 0; i < 20; i++ {
			e.get(t, "/price/sku-1")
		}
		r := e.get(t, "/stock/sku-1")
		if scope == cb.PerEndpoint && (r.source != "primary" || len(e.svc.Breakers().Keys()) != 2) {
			t.Fatalf("per endpoint: healthy /stock was affected: %+v", r)
		}
		if scope == cb.PerHost && (r.source != "default" || r.state != "open") {
			t.Fatalf("per host: one breaker for both routes, so /stock is rejected too: %+v", r)
		}
	}
}

func TestNotFoundPassesThroughAndDoesNotCount(t *testing.T) {
	e := newEnv(t, nil)
	for i := 0; i < 30; i++ {
		if r := e.get(t, "/price/missing-1"); r.code != 404 || r.source != "none" {
			t.Fatalf("%+v", r)
		}
	}
	if s := e.svc.Breakers().Snapshots()[0]; s.State != cb.Closed || s.Counters.Failures != 0 {
		t.Fatalf("404s counted as failures: %+v", s)
	}
}

func TestRetriesHideASingleFailureAndAreCounted(t *testing.T) {
	e := newEnv(t, func(c *cb.ServiceConfig) {
		c.Retry = cb.NewRetryPolicy(2, time.Millisecond, time.Millisecond, cb.NewRetryBudget(0.5, 10, 10, c.Clock), 1)
	})
	_ = e.down.SetMode("recs", cb.ModeFail)
	r := e.get(t, "/recommendations/alice")
	if r.header.Get("X-Attempts") != "2" || r.source != "degraded" {
		t.Fatalf("%+v", r)
	}
	if !strings.Contains(e.metrics(t), `retries_total{outcome="retried"} 1`) {
		t.Fatal(e.metrics(t))
	}
}

func TestBreakersEndpointAndMetricsFormat(t *testing.T) {
	e := newEnv(t, nil)
	e.get(t, "/price/sku-1")
	var snaps []map[string]any
	if err := json.Unmarshal([]byte(e.get(t, "/breakers").body), &snaps); err != nil || len(snaps) != 1 || snaps[0]["state"] != "closed" {
		t.Fatalf("%v %v", snaps, err)
	}
	m := e.metrics(t)
	for _, want := range []string{"# TYPE circuit_breaker_state gauge", "# TYPE http_request_duration_seconds histogram",
		"http_request_duration_seconds_count 1", "downstream_inflight_requests 0", "circuit_breaker_failure_rate_percent{"} {
		if !strings.Contains(m, want) {
			t.Errorf("metrics lack %q", want)
		}
	}
}

func TestConcurrentClientsDuringAnOutage(t *testing.T) {
	e := newEnv(t, nil)
	for i := 0; i < 10; i++ {
		e.get(t, "/price/sku-"+string(rune('0'+i)))
	}
	_ = e.down.SetMode("price", cb.ModeFail)
	var wg sync.WaitGroup
	var mu sync.Mutex
	codes := map[int]int{}
	for c := 0; c < 8; c++ {
		wg.Add(1)
		go func(c int) {
			defer wg.Done()
			for i := 0; i < 50; i++ {
				ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
				req, _ := http.NewRequestWithContext(ctx, http.MethodGet, e.url+"/price/sku-"+string(rune('0'+(i+c)%10)), nil)
				resp, err := http.DefaultClient.Do(req)
				cancel()
				if err != nil {
					t.Error(err)
					return
				}
				_, _ = io.Copy(io.Discard, resp.Body)
				resp.Body.Close()
				mu.Lock()
				codes[resp.StatusCode]++
				mu.Unlock()
			}
		}(c)
	}
	wg.Wait()
	if codes[200] != 400 {
		t.Fatalf("codes %v: every sku was cached, so every caller should get a 200", codes)
	}
	m := e.metrics(t)
	permitted := sim.SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="success"`) +
		sim.SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="failure"`) +
		sim.SumMetricWhere(m, "circuit_breaker_calls_total", `outcome="late"`)
	if int(permitted) != e.down.TotalCalls() {
		t.Fatalf("breaker permitted %v calls, downstream saw %d", permitted, e.down.TotalCalls())
	}
}

func TestRealHTTPLoadRunIsCorrect(t *testing.T) {
	res, err := sim.RunHTTP(8, 1200)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}

// answers starts a dependency that always answers with one status and body.
func answers(t *testing.T, code int, body string) *httptest.Server {
	t.Helper()
	ds := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(code)
		_, _ = io.WriteString(w, body)
	}))
	t.Cleanup(ds.Close)
	return ds
}

func TestTooManyRequestsIsAFailureAndIsNotRetried(t *testing.T) {
	ds := answers(t, http.StatusTooManyRequests, "slow down")
	e := newEnv(t, func(c *cb.ServiceConfig) {
		c.DownstreamURL = ds.URL
		c.Retry = cb.NewRetryPolicy(3, time.Millisecond, time.Millisecond, nil, 1)
	})
	r := e.get(t, "/stock/sku-1")
	if r.code != 200 || r.source != "default" || r.header.Get("X-Attempts") != "1" {
		t.Fatalf("%+v", r)
	}
	if r := e.get(t, "/price/sku-1"); r.code != 429 {
		t.Fatalf("no fallback for this price, so the 429 is passed on: %+v", r)
	}
	if s := e.svc.Breakers().Snapshots()[0]; s.Counters.Failures != 1 {
		t.Fatalf("a 429 counts as a failure: %+v", s)
	}
}

func TestDeletedProductIsNotServedFromTheCache(t *testing.T) {
	var code atomic.Int64
	code.Store(200)
	ds := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(int(code.Load()))
		_, _ = io.WriteString(w, `{"sku":"sku-1","price_cents":1999,"version":1}`)
	}))
	t.Cleanup(ds.Close)
	e := newEnv(t, func(c *cb.ServiceConfig) { c.DownstreamURL = ds.URL })
	for _, step := range []struct {
		dependency, want int
	}{{200, 200}, {404, 404}, {503, 502}} {
		code.Store(int64(step.dependency))
		if r := e.get(t, "/price/sku-1"); r.code != step.want {
			t.Fatalf("dependency answers %d: got %d from %s: %s", step.dependency, r.code, r.source, r.body)
		}
	}
}

func TestNewServiceRefusesABadConfig(t *testing.T) {
	bad := cb.DefaultConfig("")
	bad.MinimumCalls = 100 // more than the 50 calls the window holds
	if _, err := cb.NewService(cb.ServiceConfig{DownstreamURL: "http://127.0.0.1:1", Breaker: bad}); !errors.Is(err, cb.ErrInvalidConfig) {
		t.Fatalf("got %v, want ErrInvalidConfig", err)
	}
	if _, err := cb.NewService(cb.ServiceConfig{DownstreamURL: "not a url"}); err == nil {
		t.Fatal("a URL without a host was accepted")
	}
}

func TestBadIDsNeverReachTheDependency(t *testing.T) {
	e := newEnv(t, nil)
	for _, id := range []string{strings.Repeat("a", 129), "%2e", "%2e%2e"} {
		if r := e.get(t, "/price/"+id); r.code != 400 {
			t.Errorf("id %.20s (%d bytes): %d %s", id, len(id), r.code, r.body)
		}
	}
	if n := e.down.TotalCalls(); n != 0 || len(e.svc.Breakers().Keys()) != 0 {
		t.Fatalf("%d calls reached the dependency", n)
	}
	if r := e.get(t, "/price/"+strings.Repeat("a", 128)); r.code != 200 {
		t.Fatalf("128 bytes are allowed: %+v", r)
	}
	if !strings.Contains(e.metrics(t), `http_requests_total{route="price",code="400"} 3`) {
		t.Fatal(e.metrics(t))
	}
}

func TestLongRequestIDIsReplaced(t *testing.T) {
	e := newEnv(t, nil)
	r := e.get(t, "/price/sku-1", "X-Request-Id", strings.Repeat("x", 5000))
	if got := r.header.Get("X-Request-Id"); !strings.HasPrefix(got, "cb-") {
		t.Fatalf("a %d byte request id was kept, echoed and logged", len(got))
	}
}

func TestClientThatLeavesIsNotCountedAsAServerError(t *testing.T) {
	e := newEnv(t, nil)
	_ = e.down.SetMode("price", cb.ModeSlow)
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	go func() {
		for e.svc.Metrics().Inflight() == 0 { // the call has reached the dependency
			runtime.Gosched()
		}
		cancel()
	}()
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, e.url+"/price/sku-1", nil)
	if resp, err := http.DefaultClient.Do(req); err == nil {
		resp.Body.Close()
		t.Fatal("expected the client to give up")
	}
	requests := e.svc.Metrics().Requests
	for deadline := time.Now().Add(20 * time.Second); requests.Total() == 0 && time.Now().Before(deadline); {
		runtime.Gosched()
	}
	if requests.Value("price", "499") != 1 {
		t.Fatalf("a client that left was counted as something else:\n%s", e.metrics(t))
	}
	if c := e.svc.Breakers().Snapshots()[0].Counters; c.Canceled != 1 || c.Successes+c.Failures != 0 {
		t.Fatalf("breaker counters %+v", c)
	}
}

func TestServicesWithoutASeedDoNotProbeInLockstep(t *testing.T) {
	ds := answers(t, http.StatusServiceUnavailable, "down")
	distinct := map[time.Duration]bool{}
	for i := 0; i < 3; i++ {
		e := newEnv(t, func(c *cb.ServiceConfig) { c.DownstreamURL, c.Breaker.OpenJitter = ds.URL, 0.2 })
		for j := 0; j < 20; j++ {
			e.get(t, "/stock/sku-1")
		}
		distinct[e.svc.Breakers().Snapshots()[0].RetryAfter] = true
	}
	if len(distinct) != 3 {
		t.Fatalf("3 instances that opened together stay open for %v", distinct)
	}
}

func TestTrailingSlashInTheDownstreamURL(t *testing.T) {
	ds := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/pricing/price/sku-1" {
			http.NotFound(w, r)
			return
		}
		_, _ = io.WriteString(w, `{"sku":"sku-1","price_cents":1,"version":1}`)
	}))
	t.Cleanup(ds.Close)
	e := newEnv(t, func(c *cb.ServiceConfig) { c.DownstreamURL = ds.URL + "/pricing/" })
	if r := e.get(t, "/price/sku-1"); r.code != 200 {
		t.Fatalf("%+v", r)
	}
}

type panicking struct{}

func (panicking) RoundTrip(*http.Request) (*http.Response, error) { panic("bug in the transport") }

func TestPanicIsAnswered500AndRecorded(t *testing.T) {
	e := newEnv(t, func(c *cb.ServiceConfig) { c.Client = &http.Client{Transport: panicking{}} })
	if r := e.get(t, "/stock/sku-1"); r.code != 500 || strings.Contains(r.body, "transport") {
		t.Fatalf("%+v", r)
	}
	if !strings.Contains(e.metrics(t), `http_requests_total{route="stock",code="500"} 1`) || !strings.Contains(e.logs.String(), "bug in the transport") {
		t.Fatalf("the panic was not counted or not logged:\n%s", e.logs.String())
	}
	if e.svc.Metrics().Inflight() != 0 || e.svc.Breakers().Snapshots()[0].Counters.Failures != 1 {
		t.Fatal("the panic left the call open")
	}
}

func TestRetryAfterIsAtLeastOneSecondWhileHalfOpen(t *testing.T) {
	e := newEnv(t, func(c *cb.ServiceConfig) { c.Breaker.HalfOpenProbes = 1 })
	_ = e.down.SetMode("price", cb.ModeFail)
	for i := 0; i < 20; i++ {
		e.get(t, "/price/sku-1")
	}
	e.clock.Advance(time.Second)
	probe, err := e.svc.Breakers().Get(e.svc.Breakers().Keys()[0]).Acquire() // takes the only probe slot
	if err != nil {
		t.Fatal(err)
	}
	defer probe.Done(nil)
	if r := e.get(t, "/price/sku-1"); r.code != 503 || r.header.Get("Retry-After") != "1" {
		t.Fatalf("%d, Retry-After %q", r.code, r.header.Get("Retry-After"))
	}
}
