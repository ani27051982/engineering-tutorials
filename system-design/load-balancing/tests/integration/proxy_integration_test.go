//go:build integration

// Package integration runs the reverse proxy over real localhost HTTP with
// httptest backends, combining each strategy with passive health checks.
// Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"io"
	"net/http"
	"net/http/httptest"
	"sync"
	"testing"
	"time"

	lb "tutorials/system-design/load-balancing"
)

// cluster is a set of httptest backends that answer with their own name.
type cluster struct {
	servers  map[string]*httptest.Server
	backends []*lb.Backend
}

func newCluster(t *testing.T, weights map[string]int, handler func(name string) http.HandlerFunc) *cluster {
	t.Helper()
	c := &cluster{servers: map[string]*httptest.Server{}}
	for _, name := range []string{"a", "b", "c"} {
		w, ok := weights[name]
		if !ok {
			continue
		}
		h := handler
		if h == nil {
			h = nameHandler
		}
		srv := httptest.NewServer(h(name))
		t.Cleanup(srv.Close)
		b, err := lb.NewHTTPBackend(name, w, srv.URL)
		if err != nil {
			t.Fatal(err)
		}
		c.servers[name] = srv
		c.backends = append(c.backends, b)
	}
	return c
}

func nameHandler(name string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		// Echo what the proxy added so the test can check it end to end.
		w.Header().Set("X-Seen-Forwarded-For", r.Header.Get("X-Forwarded-For"))
		_, _ = io.WriteString(w, name)
	}
}

func front(t *testing.T, cfg lb.ProxyConfig) *httptest.Server {
	t.Helper()
	p, err := lb.NewProxy(cfg)
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(p)
	t.Cleanup(srv.Close)
	return srv
}

func get(t *testing.T, url string) (int, string) {
	t.Helper()
	resp, err := http.Get(url)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	body, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(body)
}

// Every strategy can be plugged into the same proxy and serves real traffic.
func TestEveryStrategyServesThroughTheProxy(t *testing.T) {
	c := newCluster(t, map[string]int{"a": 1, "b": 1, "c": 1}, nil)
	strategies := []lb.Strategy{
		lb.NewRoundRobin(c.backends...),
		lb.NewSmoothWeightedRoundRobin(c.backends...),
		lb.NewLeastConnections(c.backends...),
		lb.NewIPHash(c.backends...),
		lb.NewPowerOfTwoChoices(nil, c.backends...),
	}
	for _, s := range strategies {
		t.Run(s.Name(), func(t *testing.T) {
			srv := front(t, lb.ProxyConfig{Strategy: s, Backends: c.backends})
			for i := 0; i < 6; i++ {
				code, body := get(t, srv.URL+"/x")
				if code != 200 || (body != "a" && body != "b" && body != "c") {
					t.Fatalf("got %d %q", code, body)
				}
			}
		})
	}
}

func TestRoundRobinOverHTTP(t *testing.T) {
	c := newCluster(t, map[string]int{"a": 1, "b": 1, "c": 1}, nil)
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(c.backends...), Backends: c.backends})
	var got string
	for i := 0; i < 6; i++ {
		_, body := get(t, srv.URL)
		got += body
	}
	if got != "abcabc" {
		t.Fatalf("got %q", got)
	}
}

func TestWeightedDistributionOverHTTP(t *testing.T) {
	c := newCluster(t, map[string]int{"a": 3, "b": 1}, nil)
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewSmoothWeightedRoundRobin(c.backends...), Backends: c.backends})
	counts := map[string]int{}
	for i := 0; i < 40; i++ {
		_, body := get(t, srv.URL)
		counts[body]++
	}
	if counts["a"] != 30 || counts["b"] != 10 {
		t.Fatalf("counts %v", counts)
	}
}

func TestIPHashIsStickyOverHTTPAndSetsForwardedFor(t *testing.T) {
	c := newCluster(t, map[string]int{"a": 1, "b": 1, "c": 1}, nil)
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewIPHash(c.backends...), Backends: c.backends})
	first := ""
	for i := 0; i < 10; i++ {
		resp, err := http.Get(srv.URL)
		if err != nil {
			t.Fatal(err)
		}
		body, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		if resp.Header.Get("X-Seen-Forwarded-For") != "127.0.0.1" {
			t.Fatalf("X-Forwarded-For not set: %q", resp.Header.Get("X-Seen-Forwarded-For"))
		}
		if first == "" {
			first = string(body)
		} else if string(body) != first {
			t.Fatalf("127.0.0.1 moved from %s to %s", first, body)
		}
	}
}

// A backend that dies is ejected by passive health checks after MaxFails
// failed requests; from then on users only see 200s.
func TestPassiveHealthEjectsADeadBackendOverHTTP(t *testing.T) {
	c := newCluster(t, map[string]int{"a": 1, "b": 1, "c": 1}, nil)
	c.servers["b"].Close() // b now refuses connections
	now := time.Unix(0, 0)
	health := lb.NewPassiveHealth(2, time.Minute, func() time.Time { return now })
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(c.backends...), Backends: c.backends, Health: health})

	failures := 0
	for i := 0; i < 12; i++ {
		code, _ := get(t, srv.URL)
		if code == http.StatusBadGateway {
			failures++
		}
	}
	if failures != 2 {
		t.Fatalf("users saw %d failures, want exactly MaxFails=2", failures)
	}
	for i := 0; i < 6; i++ {
		if code, body := get(t, srv.URL); code != 200 || body == "b" {
			t.Fatalf("after ejection: %d %q", code, body)
		}
	}
}

// A 5xx-returning backend is ejected too, and comes back after the cooldown
// once it is healthy again.
func TestUnhealthyBackendRecoversAfterCooldown(t *testing.T) {
	var mu sync.Mutex
	broken := true
	c := newCluster(t, map[string]int{"a": 1, "b": 1}, func(name string) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			mu.Lock()
			fail := name == "b" && broken
			mu.Unlock()
			if fail {
				http.Error(w, "boom", http.StatusInternalServerError)
				return
			}
			_, _ = io.WriteString(w, name)
		}
	})
	var clockMu sync.Mutex
	now := time.Unix(0, 0)
	clock := func() time.Time { clockMu.Lock(); defer clockMu.Unlock(); return now }
	srv := front(t, lb.ProxyConfig{
		Strategy: lb.NewRoundRobin(c.backends...), Backends: c.backends,
		Health: lb.NewPassiveHealth(1, 30*time.Second, clock),
	})
	get(t, srv.URL) // a
	if code, _ := get(t, srv.URL); code != 500 {
		t.Fatalf("expected b's 500 to pass through, got %d", code)
	}
	for i := 0; i < 4; i++ {
		if _, body := get(t, srv.URL); body != "a" {
			t.Fatalf("b should be ejected, got %q", body)
		}
	}
	mu.Lock()
	broken = false
	mu.Unlock()
	clockMu.Lock()
	now = now.Add(31 * time.Second)
	clockMu.Unlock()
	seen := map[string]bool{}
	for i := 0; i < 4; i++ {
		_, body := get(t, srv.URL)
		seen[body] = true
	}
	if !seen["b"] {
		t.Fatal("b did not come back after the cooldown")
	}
}

// Least connections steers new requests away from a backend that is stuck
// on slow work.
func TestLeastConnectionsAvoidsSlowBackendOverHTTP(t *testing.T) {
	release := make(chan struct{})
	started := make(chan struct{}, 1)
	c := newCluster(t, map[string]int{"a": 1, "b": 1}, func(name string) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			if name == "a" && r.URL.Path == "/slow" {
				started <- struct{}{}
				<-release
			}
			_, _ = io.WriteString(w, name)
		}
	})
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewLeastConnections(c.backends...), Backends: c.backends})

	done := make(chan string)
	go func() {
		_, body := get(t, srv.URL+"/slow")
		done <- body
	}()
	<-started // a is now holding one active request
	for i := 0; i < 5; i++ {
		if _, body := get(t, srv.URL+"/fast"); body != "b" {
			t.Fatalf("request %d went to the busy backend %q", i, body)
		}
	}
	close(release)
	if body := <-done; body != "a" {
		t.Fatalf("slow request served by %q", body)
	}
}

func TestAllBackendsDownGives503(t *testing.T) {
	c := newCluster(t, map[string]int{"a": 1}, nil)
	c.servers["a"].Close()
	health := lb.NewPassiveHealth(1, time.Hour, nil)
	srv := front(t, lb.ProxyConfig{Strategy: lb.NewRoundRobin(c.backends...), Backends: c.backends, Health: health})
	if code, _ := get(t, srv.URL); code != http.StatusBadGateway {
		t.Fatalf("first request: %d", code)
	}
	if code, _ := get(t, srv.URL); code != http.StatusServiceUnavailable {
		t.Fatalf("second request: %d", code)
	}
}
