//go:build integration

// Package integration runs the rate-limit middleware over real localhost
// HTTP (httptest.Server) with every algorithm, per-client keys, concurrent
// clients and two limiters stacked. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"io"
	"net/http"
	"net/http/httptest"
	"strconv"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func hello(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "hello") }

func start(t *testing.T, h http.Handler) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	return srv
}

func get(t *testing.T, url, apiKey string) *http.Response {
	t.Helper()
	req, _ := http.NewRequest(http.MethodGet, url, nil)
	if apiKey != "" {
		req.Header.Set("X-API-Key", apiKey)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	_, _ = io.Copy(io.Discard, resp.Body)
	resp.Body.Close()
	return resp
}

func allLimiters(clk ratelimit.Clock) map[string]ratelimit.Limiter {
	return map[string]ratelimit.Limiter{
		"fixed-window":           ratelimit.NewFixedWindow(3, time.Second, clk),
		"sliding-window-log":     ratelimit.NewSlidingWindowLog(3, time.Second, clk),
		"sliding-window-counter": ratelimit.NewSlidingWindowCounter(3, time.Second, clk),
		"token-bucket":           ratelimit.NewTokenBucket(3, 3, clk),
		"leaky-bucket":           ratelimit.NewLeakyBucket(3, 3, clk),
		"gcra":                   ratelimit.NewGCRA(3, 3, clk),
	}
}

// Every algorithm, behind the same middleware on a real server: 3 requests
// pass, the 4th gets 429 with a Retry-After, and after waiting that long
// the client gets through again.
func TestEveryAlgorithmOverHTTP(t *testing.T) {
	for name := range allLimiters(nil) {
		t.Run(name, func(t *testing.T) {
			clk := ratelimit.NewFakeClock(t0.Add(100 * time.Millisecond))
			srv := start(t, ratelimit.Middleware(allLimiters(clk)[name], nil, http.HandlerFunc(hello)))
			for i := 0; i < 3; i++ {
				if resp := get(t, srv.URL, ""); resp.StatusCode != 200 {
					t.Fatalf("request %d: %d", i, resp.StatusCode)
				}
			}
			resp := get(t, srv.URL, "")
			if resp.StatusCode != http.StatusTooManyRequests {
				t.Fatalf("4th request: %d", resp.StatusCode)
			}
			secs, err := strconv.Atoi(resp.Header.Get("Retry-After"))
			if err != nil || secs < 1 {
				t.Fatalf("bad Retry-After %q", resp.Header.Get("Retry-After"))
			}
			clk.Advance(time.Duration(secs) * time.Second) // a well-behaved client waits
			if resp := get(t, srv.URL, ""); resp.StatusCode != 200 {
				t.Fatalf("after Retry-After: %d", resp.StatusCode)
			}
		})
	}
}

// Per-client keys: one noisy API key is throttled without affecting another.
func TestPerClientKeysOverHTTP(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	srv := start(t, ratelimit.Middleware(ratelimit.NewTokenBucket(2, 1, clk), ratelimit.ByHeader("X-API-Key"), http.HandlerFunc(hello)))
	codes := func(key string, n int) (ok, limited int) {
		for i := 0; i < n; i++ {
			if get(t, srv.URL, key).StatusCode == 200 {
				ok++
			} else {
				limited++
			}
		}
		return
	}
	if ok, limited := codes("noisy", 10); ok != 2 || limited != 8 {
		t.Fatalf("noisy: %d ok, %d limited", ok, limited)
	}
	if ok, _ := codes("quiet", 2); ok != 2 {
		t.Fatalf("quiet client was throttled by the noisy one")
	}
}

// Many goroutines racing on one key: exactly `limit` succeed. This catches
// a check-then-increment race in any limiter.
func TestConcurrentClientsGetExactlyTheLimit(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	for name, l := range map[string]ratelimit.Limiter{
		"fixed-window":       ratelimit.NewFixedWindow(10, time.Minute, clk),
		"sliding-window-log": ratelimit.NewSlidingWindowLog(10, time.Minute, clk),
		"token-bucket":       ratelimit.NewTokenBucket(10, 0.01, clk),
	} {
		t.Run(name, func(t *testing.T) {
			srv := start(t, ratelimit.Middleware(l, nil, http.HandlerFunc(hello)))
			var ok atomic.Int32
			var wg sync.WaitGroup
			for i := 0; i < 50; i++ {
				wg.Add(1)
				go func() {
					defer wg.Done()
					resp, err := http.Get(srv.URL)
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
				t.Fatalf("%d requests succeeded, want 10", ok.Load())
			}
		})
	}
}

// Two limiters stacked, the usual production setup: a generous per-client
// token bucket inside a global fixed window that protects the backend.
func TestPerClientAndGlobalLimitsTogether(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	perClient := ratelimit.Middleware(ratelimit.NewTokenBucket(3, 1, clk), ratelimit.ByHeader("X-API-Key"), http.HandlerFunc(hello))
	global := ratelimit.Middleware(ratelimit.NewFixedWindow(5, time.Minute, clk),
		func(*http.Request) string { return "global" }, perClient)
	srv := start(t, global)

	results := map[string]int{}
	for _, key := range []string{"a", "a", "a", "a", "b", "b", "c"} {
		results[key+strconv.Itoa(get(t, srv.URL, key).StatusCode)]++
	}
	// The global window admits the first 5 requests (a,a,a,a,b). a's 4th
	// is then refused by its own per-client bucket (burst 3). b's 2nd and
	// c's 1st are refused by the global window although both clients are
	// well under their per-client limit: the global cap protects the backend.
	want := map[string]int{"a200": 3, "a429": 1, "b200": 1, "b429": 1, "c429": 1}
	for k, v := range want {
		if results[k] != v {
			t.Fatalf("results %v want %v", results, want)
		}
	}
}
