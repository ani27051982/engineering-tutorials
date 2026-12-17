//go:build integration

// Integration tests for the distributed part of the lesson over real
// localhost HTTP: two gateway nodes sharing one store, /metrics in
// Prometheus text, a store outage injected through the admin route, a
// client that honours Retry-After, and the real load-test run.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bufio"
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/distributed"
	"tutorials/system-design/rate-limiting/gateway"
	"tutorials/system-design/rate-limiting/sim"
)

func call(t *testing.T, base, tenant, user string) *http.Response {
	t.Helper()
	req, _ := http.NewRequest(http.MethodGet, base+"/api/orders", nil)
	req.Header.Set("X-Tenant", tenant)
	req.Header.Set("X-User", user)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	_, _ = io.Copy(io.Discard, resp.Body)
	resp.Body.Close()
	return resp
}

// Two gateway nodes, one shared cluster: the tenant limit (burst 50) holds
// across both, which two independent in-process limiters could not do.
func TestTwoNodesShareOneTenantLimit(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	shared := distributed.NewCluster(4, clk)
	var nodes []*httptest.Server
	for i := 0; i < 2; i++ {
		cfg := gateway.DefaultConfig(clk, distributed.FailOpen, nil)
		cfg.Backend = shared
		cfg.Global = nil
		nodes = append(nodes, start(t, gateway.New(cfg)))
	}
	ok := 0
	for i := 0; i < 120; i++ {
		if call(t, nodes[i%2].URL, "acme", "u"+strconv.Itoa(i)).StatusCode == 200 {
			ok++
		}
	}
	if ok != 50 {
		t.Fatalf("%d allowed across two nodes, want the tenant burst of 50", ok)
	}
}

// Many concurrent clients on one user over real HTTP: exactly the user
// burst gets through (the store script is atomic).
func TestConcurrentClientsOneUserGetExactlyTheBurst(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	srv := start(t, gateway.New(gateway.DefaultConfig(clk, distributed.FailOpen, nil)))
	var ok atomic.Int32
	var wg sync.WaitGroup
	for i := 0; i < 40; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			req, _ := http.NewRequest(http.MethodGet, srv.URL+"/api/orders", nil)
			req.Header.Set("X-Tenant", "acme")
			req.Header.Set("X-User", "same")
			resp, err := http.DefaultClient.Do(req)
			if err != nil {
				t.Error(err)
				return
			}
			resp.Body.Close()
			if resp.StatusCode == 200 {
				ok.Add(1)
			}
		}()
	}
	wg.Wait()
	if ok.Load() != 10 {
		t.Fatalf("%d allowed, want 10", ok.Load())
	}
}

// GET /metrics answers Prometheus text whose every sample line parses.
func TestMetricsEndpointIsPrometheusText(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	srv := start(t, gateway.New(gateway.DefaultConfig(clk, distributed.FailOpen, nil)))
	for i := 0; i < 15; i++ {
		call(t, srv.URL, "acme", "u1")
	}
	resp, err := http.Get(srv.URL + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if !strings.HasPrefix(resp.Header.Get("Content-Type"), "text/plain") {
		t.Fatalf("content type %q", resp.Header.Get("Content-Type"))
	}
	samples := map[string]float64{}
	sc := bufio.NewScanner(resp.Body)
	for sc.Scan() {
		line := sc.Text()
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		i := strings.LastIndexByte(line, ' ')
		v, err := strconv.ParseFloat(line[i+1:], 64)
		if err != nil || i < 1 {
			t.Fatalf("bad sample line %q", line)
		}
		samples[line[:i]] = v
	}
	if samples[`ratelimit_requests_total{tenant="acme",decision="allowed"}`] != 10 ||
		samples[`ratelimit_requests_total{tenant="acme",decision="limited"}`] != 5 ||
		samples[`ratelimit_decision_latency_seconds_count`] != 15 {
		t.Fatalf("samples %v", samples)
	}
}

// Taking the store down through the admin route: a fail-open node keeps
// answering 200 and counts it; a fail-closed node answers 429.
func TestStoreOutageOverHTTP(t *testing.T) {
	for _, tc := range []struct {
		mode distributed.FailMode
		code int
	}{{distributed.FailOpen, 200}, {distributed.FailClosed, 429}} {
		clk := ratelimit.NewFakeClock(t0)
		srv := start(t, gateway.New(gateway.DefaultConfig(clk, tc.mode, nil)))
		resp, err := http.Post(srv.URL+"/admin/store?down=true", "text/plain", nil)
		if err != nil || resp.StatusCode != 200 {
			t.Fatalf("admin: %v %v", resp, err)
		}
		resp.Body.Close()
		if got := call(t, srv.URL, "acme", "u1").StatusCode; got != tc.code {
			t.Fatalf("%v: got %d, want %d", tc.mode, got, tc.code)
		}
		resp, _ = http.Post(srv.URL+"/admin/store?down=false", "text/plain", nil)
		resp.Body.Close()
		if got := call(t, srv.URL, "acme", "u1").StatusCode; got != 200 {
			t.Fatalf("%v after recovery: %d", tc.mode, got)
		}
	}
}

// A retrying client against a gateway: the 11th call is rejected, the
// client waits the advertised Retry-After (on the fake clock) and succeeds.
func TestRetryingClientAgainstTheGateway(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	srv := start(t, gateway.New(gateway.DefaultConfig(clk, distributed.FailOpen, nil)))
	h := http.Header{}
	h.Set("X-Tenant", "acme")
	h.Set("X-User", "u1")
	c := ratelimit.RetryingClient{HTTP: http.DefaultClient, MaxAttempts: 3, Now: clk.Now,
		Backoff: ratelimit.Backoff{Base: 50 * time.Millisecond, Cap: time.Second},
		Sleep:   func(d time.Duration) { clk.Advance(d) }}
	for i := 0; i < 10; i++ {
		c.Get(srv.URL+"/api/orders", h)
	}
	resp, attempts, err := c.Get(srv.URL+"/api/orders", h)
	if err != nil || resp.StatusCode != 200 || attempts != 2 {
		t.Fatalf("got %v after %d attempts (%v)", resp, attempts, err)
	}
}

// The real half of make load-test, smaller: correctness only, never speed.
func TestRealHTTPLoadRunCountsAddUp(t *testing.T) {
	r, err := sim.HTTPRun(8, 100)
	if err != nil {
		t.Fatal(err)
	}
	if r.OK == 0 || r.Limited == 0 {
		t.Fatalf("expected a mix of 200 and 429: %+v", r)
	}
}
