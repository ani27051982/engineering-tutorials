// Unit tests for middleware.go in the rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

var ok = http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { _, _ = w.Write([]byte("ok")) })

func serve(h http.Handler, remote string, header map[string]string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(http.MethodGet, "/", nil)
	r.RemoteAddr = remote
	for k, v := range header {
		r.Header.Set(k, v)
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	return w
}

func TestMiddlewareReturns429WithRetryAfter(t *testing.T) {
	clk := NewFakeClock(t0)
	h := Middleware(NewFixedWindow(2, time.Minute, clk), nil, ok)
	for i := 0; i < 2; i++ {
		if w := serve(h, "1.2.3.4:1000", nil); w.Code != 200 {
			t.Fatalf("request %d: %d", i, w.Code)
		}
	}
	clk.Advance(30*time.Second + 200*time.Millisecond)
	w := serve(h, "1.2.3.4:2000", nil) // different port, same client
	if w.Code != http.StatusTooManyRequests {
		t.Fatalf("got %d", w.Code)
	}
	if got := w.Header().Get("Retry-After"); got != "30" {
		t.Fatalf("Retry-After = %q, want 30 (29.8s rounded up)", got)
	}
	if w.Header().Get("X-RateLimit-Limit") != "2" || w.Header().Get("X-RateLimit-Remaining") != "0" {
		t.Fatalf("headers %v", w.Header())
	}
}

func TestMiddlewareByHeaderSeparatesClients(t *testing.T) {
	h := Middleware(NewTokenBucket(1, 0.001, NewFakeClock(t0)), ByHeader("X-API-Key"), ok)
	if serve(h, "9.9.9.9:1", map[string]string{"X-API-Key": "alpha"}).Code != 200 {
		t.Fatal("alpha first request rejected")
	}
	if serve(h, "9.9.9.9:1", map[string]string{"X-API-Key": "alpha"}).Code != 429 {
		t.Fatal("alpha second request allowed")
	}
	if serve(h, "9.9.9.9:1", map[string]string{"X-API-Key": "beta"}).Code != 200 {
		t.Fatal("beta shares alpha's bucket")
	}
	if serve(h, "9.9.9.9:1", nil).Code != 200 {
		t.Fatal("anonymous request should get its own IP bucket")
	}
}

func TestRetryAfterSeconds(t *testing.T) {
	cases := map[time.Duration]int{0: 1, time.Millisecond: 1, time.Second: 1, 1001 * time.Millisecond: 2, 59 * time.Second: 59}
	for in, want := range cases {
		if got := RetryAfterSeconds(in); got != want {
			t.Fatalf("RetryAfterSeconds(%v) = %d, want %d", in, got, want)
		}
	}
}

func TestByIPWithoutPort(t *testing.T) {
	r := httptest.NewRequest(http.MethodGet, "/", nil)
	r.RemoteAddr = "pipe"
	if ByIP(r) != "pipe" {
		t.Fatal("fallback failed")
	}
}

func TestMiddlewareSendsIETFRateLimitHeaders(t *testing.T) {
	clk := NewFakeClock(t0)
	h := Middleware(NewTokenBucket(3, 1, clk), nil, ok)
	w := serve(h, "1.2.3.4:1", nil)
	for k, want := range map[string]string{"RateLimit-Limit": "3", "RateLimit-Remaining": "2", "RateLimit-Reset": "1"} {
		if got := w.Header().Get(k); got != want {
			t.Fatalf("%s = %q, want %q", k, got, want)
		}
	}
	if w.Header().Get("Retry-After") != "" {
		t.Fatal("Retry-After on an allowed response")
	}
}
