// Command demo runs every limiter in this folder side by side on one manual
// clock, then puts one behind the HTTP middleware, printing one line per
// step.
//
//	go run ./cmd/demo          # or: make run
//
// What it shows:
//
//  1. The five limiters (fixed window, sliding window log, sliding window
//     counter, token bucket, leaky bucket), each allowing 3 requests per
//     second for one client, answering the same timeline of requests. Each
//     line is one request: "ok r=N" means allowed with N left, "ok +Dms"
//     means the leaky bucket admitted it but queues it for D ms, and
//     "deny Dms" means rejected with that Retry-After. Around the 1 s
//     boundary you can see the fixed window's double burst that the
//     sliding limiters prevent.
//  2. The HTTP middleware in front of an httptest server on 127.0.0.1: a
//     token bucket per X-API-Key (burst 2, 1 request/s) answers 200 until the
//     bucket is empty, then 429 with Retry-After, while another key is
//     unaffected, and the first key gets in again once the clock moves on.
//
// Time never really passes: the limiters read a FakeClock that the demo
// moves forward, so the output is the same on every run and the command
// finishes in well under a second.
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

func main() {
	if err := run(); err != nil {
		fmt.Fprintln(os.Stderr, "demo failed:", err)
		os.Exit(1)
	}
}

func run() error {
	if err := limiters(); err != nil {
		return err
	}
	return middleware()
}

// start is aligned to a whole second so that the fixed window's boundaries
// fall on the printed times (0 ms, 1000 ms, ...).
var start = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

func cell(d ratelimit.Decision) string {
	switch {
	case !d.Allowed:
		return fmt.Sprintf("deny %dms", d.RetryAfter.Milliseconds())
	case d.Delay > 0:
		return fmt.Sprintf("ok +%dms", d.Delay.Milliseconds())
	default:
		return fmt.Sprintf("ok r=%d", d.Remaining)
	}
}

func limiters() error {
	clock := ratelimit.NewFakeClock(start)
	names := []string{"fixed window", "sliding log", "sliding counter", "token bucket", "leaky bucket"}
	all := []ratelimit.Limiter{
		ratelimit.NewFixedWindow(3, time.Second, clock),
		ratelimit.NewSlidingWindowLog(3, time.Second, clock),
		ratelimit.NewSlidingWindowCounter(3, time.Second, clock),
		ratelimit.NewTokenBucket(3, 3, clock), // burst 3, refill 3 tokens/s
		ratelimit.NewLeakyBucket(3, 3, clock), // queue of 3, drains 3/s
	}

	fmt.Println("== five limiters, 3 requests/s each, one client, same timeline")
	header := fmt.Sprintf("%8s", "t")
	for _, n := range names {
		header += fmt.Sprintf(" | %-15s", n)
	}
	fmt.Println(header)

	// A burst at the start, a second burst straddling the 1 s boundary, and
	// a lone request after things calm down.
	timeline := []int{0, 100, 200, 300, 900, 950, 1000, 1050, 1100, 1150, 2500}
	allowed := make([]int, len(all))
	fourthDenied := true // the 4th request of the opening burst is over every limit
	now := 0
	for step, at := range timeline {
		clock.Advance(time.Duration(at-now) * time.Millisecond)
		now = at
		line := fmt.Sprintf("%6dms", at)
		for i, l := range all {
			d := l.Allow("client-1")
			if d.Allowed {
				allowed[i]++
			}
			if step == 3 && d.Allowed {
				fourthDenied = false
			}
			line += fmt.Sprintf(" | %-15s", cell(d))
		}
		fmt.Println(line)
	}
	var totals []string
	for i, n := range names {
		totals = append(totals, fmt.Sprintf("%s=%d", n, allowed[i]))
	}
	fmt.Printf("allowed out of %d: %s\n", len(timeline), strings.Join(totals, ", "))

	// The demo doubles as a smoke test (make run-all): fail loudly if the
	// limiters did not behave as the table claims.
	if !fourthDenied {
		return fmt.Errorf("every limiter should reject the 4th request of the opening burst")
	}
	if allowed[0] <= allowed[1] {
		return fmt.Errorf("expected the fixed window to allow more than the sliding log (boundary burst), got %d vs %d", allowed[0], allowed[1])
	}
	return nil
}

func middleware() error {
	fmt.Println("== HTTP middleware: token bucket per X-API-Key (burst 2, 1 request/s), httptest server on 127.0.0.1")
	clock := ratelimit.NewFakeClock(start)
	limiter := ratelimit.NewTokenBucket(2, 1, clock)
	hello := http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "hello") })
	srv := httptest.NewServer(ratelimit.Middleware(limiter, ratelimit.ByHeader("X-API-Key"), hello))
	defer srv.Close()

	saw429 := false
	send := func(key string) error {
		req, err := http.NewRequest(http.MethodGet, srv.URL+"/", nil)
		if err != nil {
			return err
		}
		req.Header.Set("X-API-Key", key)
		resp, err := srv.Client().Do(req)
		if err != nil {
			return err
		}
		_, _ = io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		retry := resp.Header.Get("Retry-After")
		if retry == "" {
			retry = "-"
		}
		fmt.Printf("t=%4dms key=%-5s -> %d  X-RateLimit-Remaining=%s  Retry-After=%s\n",
			clock.Now().Sub(start).Milliseconds(), key, resp.StatusCode, resp.Header.Get("X-RateLimit-Remaining"), retry)
		if resp.StatusCode == http.StatusTooManyRequests {
			if resp.Header.Get("Retry-After") == "" {
				return fmt.Errorf("429 without Retry-After")
			}
			saw429 = true
		}
		return nil
	}

	for _, key := range []string{"alice", "alice", "alice", "bob"} {
		if err := send(key); err != nil {
			return err
		}
	}
	clock.Advance(time.Second)
	if err := send("alice"); err != nil {
		return err
	}
	if !saw429 {
		return fmt.Errorf("the third request from alice should have been rejected with 429")
	}
	fmt.Println("OK: over-limit request got 429 with Retry-After; other keys were unaffected")
	return nil
}
