//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the rate-limiting lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
	"tutorials/system-design/rate-limiting/internal/scenarios"
)

var t0 = scenarios.Start

// TestGoldenFiles replays the shared timeline through every algorithm and
// compares with the committed JSON. If a change is intended, run
// `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// Bug: rejected requests were appended to the log too. A client retrying
// every 100 ms kept the log full forever and was never let back in.
func TestRegression_SlidingLogDoesNotRecordRejectedRequests(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	l := ratelimit.NewSlidingWindowLog(2, time.Second, clk)
	l.Allow("k")
	l.Allow("k")
	for i := 0; i < 9; i++ { // retries at 100..900 ms, all rejected
		clk.Advance(100 * time.Millisecond)
		if l.Allow("k").Allowed {
			t.Fatalf("retry %d allowed inside the window", i)
		}
	}
	clk.Advance(100 * time.Millisecond) // t = 1 s: the first two have expired
	if !l.Allow("k").Allowed {
		t.Fatal("client is locked out by its own rejected retries")
	}
}

// Bug: refill was not capped, so a key idle for a day could fire
// 86,400 x rate requests in one burst.
func TestRegression_TokenBucketIdleDoesNotEarnUnboundedBurst(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	l := ratelimit.NewTokenBucket(5, 10, clk)
	l.Allow("k")
	clk.Advance(24 * time.Hour)
	allowed := 0
	for i := 0; i < 100; i++ {
		if l.Allow("k").Allowed {
			allowed++
		}
	}
	if allowed != 5 {
		t.Fatalf("burst after idling was %d, want capacity 5", allowed)
	}
}

// Bug: when the wall clock stepped back (NTP), `last` was moved back too,
// so the same seconds were counted twice when the clock caught up and
// minted free tokens.
func TestRegression_TokenBucketClockStepBackDoesNotMintTokens(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	l := ratelimit.NewTokenBucket(5, 1, clk)
	for i := 0; i < 5; i++ {
		l.Allow("k")
	}
	clk.Advance(-5 * time.Second)
	if l.Allow("k").Allowed {
		t.Fatal("allowed after the clock went backwards")
	}
	clk.Advance(5 * time.Second) // back where we started: still no time has passed
	if l.Allow("k").Allowed {
		t.Fatal("tokens minted by a clock step")
	}
}

// Bug: Retry-After was computed with integer division and sent "0" for
// waits under a second, so clients retried immediately in a tight loop.
func TestRegression_RetryAfterHeaderNeverZero(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	h := ratelimit.Middleware(ratelimit.NewTokenBucket(1, 10, clk), nil,
		http.HandlerFunc(func(http.ResponseWriter, *http.Request) {}))
	call := func() *httptest.ResponseRecorder {
		r := httptest.NewRequest(http.MethodGet, "/", nil)
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	call()
	w := call() // 100 ms until the next token
	if w.Code != http.StatusTooManyRequests || w.Header().Get("Retry-After") != "1" {
		t.Fatalf("code %d Retry-After %q", w.Code, w.Header().Get("Retry-After"))
	}
}

// Bug: float64 token arithmetic made a request arriving exactly when its
// token was due fail by a rounding error (2.9999999999999996 < 3).
func TestRegression_NoFloatDriftAtExactBoundaries(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0)
	tb := ratelimit.NewTokenBucket(1, 10, clk)
	lb := ratelimit.NewLeakyBucket(1, 10, clk)
	for i := 0; i < 1000; i++ {
		if !tb.Allow("k").Allowed || !lb.Allow("k").Allowed {
			t.Fatalf("request %d, exactly on schedule, was rejected", i)
		}
		clk.Advance(100 * time.Millisecond)
	}
}

// Bug: with the current window full, the sliding window counter answered
// "retry when this window ends". At that moment the full window becomes the
// previous one with weight ~1, so the client that obeyed Retry-After was
// rejected again. Retry-After must cover the decay into the next window.
func TestRegression_SlidingCounterRetryAfterIsHonest(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0.Add(100 * time.Millisecond))
	l := ratelimit.NewSlidingWindowCounter(3, time.Second, clk)
	for i := 0; i < 3; i++ {
		l.Allow("k")
	}
	d := l.Allow("k")
	clk.Advance(d.RetryAfter)
	if !l.Allow("k").Allowed {
		t.Fatalf("rejected again after waiting the advertised %v", d.RetryAfter)
	}
}

// Bug: the fixed window and the sliding counter started a fresh window
// whenever the window differed from the stored one, also when the clock had
// stepped back over the edge. Every step then handed out a full limit: 5 at
// first, 5 after the step back, 5 more when the clock was back.
func TestRegression_WindowsDoNotMintWhenTheClockStepsBack(t *testing.T) {
	clk := ratelimit.NewFakeClock(t0.Add(100 * time.Millisecond))
	for name, l := range map[string]ratelimit.Limiter{
		"fixed window":    ratelimit.NewFixedWindow(5, time.Second, clk),
		"sliding counter": ratelimit.NewSlidingWindowCounter(5, time.Second, clk),
		"sliding log":     ratelimit.NewSlidingWindowLog(5, time.Second, clk),
	} {
		allowed := 0
		for _, step := range []time.Duration{0, -200 * time.Millisecond, 200 * time.Millisecond} {
			clk.Advance(step)
			for i := 0; i < 10; i++ {
				if l.Allow("k").Allowed {
					allowed++
				}
			}
		}
		if allowed != 5 {
			t.Errorf("%s allowed %d while no time passed, want 5", name, allowed)
		}
		// And the advertised wait counts from the clock as it stands now.
		clk.Advance(-200 * time.Millisecond)
		d := l.Allow("k")
		clk.Advance(d.RetryAfter)
		if d.Allowed || !l.Allow("k").Allowed {
			t.Errorf("%s: refused again after waiting the advertised %v", name, d.RetryAfter)
		}
		clk.Advance(200*time.Millisecond - d.RetryAfter)
	}
}
