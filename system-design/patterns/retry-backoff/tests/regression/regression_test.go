//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the retry lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"encoding/json"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"sync"
	"syscall"
	"testing"
	"time"

	retry "tutorials/system-design/patterns/retry-backoff"
	"tutorials/system-design/patterns/retry-backoff/internal/scenarios"
	"tutorials/system-design/patterns/retry-backoff/internal/sim"
)

var t0 = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// TestGoldenFiles re-runs every scenario and compares with the committed
// JSON. A failure means behaviour changed; if that was intended, run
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

// Bug: Base << (n-1) overflowed int64 after about 37 retries of 100 ms and
// produced a negative delay, which a timer treats as zero: a client stuck
// in a long outage suddenly retried in a tight loop.
func TestRegression_ExponentialBackoffOverflowedToANegativeDelay(t *testing.T) {
	for n := 1; n <= 300; n++ {
		if d := (retry.Exponential{Base: 100 * time.Millisecond}).Delay(n, 0, nil); d <= 0 {
			t.Fatalf("retry %d: delay %v", n, d)
		}
		if d := (retry.FullJitter{Base: 100 * time.Millisecond, Cap: time.Minute}).Delay(n, 0, retry.NewRand(1)); d < 0 || d > time.Minute {
			t.Fatalf("retry %d: full jitter %v", n, d)
		}
	}
}

// Bug: the client replaced its backoff with Retry-After even when the
// server's value was shorter, so "Retry-After: 0" from an overloaded proxy
// turned exponential backoff into immediate retries.
func TestRegression_ShortRetryAfterShortenedTheBackoff(t *testing.T) {
	p := &retry.Policy{MaxAttempts: 5, Backoff: retry.Fixed{D: 800 * time.Millisecond}}
	v := retry.Classify(true, retry.Attempt{Status: 503, Header: http.Header{"Retry-After": {"0"}}}, t0)
	if d := p.Next(1, v, 0, t0, time.Time{}); d.Delay != 800*time.Millisecond {
		t.Fatalf("delay %v", d.Delay)
	}
}

// Bug: an HTTP-date Retry-After in the past (clock skew) gave a negative
// wait.
func TestRegression_RetryAfterDateInThePastGaveANegativeDelay(t *testing.T) {
	h := http.Header{"Retry-After": {t0.Add(-time.Hour).Format(http.TimeFormat)}}
	if d, ok := retry.RetryAfter(h, t0); !ok || d != 0 {
		t.Fatalf("got %v %v", d, ok)
	}
}

// Bug: every error was treated as retryable, so a POST whose connection
// was reset after the server had read it was sent again and the customer
// was charged twice.
func TestRegression_PostRetriedAfterConnectionResetCreatedADuplicateOrder(t *testing.T) {
	reset := &net.OpError{Op: "read", Net: "tcp", Err: os.NewSyscallError("read", syscall.ECONNRESET)}
	if v := retry.Classify(retry.Idempotent("POST", ""), retry.Attempt{Err: reset}, t0); v.Retry {
		t.Fatalf("a reset POST must not be retried: %+v", v)
	}
	srv := retry.NewServer(retry.ServerConfig{})
	ts := httptest.NewServer(srv.Handler())
	defer ts.Close()
	srv.Inject(retry.Fault{Mode: "after-commit", Count: 1})
	c := &retry.Client{HTTP: &http.Client{Transport: &http.Transport{DisableKeepAlives: true}}, Policy: &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep}}
	c.Do(context.Background(), nil, "POST", ts.URL+"/orders", []byte("{}"), http.Header{})
	if srv.Orders() != 1 {
		t.Fatalf("%d orders", srv.Orders())
	}
}

// Bug: the client slept and then checked the deadline, so the last retry
// started after the caller had already given up: pure wasted load.
func TestRegression_RetrySleptPastTheDeadline(t *testing.T) {
	p := &retry.Policy{MaxAttempts: 10, Backoff: retry.Fixed{D: time.Second}}
	if d := p.Next(1, retry.Verdict{Retry: true, Reason: "status_503"}, 0, t0, t0.Add(500*time.Millisecond)); d.Retry {
		t.Fatalf("retry scheduled after the deadline: %+v", d)
	}
}

// Bug: the per-try timeout was applied as is, so the last attempt could
// run past the caller's deadline.
func TestRegression_PerTryTimeoutLongerThanWhatWasLeftOfTheDeadline(t *testing.T) {
	p := &retry.Policy{PerTryTimeout: time.Second}
	if got := p.TryTimeout(t0, t0.Add(200*time.Millisecond)); got != 200*time.Millisecond {
		t.Fatal(got)
	}
}

// Bug: the budget kept a float balance; ten deposits of 0.1 summed to
// 0.9999999 and the tenth request's retry was denied.
func TestRegression_BudgetFloatDriftDeniedTheRetryEarned(t *testing.T) {
	b := retry.NewBudget(0.1, 10, 0)
	for i := 0; i < 10; i++ {
		b.Deposit()
	}
	if !b.TryWithdraw(t0) {
		t.Fatal("ten requests at 10% earn exactly one retry")
	}
}

// Bug: decorrelated jitter drew from [base, 3 * prev] without applying the
// cap, so delays grew without bound.
func TestRegression_DecorrelatedJitterGrewPastTheCap(t *testing.T) {
	b := retry.DecorrelatedJitter{Base: 100 * time.Millisecond, Cap: time.Second}
	rng := retry.NewRand(2)
	prev := time.Duration(0)
	for n := 1; n < 200; n++ {
		prev = b.Delay(n, prev, rng)
		if prev > time.Second {
			t.Fatalf("retry %d: %v", n, prev)
		}
	}
}

// Bug: each attempt got a fresh request id, so the logs of one call were
// scattered over several ids; and the body reader was consumed by the
// first attempt, so the retry sent an empty body.
func TestRegression_RetryChangedTheRequestIDAndLostTheBody(t *testing.T) {
	var mu sync.Mutex
	var ids, bodies []string
	n := 0
	ts := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		b, _ := io.ReadAll(r.Body)
		mu.Lock()
		ids, bodies = append(ids, r.Header.Get(retry.RequestIDHeader)), append(bodies, string(b))
		n++
		first := n == 1
		mu.Unlock()
		if first {
			w.WriteHeader(503)
		}
	}))
	defer ts.Close()
	c := &retry.Client{Policy: &retry.Policy{MaxAttempts: 2, Sleep: retry.NoSleep}}
	c.Do(context.Background(), nil, "PUT", ts.URL, []byte("v=1"), http.Header{})
	if len(ids) != 2 || ids[0] != ids[1] || bodies[1] != "v=1" {
		t.Fatalf("ids %v bodies %q", ids, bodies)
	}
}

// Bug: every layer retried on its own, so one user request reached a
// failing database 27 times; push-back from the layer that gave up fixes it.
func TestRegression_EveryLayerRetriedTurningOneRequestInto27(t *testing.T) {
	calls := 0
	down := func() retry.Attempt { calls++; return retry.Attempt{Status: 503} }
	layers := make([]retry.Layer, 3)
	for i := range layers {
		layers[i] = retry.Layer{Policy: &retry.Policy{MaxAttempts: 3, Sleep: retry.NoSleep}, Pushback: true}
	}
	retry.CallChain(context.Background(), layers, down)
	if calls != 3 {
		t.Fatalf("%d calls reached the bottom", calls)
	}
}

// Bug: plain exponential backoff without jitter; 1,000 clients that failed
// together retried together, every wave overloaded the server again, and
// 820 of them gave up although the server could serve them all in 0.5 s.
func TestRegression_RetriesWithoutJitterStayedSynchronised(t *testing.T) {
	rs := sim.RunHerds(sim.HerdConfigs())
	if rs[0].GaveUp == 0 {
		t.Fatal("the no-jitter herd should show the bug")
	}
	if rs[2].Name != "full jitter" || rs[2].Succeeded != 1000 {
		t.Fatalf("full jitter: %+v", rs[2])
	}
}

// Bug: the hedge's loser was not cancelled and kept a server busy for its
// full latency, doubling the load of every hedged request.
func TestRegression_HedgeLoserWasNotCancelled(t *testing.T) {
	cancelled := make(chan bool, 1)
	h := &retry.Hedger{MinDelay: 5 * time.Millisecond}
	retry.Do(context.Background(), h, nil, func(ctx context.Context, which int) (int, error) {
		if which == 1 {
			select {
			case <-ctx.Done():
				cancelled <- true
			case <-time.After(3 * time.Second):
				cancelled <- false
			}
			return 0, ctx.Err()
		}
		return 2, nil
	})
	if !<-cancelled {
		t.Fatal("loser kept running")
	}
}

// Bug: one shared budget for every shard: a dead shard spent the tokens
// and the healthy shards' transient failures were no longer retried.
func TestRegression_DeadShardStarvedTheSharedRetryBudget(t *testing.T) {
	rows := scenarios.PartitionedBudgets()["rows"].([]scenarios.PartitionRow)
	if rows[0].HealthySuccessPct >= rows[1].HealthySuccessPct || rows[1].HealthySuccessPct < 99.9 {
		t.Fatalf("shared %.2f%%, per shard %.2f%%", rows[0].HealthySuccessPct, rows[1].HealthySuccessPct)
	}
}
