//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the load-test simulations) and the named bug regressions of the
// circuit-breaker lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"testing"
	"time"

	cb "tutorials/system-design/patterns/circuit-breaker"
	"tutorials/system-design/patterns/circuit-breaker/internal/scenarios"
)

// TestGoldenFiles re-runs every scenario and simulation and compares with
// the committed JSON. A failure means behaviour changed; if that was
// intended, run `make golden` and review the diff.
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

var errBoom = errors.New("boom")

func breaker(t *testing.T, mutate func(*cb.Config)) (*cb.Breaker, *cb.ManualClock) {
	t.Helper()
	clock := cb.NewManualClock(cb.Epoch)
	cfg := cb.DefaultConfig("reg")
	cfg.WindowSize, cfg.MinimumCalls, cfg.HalfOpenProbes = 10, 5, 1
	cfg.Clock = clock
	if mutate != nil {
		mutate(&cfg)
	}
	return cb.MustNew(cfg), clock
}

func trip(b *cb.Breaker) {
	for i := 0; i < 5; i++ {
		p, err := b.Acquire()
		if err != nil {
			return
		}
		p.Record(errBoom, time.Millisecond)
	}
}

// Bug: results were recorded without checking which state the call was
// admitted in. A slow call admitted while closed and answering after the
// breaker had opened and gone half-open was counted as the probe's answer,
// closing the breaker although the real probe had not answered yet.
func TestRegression_LateResultFromClosedStateIsNotCountedAsProbe(t *testing.T) {
	b, clock := breaker(t, nil)
	slow, _ := b.Acquire() // admitted while closed
	trip(b)
	clock.Advance(time.Second)
	probe, err := b.Acquire()
	if err != nil || !probe.Probe() {
		t.Fatal("setup: expected a half-open probe")
	}
	slow.Record(nil, 2*time.Second)
	if b.State() != cb.HalfOpen {
		t.Fatalf("a late success from the closed period moved the breaker to %s", b.State())
	}
	if b.Snapshot().Counters.Late != 1 {
		t.Fatal("late result not counted as late")
	}
	probe.Record(errBoom, time.Millisecond)
	if b.State() != cb.Open {
		t.Fatal("the real probe's failure must reopen the breaker")
	}
}

// Bug: Execute recorded the outcome only after fn returned, so a panic in
// fn leaked a half-open probe permit and the breaker stayed half-open,
// rejecting every call, until the process restarted.
func TestRegression_PanickingCallDoesNotLeakHalfOpenProbe(t *testing.T) {
	b, clock := breaker(t, nil)
	trip(b)
	clock.Advance(time.Second)
	func() {
		defer func() { _ = recover() }()
		_ = b.Execute(context.Background(), func(context.Context) error { panic("bug in the client") })
	}()
	if b.State() != cb.Open {
		t.Fatalf("after a panicking probe the breaker is %s, want open (probe counted as failed)", b.State())
	}
	clock.Advance(2 * time.Second)
	if err := b.Execute(context.Background(), func(context.Context) error { return nil }); err != nil {
		t.Fatalf("the next probe was rejected: %v", err)
	}
	if b.State() != cb.Closed {
		t.Fatal("a passing probe should close it")
	}
}

// Bug: the time window summed every bucket without checking its epoch. After
// an idle period of exactly one window length the ring index wrapped to
// the same slot and failures from 10 s ago came back to life.
func TestRegression_TimeWindowDoesNotResurrectBucketsAfterIdleLap(t *testing.T) {
	w := cb.NewTimeWindow(10, time.Second)
	at := cb.Epoch.Add(500 * time.Millisecond)
	for i := 0; i < 5; i++ {
		w.Record(at, true, false)
	}
	later := at.Add(10 * time.Second) // same slot, next lap
	if s := w.Stats(later); s.Calls != 0 {
		t.Fatalf("old failures resurrected: %+v", s)
	}
	w.Record(later, false, false)
	if s := w.Stats(later); s.Calls != 1 || s.Failures != 0 {
		t.Fatalf("%+v", s)
	}
}

// Bug: every error counted as a failure, including context.Canceled from
// callers that hung up. A burst of impatient clients (a page navigated
// away) opened the breaker on a perfectly healthy dependency.
func TestRegression_ClientCancellationIsNotADependencyFailure(t *testing.T) {
	b, _ := breaker(t, nil)
	for i := 0; i < 20; i++ {
		p, _ := b.Acquire()
		p.Done(context.Canceled)
	}
	if b.State() != cb.Closed {
		t.Fatal("cancelled calls opened the breaker")
	}
}

// Bug: the fallback replaced every error, so "product does not exist"
// (404) was answered with a cached copy of a deleted product.
func TestRegression_404IsNotReplacedByStaleCache(t *testing.T) {
	f := &cb.Fallback[string]{Cache: cb.NewStaleCache[string](time.Hour, 0, cb.NewManualClock(cb.Epoch))}
	ctx := context.Background()
	_, _ = f.Get(ctx, "p1", func(context.Context) (string, error) { return "a product", nil })
	a, err := f.Get(ctx, "p1", func(context.Context) (string, error) { return "", cb.NotAFailure(errors.New("404")) })
	if err == nil || a.Source != cb.SourceNone {
		t.Fatalf("a 404 was replaced by %s %q", a.Source, a.Value)
	}
}

// Bug: per-endpoint breakers were keyed by the raw path, so every user id
// got its own breaker: memory grew without bound and no window ever reached
// MinimumCalls, so the breakers never opened.
func TestRegression_PerEndpointKeyUsesRouteTemplateNotRawPath(t *testing.T) {
	g := cb.NewGroup(cb.DefaultConfig(""), 100, 1)
	for i := 0; i < 1000; i++ {
		path := fmt.Sprintf("/users/%d/orders", i)
		b := g.Get(cb.PerEndpoint.Key("orders:80", "GET", cb.RouteTemplate(path)))
		if p, err := b.Acquire(); err == nil {
			p.Record(errBoom, time.Millisecond)
		}
	}
	if keys := g.Keys(); len(keys) != 1 {
		t.Fatalf("%d breakers for one route", len(keys))
	}
	if g.Snapshots()[0].State != cb.Open {
		t.Fatal("1,000 failures on one route should open its breaker")
	}
}

// Bug: when an ejection ended, the first failure afterwards was counted
// before the ejector noticed the ejection was over, and then the streak was
// reset, so a host that was still broken got one extra failed request per
// cycle (and the ejection count fell behind).
func TestRegression_FirstFailureAfterEjectionEndsIsCounted(t *testing.T) {
	clock := cb.NewManualClock(cb.Epoch)
	o := cb.NewOutlierEjector(cb.OutlierConfig{Consecutive5xx: 3, BaseEjection: 10 * time.Second, MaxEjectionPercent: 50}, clock, "a", "b")
	for i := 0; i < 3; i++ {
		o.Record("a", false)
	}
	clock.Advance(10 * time.Second) // ejection over; nobody called Pick or Ejected
	o.Record("a", false)
	o.Record("a", false)
	if !o.Record("a", false) {
		t.Fatal("3 failures in a row after the ejection ended must eject again")
	}
}

// Bug: the breaker wrapped the whole retry loop and saw one outcome per
// request. With 3 attempts against a dependency failing 60% of calls, only
// 0.6^3 = 22% of requests failed, so the breaker never opened while the
// retries sent the dependency 2x its load.
func TestRegression_RetriesInsideBreakerAreCountedPerAttempt(t *testing.T) {
	clock := cb.NewManualClock(cb.Epoch)
	cfg := cb.DefaultConfig("")
	cfg.Clock = clock
	c := &cb.Caller{
		Breakers: cb.NewGroup(cfg, 10, 1),
		Retry:    cb.NewRetryPolicy(3, time.Millisecond, time.Millisecond, nil, 1),
		Sleep:    func(context.Context, time.Duration) error { return nil },
	}
	n := 0
	for i := 0; i < 100; i++ {
		clock.Advance(10 * time.Millisecond)
		_, _ = c.Do(context.Background(), "dep", func(context.Context) error {
			n++
			if n%5 < 3 { // 60% of attempts fail
				return errBoom
			}
			return nil
		})
	}
	if c.Breakers.Get("dep").Snapshot().Counters.Opens == 0 {
		t.Fatal("a dependency failing 60% of attempts never opened the breaker")
	}
}

// Bug: a rejection by the open breaker was treated as retryable, so each
// request spent its retry budget (and backoff time) on attempts that could
// never be made.
func TestRegression_RejectedCallIsNotRetried(t *testing.T) {
	clock := cb.NewManualClock(cb.Epoch)
	cfg := cb.DefaultConfig("")
	cfg.Clock = clock
	budget := cb.NewRetryBudget(1, 0, 100, clock)
	c := &cb.Caller{Breakers: cb.NewGroup(cfg, 10, 1), Retry: cb.NewRetryPolicy(3, time.Millisecond, time.Millisecond, budget, 1),
		Sleep: func(context.Context, time.Duration) error { return nil }}
	br := c.Breakers.Get("dep")
	for i := 0; i < 20; i++ {
		p, _ := br.Acquire()
		p.Record(errBoom, time.Millisecond)
	}
	allowedBefore, _ := budget.Stats()
	res, err := c.Do(context.Background(), "dep", func(context.Context) error { return nil })
	allowedAfter, _ := budget.Stats()
	if !cb.IsRejected(err) || res.Attempts != 1 || allowedAfter != allowedBefore {
		t.Fatalf("rejected call retried: %+v, budget used %d", res, allowedAfter-allowedBefore)
	}
}

// Bug: the group evicted the least recently used breaker whatever its
// state. Under key churn an open breaker was evicted and recreated closed,
// sending full traffic to a dependency known to be down.
func TestRegression_OpenBreakerIsNeverEvictedFromGroup(t *testing.T) {
	clock := cb.NewManualClock(cb.Epoch)
	cfg := cb.DefaultConfig("")
	cfg.Clock = clock
	g := cb.NewGroup(cfg, 3, 1)
	down := g.Get("down")
	for i := 0; i < 20; i++ {
		p, _ := down.Acquire()
		p.Record(errBoom, time.Millisecond)
	}
	for i := 0; i < 50; i++ {
		g.Get(fmt.Sprintf("churn-%d", i))
	}
	if g.Get("down") != down || down.State() != cb.Open {
		t.Fatal("the open breaker was evicted and replaced by a closed one")
	}
}

// Bug: HalfOpenMaxWait was counted from the moment the breaker went
// half-open, and a /metrics scrape moves it there too. A probe sent more than
// 60 s later was thrown away the moment it answered ("probe_timeout"), so an
// endpoint with rare traffic never closed again after the dependency was back.
func TestRegression_ProbeLongAfterHalfOpenStillCloses(t *testing.T) {
	b, clock := breaker(t, nil)
	trip(b)
	clock.Advance(time.Second)
	if b.Snapshot().State != cb.HalfOpen { // what a scrape does
		t.Fatal("setup: expected half-open")
	}
	clock.Advance(2 * time.Minute)
	p, err := b.Acquire()
	if err != nil {
		t.Fatal(err)
	}
	clock.Advance(20 * time.Millisecond)
	p.Done(nil)
	if s := b.Snapshot(); s.State != cb.Closed || s.Counters.Late != 0 {
		t.Fatalf("a passing probe left the breaker %s (%+v)", s.State, s.Counters)
	}
}

// Bug: a cancelled call was counted as a success, so clients that hung up
// during the half-open period closed the breaker on a dependency that was
// still down.
func TestRegression_CancelledProbeDoesNotCloseTheBreaker(t *testing.T) {
	b, clock := breaker(t, nil)
	trip(b)
	clock.Advance(time.Second)
	for i := 0; i < 3; i++ {
		p, err := b.Acquire()
		if err != nil {
			t.Fatalf("the cancelled probe %d kept its slot: %v", i, err)
		}
		p.Done(fmt.Errorf("get price: %w", context.Canceled))
		if b.State() != cb.HalfOpen {
			t.Fatalf("a cancelled probe moved the breaker to %s", b.State())
		}
	}
	p, _ := b.Acquire()
	p.Done(errBoom)
	if b.State() != cb.Open {
		t.Fatal("the first real answer decides")
	}
}

// Bug: Caller.Do (what the service uses) recorded the outcome only after the
// call returned. A panic in the call kept the half-open probe slot, and every
// call was rejected until HalfOpenMaxWait.
func TestRegression_PanicInsideCallerDoesNotLeakHalfOpenProbe(t *testing.T) {
	clock := cb.NewManualClock(cb.Epoch)
	cfg := cb.DefaultConfig("")
	cfg.HalfOpenProbes, cfg.Clock = 1, clock
	c := &cb.Caller{Breakers: cb.NewGroup(cfg, 10, 1), Timeout: time.Second}
	ctx := context.Background()
	for i := 0; i < 20; i++ {
		_, _ = c.Do(ctx, "dep", func(context.Context) error { return errBoom })
	}
	clock.Advance(time.Second)
	func() {
		defer func() {
			if recover() == nil {
				t.Error("the panic must go on to the caller")
			}
		}()
		_, _ = c.Do(ctx, "dep", func(context.Context) error { panic("bug in the client") })
	}()
	if s := c.Breakers.Get("dep").Snapshot(); s.State != cb.Open || s.ProbesInFlight != 0 {
		t.Fatalf("after a panicking probe: %s, %d probes in flight", s.State, s.ProbesInFlight)
	}
}

// Bug: a 404 was passed through but left the cached value in place, so the
// next failure of the dependency brought a deleted product back with its old
// price.
func TestRegression_DeletedProductDoesNotComeBackFromTheCache(t *testing.T) {
	f := &cb.Fallback[int]{Cache: cb.NewStaleCache[int](time.Hour, 0, cb.NewManualClock(cb.Epoch))}
	ctx := context.Background()
	_, _ = f.Get(ctx, "p1", func(context.Context) (int, error) { return 1999, nil })
	_, _ = f.Get(ctx, "p1", func(context.Context) (int, error) { return 0, cb.NotAFailure(&cb.StatusError{Code: 404}) })
	a, err := f.Get(ctx, "p1", func(context.Context) (int, error) { return 0, errBoom })
	if err == nil {
		t.Fatalf("a deleted product was served from %s with price %d", a.Source, a.Value)
	}
}
