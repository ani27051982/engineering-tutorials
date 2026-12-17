//go:build integration

// Integration tests for the advanced features over real localhost HTTP:
// per-try timeouts with retries, draining an in-flight request, active
// health checks against /healthz, outlier ejection of a crashed backend,
// GET /metrics, and the real-HTTP half of the load test.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"context"
	"io"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	lb "tutorials/system-design/load-balancing"
	"tutorials/system-design/load-balancing/internal/sim"
)

func backendFor(t *testing.T, name string, h http.HandlerFunc) (*lb.Backend, *httptest.Server) {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	b, err := lb.NewHTTPBackend(name, 1, srv.URL)
	if err != nil {
		t.Fatal(err)
	}
	return b, srv
}

func TestPerTryTimeoutRetriesOnAFastBackend(t *testing.T) {
	var slowCancelled atomic.Bool
	release := make(chan struct{})
	defer close(release)
	slow, _ := backendFor(t, "slow", func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-r.Context().Done(): // the proxy gave up on this try
			slowCancelled.Store(true)
		case <-release:
		}
	})
	fast, _ := backendFor(t, "fast", func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "fast") })
	m := lb.NewProxyMetrics()
	srv := front(t, lb.ProxyConfig{
		Strategy: lb.NewRoundRobin(slow, fast), Backends: []*lb.Backend{slow, fast}, Metrics: m,
		Retry: &lb.RetryPolicy{MaxAttempts: 2, PerTryTimeout: 500 * time.Millisecond},
	})
	resp, err := http.Get(srv.URL + "/")
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 || string(body) != "fast" || resp.Header.Get("X-Attempts") != "2" {
		t.Fatalf("code %d body %q attempts %q", resp.StatusCode, body, resp.Header.Get("X-Attempts"))
	}
	if m.Requests.Value("slow", "504") != 1 {
		t.Fatalf("the slow try should be recorded as 504:\n%s", m.Registry)
	}
	deadline := time.Now().Add(5 * time.Second)
	for !slowCancelled.Load() && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	if !slowCancelled.Load() {
		t.Fatal("the slow backend never saw the cancelled try")
	}
}

func TestPerTryTimeoutOnLastAttemptGives504(t *testing.T) {
	release := make(chan struct{})
	defer close(release)
	slow, _ := backendFor(t, "slow", func(w http.ResponseWriter, r *http.Request) {
		select {
		case <-r.Context().Done():
		case <-release:
		}
	})
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(slow), Backends: []*lb.Backend{slow},
		Retry: &lb.RetryPolicy{MaxAttempts: 1, PerTryTimeout: 50 * time.Millisecond}})
	if code, _ := get(t, srv.URL); code != http.StatusGatewayTimeout {
		t.Fatalf("code %d, want 504", code)
	}
}

func TestDrainingLetsInFlightRequestFinish(t *testing.T) {
	entered := make(chan struct{}, 1)
	release := make(chan struct{})
	a, _ := backendFor(t, "a", func(w http.ResponseWriter, _ *http.Request) {
		entered <- struct{}{}
		<-release
		_, _ = io.WriteString(w, "a finished")
	})
	b, _ := backendFor(t, "b", func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "b") })
	pool := lb.NewPool(lb.PoolConfig{DrainTimeout: 30 * time.Second}, nil, a, b)
	// Round robin starts with a, so the first request is the in-flight one.
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a, b), Backends: []*lb.Backend{a, b}, Pool: pool})

	done := make(chan string)
	go func() {
		resp, err := http.Get(srv.URL)
		if err != nil {
			done <- "error: " + err.Error()
			return
		}
		body, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		done <- string(body)
	}()
	<-entered // the request is in flight on a
	pool.Remove(a)
	if got := pool.Reap(); len(got) != 0 {
		t.Fatalf("a was reaped with a request in flight: %+v", got)
	}
	for i := 0; i < 4; i++ {
		if _, body := get(t, srv.URL); body != "b" {
			t.Fatalf("new request went to a draining backend: %q", body)
		}
	}
	close(release)
	if got := <-done; got != "a finished" {
		t.Fatalf("in-flight request: %q", got)
	}
	if got := pool.Reap(); len(got) != 1 || got[0].Backend != a || got[0].Forced != 0 {
		t.Fatalf("clean drain: %+v", got)
	}
}

func TestActiveHealthChecksOverHTTP(t *testing.T) {
	var healthy atomic.Bool
	healthy.Store(true)
	a, _ := backendFor(t, "a", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/healthz" && !healthy.Load() {
			http.Error(w, "down", http.StatusServiceUnavailable)
			return
		}
		_, _ = io.WriteString(w, "a")
	})
	b, _ := backendFor(t, "b", nameHandler("b"))
	now := time.Unix(1_700_000_000, 0)
	active := lb.NewActiveHealth(lb.ActiveHealthConfig{Interval: time.Second, UnhealthyThreshold: 2, HealthyThreshold: 1},
		lb.HTTPProbe(nil, "/healthz"), func() time.Time { return now }, nil, a, b)
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(a, b), Backends: []*lb.Backend{a, b}, Active: active})
	tick := func() {
		active.Tick(context.Background())
		now = now.Add(time.Second)
	}
	healthy.Store(false)
	tick()
	tick()
	if active.Healthy(a) {
		t.Fatal("a should be unhealthy after 2 failed probes")
	}
	for i := 0; i < 4; i++ {
		if _, body := get(t, srv.URL); body != "b" {
			t.Fatalf("request reached unhealthy a: %q", body)
		}
	}
	healthy.Store(true)
	tick()
	if !active.Healthy(a) {
		t.Fatal("a should be healthy again after 1 good probe")
	}
}

func TestOutlierEjectsCrashedBackendAndMetricsShowIt(t *testing.T) {
	a, srvA := backendFor(t, "a", nameHandler("a"))
	b, _ := backendFor(t, "b", nameHandler("b"))
	c, _ := backendFor(t, "c", nameHandler("c"))
	srvA.Close() // crashed: connection refused from now on
	m := lb.NewProxyMetrics()
	cfg := lb.DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 34
	all := []*lb.Backend{a, b, c}
	p, err := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewPowerOfTwoChoices(rand.New(rand.NewPCG(1, 2)), all...), Backends: all,
		Outlier: lb.NewOutlierDetector(cfg, nil, all...), Metrics: m,
		Retry: &lb.RetryPolicy{MaxAttempts: 2, Budget: lb.NewRetryBudget(0.5, 5, 20, nil)}})
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(p.Handler())
	t.Cleanup(srv.Close)
	for i := 0; i < 60; i++ {
		if code, _ := get(t, srv.URL+"/work"); code != 200 {
			t.Fatalf("request %d: %d (retries should hide the crashed backend)", i, code)
		}
	}
	_, metrics := get(t, srv.URL+"/metrics")
	for _, want := range []string{
		`lb_ejections_total{backend="a",reason="consecutive_5xx"} 1`,
		`lb_upstream_requests_total{backend="a",code="502"} 5`,
		`lb_backend_up{backend="a"} 0`,
		`lb_responses_total{code="200"} 60`,
	} {
		if !strings.Contains(metrics, want) {
			t.Fatalf("missing %q in\n%s", want, metrics)
		}
	}
}

func TestRealHTTPLoadRunIsCorrect(t *testing.T) {
	res, err := sim.RunHTTP(4, 400)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
	if len(res.ByBackend) != 4 {
		t.Fatalf("P2C should use every backend: %v", res.ByBackend)
	}
}
