//go:build regression

// Regression tests: resilience.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"errors"
	"math"
	"reflect"
	"sort"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/bulkhead"
	"tutorials/designpatterns/microservices/fallback"
	"tutorials/designpatterns/microservices/healthcheck"
	"tutorials/designpatterns/microservices/ratelimiter"
	"tutorials/designpatterns/microservices/timeout"
)

// Fixture cases for the resilience lessons (bulkhead, ratelimiter, timeout,
// fallback, healthcheck). Every op result is normalised to the JSON shape of
// the fixture (string, number, bool, nil or map) and compared with
// reflect.DeepEqual after a JSON round trip, so numbers are float64 on both
// sides.

// normalise turns v into the generic value encoding/json would decode.
func normalise(t *testing.T, v any) any {
	t.Helper()
	data, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	var out any
	if err := json.Unmarshal(data, &out); err != nil {
		t.Fatal(err)
	}
	return out
}

func TestFixtureBulkhead(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string  `json:"name"`
			Ops      [][]any `json:"ops"`
			Expected []any   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "bulkhead", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			reg := bulkhead.NewRegistry()
			for i, op := range c.Ops {
				got := applyBulkheadOp(reg, op)
				if want := c.Expected[i]; !reflect.DeepEqual(normalise(t, got), want) {
					t.Errorf("op %d %v = %v, want %v", i, op, got, want)
				}
			}
		})
	}
}

// applyBulkheadOp runs one fixture op and returns its fixture-encoded result.
func applyBulkheadOp(reg *bulkhead.Registry, op []any) any {
	name := op[1].(string)
	if op[0] == "register" {
		if _, err := reg.Register(name, int(op[2].(float64)), int(op[3].(float64))); err != nil {
			return errorMarker
		}
		return nil
	}
	b, err := reg.Get(name)
	if err != nil {
		return errorMarker
	}
	switch op[0] {
	case "acquire":
		a, err := b.Acquire(op[2].(string))
		if err != nil {
			return errorMarker
		}
		return a.String()
	case "release":
		promoted, ok, err := b.Release(op[2].(string))
		if err != nil {
			return errorMarker
		}
		if !ok {
			return nil
		}
		return promoted
	case "active":
		return b.ActiveCount()
	case "queued":
		return b.QueuedCount()
	case "rejected":
		return b.RejectedCount()
	case "saturated":
		return b.IsSaturated()
	}
	panic("unknown op")
}

func TestFixtureRateLimiter(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name string `json:"name"`
			Args struct {
				Capacity        int64 `json:"capacity"`
				RefillPerSecond int64 `json:"refill_per_second"`
			} `json:"args"`
			Ops      [][]any `json:"ops"`
			Expected []any   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "ratelimiter", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			clock := &msClock{}
			l, err := ratelimiter.New(c.Args.Capacity, c.Args.RefillPerSecond, clock.Now)
			if err != nil {
				t.Fatal(err)
			}
			for i, op := range c.Ops {
				clock.t = time.UnixMilli(int64(op[1].(float64)))
				key := op[2].(string)
				var got any
				switch op[0] {
				case "try_acquire":
					d, err := l.TryAcquire(key)
					if err != nil {
						got = errorMarker
					} else {
						got = map[string]any{"allowed": d.Allowed, "retry_after_ms": d.RetryAfter.Milliseconds(), "remaining": d.Remaining}
					}
				case "set_override":
					if err := l.SetOverride(key, int64(op[3].(float64)), int64(op[4].(float64))); err != nil {
						got = errorMarker
					}
				}
				if want := c.Expected[i]; !reflect.DeepEqual(normalise(t, got), want) {
					t.Errorf("op %d %v = %v, want %v", i, op, got, want)
				}
			}
		})
	}
}

func TestFixtureTimeout(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string `json:"name"`
			BudgetMS int64  `json:"budget_ms"`
			Calls    []struct {
				Service    string `json:"service"`
				DurationMS int64  `json:"duration_ms"`
				TimeoutMS  *int64 `json:"timeout_ms"`
			} `json:"calls"`
			Expected []struct {
				Result      string `json:"result"`
				TimeoutMS   int64  `json:"timeout_ms"`
				RemainingMS int64  `json:"remaining_ms"`
			} `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "timeout", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			clock := timeout.NewManualClock(0)
			deadline, err := timeout.NewDeadline(clock.Now, time.Duration(c.BudgetMS)*time.Millisecond)
			if err != nil {
				t.Fatal(err)
			}
			for i, call := range c.Calls {
				sim := &timeout.SimulatedDownstream{Clock: clock, Duration: time.Duration(call.DurationMS) * time.Millisecond}
				var given time.Duration
				// Record the timeout the downstream was actually handed.
				ds := func(limit time.Duration) error { given = limit; return sim.Call(limit) }
				if call.TimeoutMS != nil {
					err = deadline.CallWithTimeout(ds, time.Duration(*call.TimeoutMS)*time.Millisecond)
				} else {
					err = deadline.Call(ds)
				}
				result := "ok"
				switch {
				case errors.Is(err, timeout.ErrDeadlineExceeded):
					result = "skipped"
				case errors.Is(err, timeout.ErrCallTimeout):
					result = "timeout"
				case err != nil:
					t.Fatalf("call %d: unexpected error %v", i, err)
				}
				want := c.Expected[i]
				if result != want.Result || given.Milliseconds() != want.TimeoutMS || deadline.Remaining().Milliseconds() != want.RemainingMS {
					t.Errorf("call %d (%s) = {%s %d %d}, want %+v", i, call.Service, result, given.Milliseconds(), deadline.Remaining().Milliseconds(), want)
				}
			}
		})
	}
}

func TestFixtureFallback(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name     string  `json:"name"`
			Default  *string `json:"default"`
			Requests []struct {
				Key     string `json:"key"`
				Primary string `json:"primary"`
				Value   string `json:"value"`
			} `json:"requests"`
			Expected []any `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "fallback", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			var next struct {
				ok    bool
				value string
			}
			primary := func(string) (string, error) {
				if !next.ok {
					return "", errors.New("recommendation engine down")
				}
				return next.value, nil
			}
			var supplier func() (string, error)
			if c.Default != nil {
				def := *c.Default
				supplier = func() (string, error) { return def, nil }
			}
			chain := fallback.New(primary, supplier)
			for i, r := range c.Requests {
				next.ok, next.value = r.Primary == "ok", r.Value
				res, err := chain.Get(r.Key)
				var got any = errorMarker
				if err == nil {
					got = map[string]any{"value": res.Value, "source": res.Source.String()}
				}
				if want := c.Expected[i]; !reflect.DeepEqual(normalise(t, got), want) {
					t.Errorf("request %d %+v = %v, want %v", i, r, got, want)
				}
			}
		})
	}
}

func TestFixtureHealthCheck(t *testing.T) {
	var fx struct {
		Cases []struct {
			Name       string  `json:"name"`
			TTLMS      int64   `json:"ttl_ms"`
			Components [][]any `json:"components"`
			Ops        [][]any `json:"ops"`
			Expected   []any   `json:"expected"`
		} `json:"cases"`
	}
	loadFixture(t, "healthcheck", &fx)
	for _, c := range fx.Cases {
		t.Run(c.Name, func(t *testing.T) {
			clock := &msClock{}
			live := true
			checker, err := healthcheck.New(clock.Now, time.Duration(c.TTLMS)*time.Millisecond,
				func() (healthcheck.CheckResult, error) {
					if live {
						return healthcheck.Up(""), nil
					}
					return healthcheck.Down("process broken"), nil
				})
			if err != nil {
				t.Fatal(err)
			}
			scripted, runs := map[string]string{}, map[string]int{}
			for _, comp := range c.Components {
				name := comp[0].(string)
				scripted[name] = "UP"
				if err := checker.Register(name, comp[1].(bool), func() (healthcheck.CheckResult, error) {
					runs[name]++
					switch scripted[name] {
					case "UP":
						return healthcheck.Up("ok"), nil
					case "DOWN":
						return healthcheck.Down("scripted down"), nil
					}
					return healthcheck.CheckResult{}, errors.New("check crashed")
				}); err != nil {
					t.Fatal(err)
				}
			}
			for i, op := range c.Ops {
				var got any
				switch op[0] {
				case "set":
					scripted[op[1].(string)] = op[2].(string)
				case "set_live":
					live = op[1].(bool)
				case "runs":
					got = runs[op[1].(string)]
				case "liveness":
					clock.t = time.UnixMilli(int64(op[1].(float64)))
					r := checker.Liveness()
					got = map[string]any{"status": r.Status.String(), "http_status": r.HTTPStatus}
				case "readiness":
					clock.t = time.UnixMilli(int64(op[1].(float64)))
					r := checker.Readiness()
					comps := map[string]any{}
					names := make([]string, 0, len(r.Components))
					for n := range r.Components {
						names = append(names, n)
					}
					sort.Strings(names)
					for _, n := range names {
						comps[n] = r.Components[n].Status.String()
					}
					got = map[string]any{"status": r.Status.String(), "http_status": r.HTTPStatus, "components": comps}
				}
				if want := c.Expected[i]; !reflect.DeepEqual(normalise(t, got), want) {
					t.Errorf("op %d %v = %v, want %v", i, op, got, want)
				}
			}
		})
	}
}

// ---------------------------------------------------------------------------
// Named bug regressions. Each name says the bug it guards against.
// ---------------------------------------------------------------------------

// Bug: popping the queue from the wrong end (LIFO) starves the first caller.
func TestRegressionBulkheadReleaseHandsSlotToOldestQueuedCall(t *testing.T) {
	b, _ := bulkhead.New("payments", 1, 3)
	for _, id := range []string{"first", "second", "third"} {
		b.Acquire(id)
	}
	if p, _, _ := b.Release("first"); p != "second" {
		t.Fatalf("promoted %q, want second", p)
	}
	if p, _, _ := b.Release("second"); p != "third" {
		t.Fatalf("promoted %q, want third", p)
	}
}

// Bug: releasing only on success leaks one slot per failure until the
// bulkhead rejects everything.
func TestRegressionBulkheadExecuteReleasesSlotWhenCallFails(t *testing.T) {
	b, _ := bulkhead.New("payments", 1, 0)
	boom := errors.New("payments down")
	for range 3 {
		if err := b.Execute(func() error { return boom }); !errors.Is(err, boom) {
			t.Fatalf("err = %v, want the call's error", err)
		}
	}
	if err := b.Execute(func() error { return nil }); err != nil {
		t.Fatalf("bulkhead leaked its slot: %v", err)
	}
}

// Bug: a synchronous call grabbing a slot while others wait in the queue.
func TestRegressionBulkheadExecuteDoesNotOvertakeQueuedCalls(t *testing.T) {
	b, _ := bulkhead.New("payments", 1, 1)
	b.Acquire("slow")
	b.Acquire("waiting")
	if err := b.Execute(func() error { return nil }); !errors.Is(err, bulkhead.ErrBulkheadFull) {
		t.Fatalf("err = %v, want ErrBulkheadFull", err)
	}
	if p, _, _ := b.Release("slow"); p != "waiting" {
		t.Fatalf("promoted %q, want waiting", p)
	}
}

// Bug: refilling whole tokens and moving lastRefill to now drops the
// fraction on every request, so a steady client gets fewer tokens than paid for.
func TestRegressionRateLimiterKeepsFractionalRefill(t *testing.T) {
	clock := &msClock{t: time.UnixMilli(0)}
	l, _ := ratelimiter.New(1, 1, clock.Now)
	l.TryAcquire("k")
	clock.t = time.UnixMilli(600)
	if d, _ := l.TryAcquire("k"); d.Allowed {
		t.Fatal("allowed at 600 ms")
	}
	clock.t = time.UnixMilli(1000)
	if d, _ := l.TryAcquire("k"); !d.Allowed {
		t.Fatal("rejected at 1000 ms: the 600 ms of refill was lost")
	}
}

// Bug: floor division tells the client to come back 1 ms too early.
func TestRegressionRateLimiterRetryAfterRoundsUp(t *testing.T) {
	clock := &msClock{t: time.UnixMilli(0)}
	l, _ := ratelimiter.New(1, 3, clock.Now)
	l.TryAcquire("k")
	d, _ := l.TryAcquire("k")
	clock.t = clock.t.Add(d.RetryAfter)
	if d, _ := l.TryAcquire("k"); !d.Allowed {
		t.Fatalf("client that waited RetryAfter was rejected again")
	}
}

// Bug: a clock stepping backwards either subtracts tokens or moves
// lastRefill back so the same interval is refilled twice.
func TestRegressionRateLimiterClockGoingBackwardsNeitherDrainsNorDoubleRefills(t *testing.T) {
	clock := &msClock{t: time.UnixMilli(10_000)}
	l, _ := ratelimiter.New(2, 1, clock.Now)
	l.TryAcquire("k")
	l.TryAcquire("k")
	clock.t = time.UnixMilli(5_000)
	if d, _ := l.TryAcquire("k"); d.RetryAfter != time.Second {
		t.Fatalf("RetryAfter = %v, want 1s", d.RetryAfter)
	}
	clock.t = time.UnixMilli(10_500)
	if d, _ := l.TryAcquire("k"); d.Allowed {
		t.Fatal("allowed after only 500 ms of real refill")
	}
}

// Bug: handing every downstream call the whole request budget, so the
// request overruns it.
func TestRegressionTimeoutDeadlinePassesRemainingBudgetNotFullBudget(t *testing.T) {
	clock := timeout.NewManualClock(0)
	deadline, _ := timeout.NewDeadline(clock.Now, time.Second)
	ds := func(d time.Duration) timeout.Downstream {
		return (&timeout.SimulatedDownstream{Clock: clock, Duration: d}).Call
	}
	if err := deadline.Call(ds(700 * time.Millisecond)); err != nil {
		t.Fatal(err)
	}
	if err := deadline.Call(ds(700 * time.Millisecond)); !errors.Is(err, timeout.ErrCallTimeout) {
		t.Fatalf("err = %v, want ErrCallTimeout", err)
	}
	if got := clock.Now().UnixMilli(); got != 1000 {
		t.Fatalf("request ran until %d ms, budget was 1000", got)
	}
	if err := deadline.Call(ds(time.Millisecond)); !errors.Is(err, timeout.ErrDeadlineExceeded) {
		t.Fatalf("err = %v, want ErrDeadlineExceeded", err)
	}
}

// Bug: caching the default hides real data: after one miss every later
// failure would serve the default instead of the user's last good value.
func TestRegressionFallbackDoesNotCacheTheDefault(t *testing.T) {
	healthy := false
	chain := fallback.New(func(user string) (string, error) {
		if !healthy {
			return "", errors.New("down")
		}
		return "recs-" + user, nil
	}, func() (string, error) { return "bestsellers", nil })
	if r, _ := chain.Get("u1"); r.Source != fallback.Default {
		t.Fatalf("source = %v, want default", r.Source)
	}
	healthy = true
	chain.Get("u1")
	healthy = false
	if r, _ := chain.Get("u1"); r.Source != fallback.Cache {
		t.Fatalf("source = %v, want cache", r.Source)
	}
}

// Bug: liveness running the database check, so a database outage makes the
// orchestrator restart every instance in a loop.
func TestRegressionHealthCheckLivenessDoesNotDependOnDependencies(t *testing.T) {
	clock := &msClock{}
	h, _ := healthcheck.New(clock.Now, 0, nil)
	h.Register("database", true, func() (healthcheck.CheckResult, error) {
		return healthcheck.Down("connection refused"), nil
	})
	if got := h.Readiness().HTTPStatus; got != 503 {
		t.Fatalf("readiness = %d, want 503", got)
	}
	if got := h.Liveness().HTTPStatus; got != 200 {
		t.Fatalf("liveness = %d, want 200", got)
	}
}

// Bug: an off-by-one (<=) serves a stale result one tick past the TTL.
func TestRegressionHealthCheckCacheExpiresAtExactlyTheTTL(t *testing.T) {
	clock := &msClock{t: time.UnixMilli(0)}
	answers := []healthcheck.CheckResult{healthcheck.Up(""), healthcheck.Down("x")}
	h, _ := healthcheck.New(clock.Now, 100*time.Millisecond, nil)
	h.Register("database", true, func() (healthcheck.CheckResult, error) {
		r := answers[0]
		answers = answers[1:]
		return r, nil
	})
	h.Readiness()
	clock.t = time.UnixMilli(100)
	if got := h.Readiness().Status; got != healthcheck.StatusDown {
		t.Fatalf("status = %v at exactly the TTL, want DOWN (fresh check)", got)
	}
}

// Bug: refilling counted whole milliseconds but then moved the last refill to
// now, so every request threw away the rest of its millisecond and a client
// that polled often waited almost twice as long as RetryAfter said.
func TestRegressionRateLimiterKeepsPartsOfAMillisecond(t *testing.T) {
	start := time.UnixMilli(0)
	now := start
	l, _ := ratelimiter.New(1, 1, func() time.Time { return now })
	_, _ = l.TryAcquire("k") // the bucket is empty now; the next token is due after 1 s
	for {
		now = now.Add(1900 * time.Microsecond)
		d, _ := l.TryAcquire("k")
		waited := now.Sub(start)
		if d.Allowed != (waited >= time.Second) {
			t.Fatalf("after %v: allowed = %v", waited, d.Allowed)
		}
		if d.Allowed {
			return
		}
	}
}

// Bug: capacity * 1000 overflowed for a huge "unlimited" capacity, so the
// limiter rejected every request.
func TestRegressionRateLimiterRejectsLimitsItCannotCount(t *testing.T) {
	if _, err := ratelimiter.New(math.MaxInt64, 1, time.Now); !errors.Is(err, ratelimiter.ErrInvalidLimits) {
		t.Fatalf("capacity MaxInt64: err = %v, want ErrInvalidLimits", err)
	}
	l, _ := ratelimiter.New(1, 1, time.Now)
	if err := l.SetOverride("k", 1, math.MaxInt64); !errors.Is(err, ratelimiter.ErrInvalidLimits) {
		t.Fatalf("refill MaxInt64: err = %v, want ErrInvalidLimits", err)
	}
	if err := l.SetOverride("k", ratelimiter.MaxLimit, ratelimiter.MaxLimit); err != nil {
		t.Fatalf("MaxLimit: %v", err)
	}
	if d, _ := l.TryAcquire("k"); !d.Allowed || d.Remaining != ratelimiter.MaxLimit-1 {
		t.Fatalf("decision at MaxLimit = %+v", d)
	}
}

// Bug: with less than a millisecond of budget left, Call reported an invalid
// timeout (a programming error) instead of a deadline that has passed.
func TestRegressionDeadlineWithLessThanAMillisecondLeftIsExceeded(t *testing.T) {
	now := time.UnixMilli(0)
	d, _ := timeout.NewDeadline(func() time.Time { return now }, 10*time.Millisecond)
	now = now.Add(9500 * time.Microsecond)
	called := false
	err := d.Call(func(time.Duration) error { called = true; return nil })
	if !errors.Is(err, timeout.ErrDeadlineExceeded) || called || !d.IsExpired() {
		t.Fatalf("err = %v, called = %v, expired = %v; want ErrDeadlineExceeded, false, true", err, called, d.IsExpired())
	}
}
