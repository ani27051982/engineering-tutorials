// Unit tests for the advanced proxy features: retries, the retry budget,
// idempotency, body replay, outlier ejection, draining, metrics and logs.
// The backends are an in-memory transport, so no sockets are opened.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

// scriptTransport answers by host: a status code, or a refused connection
// for unknown hosts. It records the bodies it received.
type scriptTransport struct {
	mu     sync.Mutex
	status map[string]int
	bodies map[string][]string
	hits   map[string]int
}

func newScript(status map[string]int) *scriptTransport {
	return &scriptTransport{status: status, bodies: map[string][]string{}, hits: map[string]int{}}
}

func (s *scriptTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	var body []byte
	if r.Body != nil {
		body, _ = io.ReadAll(r.Body)
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	s.hits[r.URL.Host]++
	s.bodies[r.URL.Host] = append(s.bodies[r.URL.Host], string(body))
	code, ok := s.status[r.URL.Host]
	if !ok {
		return nil, errors.New("connection refused")
	}
	return &http.Response{StatusCode: code, Header: http.Header{}, Body: io.NopCloser(strings.NewReader(r.URL.Host)), Request: r}, nil
}

func backends2(t *testing.T) (*Backend, *Backend) {
	return mustBackend(t, "a", "http://a.test"), mustBackend(t, "b", "http://b.test")
}

func noSleep(time.Duration) {}

func TestRetryMovesToAnotherBackend(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"a.test": 503, "b.test": 200})
	m := NewProxyMetrics()
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr,
		Retry: &RetryPolicy{MaxAttempts: 3, Sleep: noSleep}, Metrics: m})
	rec := do(p, "1.1.1.1:1")
	if rec.Code != 200 || rec.Header().Get("X-Served-By") != "b" || rec.Header().Get("X-Attempts") != "2" {
		t.Fatalf("code %d served-by %q attempts %q", rec.Code, rec.Header().Get("X-Served-By"), rec.Header().Get("X-Attempts"))
	}
	if body := rec.Body.String(); body != "b.test" {
		t.Fatalf("client saw %q: the failed attempt leaked into the response", body)
	}
	if m.Requests.Value("a", "503") != 1 || m.Requests.Value("b", "200") != 1 || m.Retries.Value("retried") != 1 {
		t.Fatalf("metrics:\n%s", m.Registry)
	}
}

func TestConnectionErrorIsRetried(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"b.test": 200}) // a refuses connections
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr,
		Retry: &RetryPolicy{MaxAttempts: 2, Sleep: noSleep}})
	if rec := do(p, "1.1.1.1:1"); rec.Code != 200 {
		t.Fatalf("code %d", rec.Code)
	}
}

func TestLastAttemptFailureIsReturned(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"a.test": 503, "b.test": 502})
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr,
		Retry: &RetryPolicy{MaxAttempts: 2, Sleep: noSleep}})
	rec := do(p, "1.1.1.1:1")
	if rec.Code != 502 || rec.Header().Get("X-Attempts") != "2" {
		t.Fatalf("code %d attempts %q", rec.Code, rec.Header().Get("X-Attempts"))
	}
}

func TestPostIsNotRetriedUnlessIdempotencyKey(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"a.test": 503, "b.test": 200})
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr,
		Retry: &RetryPolicy{MaxAttempts: 3, Sleep: noSleep}})
	post := func(key string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodPost, "/pay", strings.NewReader(`{"amount":10}`))
		if key != "" {
			r.Header.Set("Idempotency-Key", key)
		}
		rec := httptest.NewRecorder()
		p.ServeHTTP(rec, r)
		return rec
	}
	if rec := post(""); rec.Code != 503 {
		t.Fatalf("plain POST was retried: %d", rec.Code)
	}
	if rec := post("k1"); rec.Code != 200 { // round robin: this one starts on b
		t.Fatalf("POST with key: %d", rec.Code)
	}
	if rec := post("k2"); rec.Code != 200 || rec.Header().Get("X-Attempts") != "2" {
		t.Fatalf("POST with key starting on a: %d attempts %q", rec.Code, rec.Header().Get("X-Attempts"))
	}
	if got := tr.bodies["b.test"]; len(got) != 2 || got[1] != `{"amount":10}` {
		t.Fatalf("the retried attempt must carry the same body: %q", got)
	}
}

func TestRetryBudgetExhaustedReturnsTheFailure(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"a.test": 503, "b.test": 503})
	clk := newFakeClock()
	m := NewProxyMetrics()
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr, Metrics: m,
		Retry: &RetryPolicy{MaxAttempts: 3, Sleep: noSleep, Budget: NewRetryBudget(0.1, 0, 10, clk.now)}})
	for i := 0; i < 100; i++ {
		do(p, "1.1.1.1:1")
	}
	upstream := m.Requests.Total()
	if upstream > 112 { // 100 tries + at most 10% retries (+ rounding)
		t.Fatalf("%v upstream attempts for 100 requests: the budget did not hold", upstream)
	}
	if m.Retries.Value("budget_exhausted") < 80 {
		t.Fatalf("budget_exhausted = %v", m.Retries.Value("budget_exhausted"))
	}
}

func TestOutlierEjectionInTheProxy(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"a.test": 500, "b.test": 200})
	clk := newFakeClock()
	m := NewProxyMetrics()
	cfg := DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 50
	o := NewOutlierDetector(cfg, clk.now, a, b)
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr, Outlier: o, Metrics: m})
	for i := 0; i < 20; i++ {
		do(p, "1.1.1.1:1")
	}
	if m.Requests.Value("a", "500") != 5 || m.Ejections.Value("a", "consecutive_5xx") != 1 {
		t.Fatalf("a should get exactly 5 requests before ejection:\n%s", m.Registry)
	}
	if !strings.Contains(m.Registry.String(), `lb_backend_up{backend="a"} 0`) {
		t.Fatalf("gauge should show a down:\n%s", m.Registry)
	}
}

func TestDrainingBackendGetsNoNewRequests(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"a.test": 200, "b.test": 200})
	pl := NewPool(PoolConfig{}, nil, a, b)
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a, b), Backends: []*Backend{a, b}, Transport: tr, Pool: pl})
	pl.Remove(b)
	for i := 0; i < 6; i++ {
		if rec := do(p, "1.1.1.1:1"); rec.Header().Get("X-Served-By") != "a" {
			t.Fatal("a draining backend received a new request")
		}
	}
}

func TestStructuredLogCarriesRequestID(t *testing.T) {
	a, _ := backends2(t)
	tr := newScript(map[string]int{"a.test": 200})
	var buf bytes.Buffer
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a), Backends: []*Backend{a}, Transport: tr,
		Logger: slog.New(slog.NewJSONHandler(&buf, nil))})
	r := httptest.NewRequest(http.MethodGet, "/orders", nil)
	r.Header.Set("X-Request-Id", "req-abc")
	rec := httptest.NewRecorder()
	p.ServeHTTP(rec, r)
	var line map[string]any
	if err := json.Unmarshal(buf.Bytes(), &line); err != nil {
		t.Fatalf("not one JSON line: %q", buf.String())
	}
	if line["request_id"] != "req-abc" || line["backend"] != "a" || line["status"] != float64(200) || line["path"] != "/orders" {
		t.Fatalf("log line %v", line)
	}
	if rec.Header().Get("X-Request-Id") != "req-abc" {
		t.Fatal("the request id should come back to the client")
	}
	// Without an incoming id the proxy makes one.
	buf.Reset()
	rec = do(p, "1.1.1.1:1")
	if id := rec.Header().Get("X-Request-Id"); !strings.HasPrefix(id, "lb-") || !strings.Contains(buf.String(), id) {
		t.Fatalf("generated id %q, log %q", id, buf.String())
	}
}

func TestMetricsEndpoint(t *testing.T) {
	a, _ := backends2(t)
	tr := newScript(map[string]int{"a.test": 200})
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a), Backends: []*Backend{a}, Transport: tr, Metrics: NewProxyMetrics()})
	h := p.Handler()
	for i := 0; i < 3; i++ {
		h.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, "/x", nil))
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/metrics", nil))
	body := rec.Body.String()
	for _, want := range []string{
		`lb_upstream_requests_total{backend="a",code="200"} 3`, `lb_responses_total{code="200"} 3`,
		`lb_request_duration_seconds_count 3`, `lb_backend_active_requests{backend="a"} 0`,
		"# TYPE lb_request_duration_seconds histogram",
	} {
		if !strings.Contains(body, want+"\n") && !strings.Contains(body, want) {
			t.Fatalf("missing %q in\n%s", want, body)
		}
	}
	if !strings.HasPrefix(rec.Header().Get("Content-Type"), "text/plain; version=0.0.4") {
		t.Fatalf("content type %q", rec.Header().Get("Content-Type"))
	}
	if tr.hits["a.test"] != 3 {
		t.Fatal("/metrics must be answered by the proxy, not forwarded")
	}
	// A proxy without metrics answers 404.
	bare, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a), Backends: []*Backend{a}, Transport: tr})
	rec = httptest.NewRecorder()
	bare.MetricsHandler().ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/metrics", nil))
	if rec.Code != 404 {
		t.Fatalf("code %d", rec.Code)
	}
}

func TestAddBackendAtRuntimeWithPool(t *testing.T) {
	a, b := backends2(t)
	tr := newScript(map[string]int{"a.test": 200, "b.test": 200})
	pl := NewPool(PoolConfig{}, nil, a)
	p, _ := NewProxy(ProxyConfig{Strategy: NewLeastRequest(pl, 2, nil), Backends: []*Backend{a}, Transport: tr, Pool: pl})
	if err := p.AddBackend(b); err != nil {
		t.Fatal(err)
	}
	pl.Add(b)
	seen := map[string]bool{}
	for i := 0; i < 20; i++ {
		seen[do(p, "1.1.1.1:1").Header().Get("X-Served-By")] = true
	}
	if !seen["b"] || len(p.Backends()) != 2 {
		t.Fatalf("new backend never used: %v", seen)
	}
}

func TestRemoveBackendForgetsItEverywhere(t *testing.T) {
	tr := newScript(map[string]int{"new.test": 200})
	pl := NewPool(PoolConfig{}, nil)
	cfg := DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 50
	o, h, m := NewOutlierDetector(cfg, nil), NewPassiveHealth(1000, time.Hour, nil), NewProxyMetrics()
	var mu sync.Mutex // probes run at the same time
	probed := map[string]int{}
	ah := NewActiveHealth(ActiveHealthConfig{}, func(_ context.Context, b *Backend) error {
		mu.Lock()
		defer mu.Unlock()
		probed[b.Name]++
		return nil
	}, nil, nil)
	p, _ := NewProxy(ProxyConfig{Strategy: NewLeastRequest(pl, 2, nil), Pool: pl, Transport: tr, Outlier: o, Health: h, Active: ah, Metrics: m})
	var live []*Backend
	for deploy := 1; deploy <= 5; deploy++ { // rolling deploys, each with 4 new backends
		live = nil
		for i := 0; i < 4; i++ {
			b := mustBackend(t, fmt.Sprintf("v%d-%d", deploy, i), "http://new.test")
			if err := p.AddBackend(b); err != nil {
				t.Fatal(err)
			}
			ah.Add(b)
			live = append(live, b)
		}
		pl.Apply(uint64(deploy), live)
		for _, d := range pl.Reap() {
			p.RemoveBackend(d.Backend)
			p.RemoveBackend(d.Backend) // a second call does nothing
			p.recordFailure(d.Backend) // an answer that arrives late is not remembered
			p.countTry(d.Backend, 502)
		}
		for i := 0; i < 40; i++ {
			if rec := do(p, "1.1.1.1:1"); rec.Code != 200 {
				t.Fatalf("deploy %d: status %d", deploy, rec.Code)
			}
		}
	}
	ah.Tick(context.Background())
	text := m.Registry.String()
	if up := strings.Count(text, "lb_backend_up{"); up != 4 || strings.Contains(text, "v1-") || len(p.Backends()) != 4 {
		t.Fatalf("backends of old deploys are still there (%d in the proxy):\n%s", len(p.Backends()), text)
	}
	if len(o.hosts) != 4 || len(o.order) != 4 || len(h.state) != 4 || len(ah.state) != 4 || probed["v1-0"] != 0 {
		t.Fatalf("outlier %d, passive %d, active %d, probed %v", len(o.hosts), len(h.state), len(ah.state), probed)
	}
	// The cap counts the 4 live backends, not the 20 there have ever been.
	for i := 0; i < 5; i++ {
		for _, b := range live {
			o.Record(b, false)
		}
	}
	if n := len(o.Ejected()); n != 2 {
		t.Fatalf("%d of 4 live backends ejected with a 50%% cap", n)
	}
	o.Remove(NewBackend("never seen", 1))
}

func TestPanicInAKeyFuncIsA500AndLogged(t *testing.T) {
	a, _ := backends2(t)
	var buf bytes.Buffer
	m := NewProxyMetrics()
	p, _ := NewProxy(ProxyConfig{Strategy: NewRoundRobin(a), Backends: []*Backend{a}, Transport: newScript(nil), Metrics: m,
		Key: func(*http.Request) string { panic("no user in the request") }, Logger: slog.New(slog.NewJSONHandler(&buf, nil))})
	rec := do(p, "1.1.1.1:1")
	if rec.Code != 500 || rec.Header().Get("X-Request-Id") == "" || m.Responses.Value("500") != 1 {
		t.Fatalf("status %d, id %q", rec.Code, rec.Header().Get("X-Request-Id"))
	}
	if out := buf.String(); !strings.Contains(out, `"msg":"panic"`) || !strings.Contains(out, "no user in the request") {
		t.Fatalf("log %q", out)
	}
}

func TestSamplingFindsTheLastSurvivors(t *testing.T) {
	bs := pool(200)
	for i, b := range bs {
		b.Name = fmt.Sprint(i)
	}
	pl := NewPool(PoolConfig{}, nil, bs...)
	for _, s := range []Strategy{NewPowerOfTwoChoices(nil, bs...), NewLeastRequest(pl, 2, nil)} {
		for _, survivors := range [][]int{{42}, {7, 199}, {1, 2, 3}} {
			alive := func(b *Backend) bool {
				for _, i := range survivors {
					if b == bs[i] {
						return true
					}
				}
				return false
			}
			got := map[string]bool{}
			for i := 0; i < 300; i++ {
				b, err := s.Pick("", alive)
				if err != nil || !alive(b) {
					t.Fatalf("%s: %v %v with survivors %v", s.Name(), b, err, survivors)
				}
				got[b.Name] = true
			}
			if len(got) != len(survivors) {
				t.Errorf("%s used %v of the survivors %v", s.Name(), got, survivors)
			}
		}
		if _, err := s.Pick("", noneAlive); err != ErrNoBackend {
			t.Errorf("%s: %v, want ErrNoBackend", s.Name(), err)
		}
	}
}

// pickFunc is a strategy made of one function.
type pickFunc func(alive func(*Backend) bool) (*Backend, error)

func (pickFunc) Name() string { return "test" }
func (f pickFunc) Pick(_ string, alive func(*Backend) bool) (*Backend, error) {
	return f(alive)
}

func TestBackendRemovedRightAfterThePickIsReplaced(t *testing.T) {
	a, b := backends2(t)
	var p *Proxy
	rr := NewRoundRobin(a, b)
	racing := pickFunc(func(alive func(*Backend) bool) (*Backend, error) {
		x, err := rr.Pick("", alive)
		if x == a {
			p.RemoveBackend(a) // the drain ends exactly now
		}
		return x, err
	})
	tr := newScript(map[string]int{"a.test": 200, "b.test": 200})
	p, _ = NewProxy(ProxyConfig{Strategy: racing, Backends: []*Backend{a, b}, Transport: tr})
	if rec := do(p, "1.1.1.1:1"); rec.Code != 200 || rec.Header().Get("X-Served-By") != "b" {
		t.Fatalf("status %d from %q, want b to take over", rec.Code, rec.Header().Get("X-Served-By"))
	}
	// A strategy that insists on a backend the proxy does not know is a bug.
	stubborn := pickFunc(func(func(*Backend) bool) (*Backend, error) { return a, nil })
	p, _ = NewProxy(ProxyConfig{Strategy: stubborn, Backends: []*Backend{b}, Transport: tr})
	if rec := do(p, "1.1.1.1:1"); rec.Code != 500 {
		t.Fatalf("status %d, want 500", rec.Code)
	}
}
