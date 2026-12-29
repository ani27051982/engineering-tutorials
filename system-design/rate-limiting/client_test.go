// Unit tests for client.go (back-off and header parsing) in the
// rate-limiting package.
//
// Author: Animesh Kumar Dubey

package ratelimit

import (
	"math/rand"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestBackoffWithoutJitterIsTheRetryAfterFloor(t *testing.T) {
	b := Backoff{Base: 100 * time.Millisecond, Cap: time.Second, NoJitter: true}
	if got := b.Wait(3, 2*time.Second); got != 2*time.Second {
		t.Fatalf("Wait = %v, want the 2s floor", got)
	}
}

func TestBackoffJitterGrowsAndIsCapped(t *testing.T) {
	b := Backoff{Base: 100 * time.Millisecond, Cap: 800 * time.Millisecond, Rand: rand.New(rand.NewSource(1))}
	for attempt, span := range map[int]time.Duration{1: 100 * time.Millisecond, 2: 200 * time.Millisecond,
		3: 400 * time.Millisecond, 4: 800 * time.Millisecond, 10: 800 * time.Millisecond} {
		for i := 0; i < 200; i++ {
			w := b.Wait(attempt, time.Second)
			if w < time.Second || w >= time.Second+span {
				t.Fatalf("attempt %d: wait %v outside [1s, 1s+%v)", attempt, w, span)
			}
		}
	}
}

func TestParseRetryAfter(t *testing.T) {
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	h := http.Header{}
	h.Set("Retry-After", "3")
	if got := ParseRetryAfter(h, now); got != 3*time.Second {
		t.Fatalf("seconds: %v", got)
	}
	h.Set("Retry-After", now.Add(90*time.Second).Format(http.TimeFormat))
	if got := ParseRetryAfter(h, now); got != 90*time.Second {
		t.Fatalf("HTTP date: %v", got)
	}
	h.Set("Retry-After", "soon")
	if got := ParseRetryAfter(h, now); got != 0 {
		t.Fatalf("garbage: %v", got)
	}
}

func TestProactiveWaitOnlyWhenNothingRemains(t *testing.T) {
	h := http.Header{}
	h.Set("RateLimit-Remaining", "2")
	h.Set("RateLimit-Reset", "4")
	if ProactiveWait(h) != 0 {
		t.Fatal("waited with quota left")
	}
	h.Set("RateLimit-Remaining", "0")
	if ProactiveWait(h) != 4*time.Second {
		t.Fatal("did not wait for the reset")
	}
}

// The retrying client honours Retry-After: the fake clock moves by the
// advertised wait instead of anybody sleeping, and the retry succeeds.
func TestRetryingClientHonoursRetryAfter(t *testing.T) {
	clk := NewFakeClock(t0)
	srv := httptest.NewServer(Middleware(NewTokenBucket(1, 0.5, clk), nil,
		http.HandlerFunc(func(http.ResponseWriter, *http.Request) {})))
	defer srv.Close()
	var slept []time.Duration
	c := RetryingClient{HTTP: srv.Client(), Backoff: Backoff{NoJitter: true}, MaxAttempts: 3,
		Sleep: func(d time.Duration) { slept = append(slept, d); clk.Advance(d) }, Now: clk.Now}
	if resp, n, err := c.Get(srv.URL, nil); err != nil || resp.StatusCode != 200 || n != 1 {
		t.Fatalf("first call: %v %d %v", resp, n, err)
	}
	resp, n, err := c.Get(srv.URL, nil)
	if err != nil || resp.StatusCode != 200 || n != 2 {
		t.Fatalf("second call: %v attempts %d %v", resp, n, err)
	}
	if len(slept) != 1 || slept[0] != 2*time.Second {
		t.Fatalf("slept %v, want one 2s wait (the Retry-After)", slept)
	}
}

// Seconds that do not fit in a time.Duration used to turn into a negative
// wait: an immediate retry. Now a server can order at most one day.
func TestHugeHeaderSecondsAreCappedNotOverflowed(t *testing.T) {
	now := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	for _, v := range []string{"86401", "9223372036", "9223372037", "18446744075", "99999999999999999999999",
		now.AddDate(10, 0, 0).Format(http.TimeFormat)} {
		h := http.Header{}
		h.Set("Retry-After", v)
		if got := ParseRetryAfter(h, now); got != 24*time.Hour {
			t.Errorf("Retry-After %s: wait %v, want 24h", v, got)
		}
	}
	h := http.Header{}
	h.Set("RateLimit-Remaining", "0")
	h.Set("RateLimit-Reset", "9223372037")
	if got := ProactiveWait(h); got != 24*time.Hour {
		t.Errorf("RateLimit-Reset: wait %v, want 24h", got)
	}
	h.Set("RateLimit-Reset", "-5")
	if got := ProactiveWait(h); got != 0 {
		t.Errorf("negative RateLimit-Reset: wait %v", got)
	}
}

// Leaving Rand out must give jitter, and be safe in a client that many
// goroutines share (the race detector checks the second half).
func TestBackoffWithoutRandStillJittersAndMayBeShared(t *testing.T) {
	b := Backoff{Base: time.Second, Cap: 10 * time.Second}
	var wg sync.WaitGroup
	var different atomic.Int32
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for i := 0; i < 100; i++ {
				if b.Wait(3, 0) != b.Wait(3, 0) {
					different.Add(1)
				}
			}
		}()
	}
	wg.Wait()
	if different.Load() == 0 {
		t.Fatal("no jitter: every wait was the same")
	}
}
