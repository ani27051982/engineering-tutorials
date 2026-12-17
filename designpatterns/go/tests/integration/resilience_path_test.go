//go:build integration

// Integration tests: resilience path.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"fmt"
	"strconv"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/bulkhead"
	"tutorials/designpatterns/microservices/circuitbreaker"
	"tutorials/designpatterns/microservices/fallback"
	"tutorials/designpatterns/microservices/healthcheck"
	"tutorials/designpatterns/microservices/ratelimiter"
	"tutorials/designpatterns/microservices/retry"
	"tutorials/designpatterns/microservices/timeout"
)

// Integration: rate limiter -> bulkhead -> timeout -> fallback on one request
// path, with a health check that reports a saturated bulkhead as a
// non-critical DOWN component (readiness DEGRADED, still 200).

const (
	requestBudget  = 1000 * time.Millisecond
	catalogTimeout = 300 * time.Millisecond
)

// catalogBackend answers after latency on the shared manual clock.
type catalogBackend struct {
	clock   *timeout.ManualClock
	latency time.Duration
	calls   int
}

// page is the backend call: it honours the timeout it is given, like a real
// client with a socket timeout would.
func (b *catalogBackend) page(product string, limit time.Duration) (string, error) {
	b.calls++
	sim := &timeout.SimulatedDownstream{Clock: b.clock, Duration: b.latency}
	if err := sim.Call(limit); err != nil {
		return "", err
	}
	return "page:" + product, nil
}

// productEndpoint is the composed request path.
type productEndpoint struct {
	clock    *timeout.ManualClock
	backend  *catalogBackend
	limiter  *ratelimiter.Limiter
	catalog  *bulkhead.Bulkhead
	pages    *fallback.Chain[string]
	health   *healthcheck.Checker
	deadline *timeout.Deadline
}

func newProductEndpoint(t *testing.T) *productEndpoint {
	t.Helper()
	clock := timeout.NewManualClock(0)
	e := &productEndpoint{clock: clock, backend: &catalogBackend{clock: clock, latency: 50 * time.Millisecond}}
	var err error
	if e.limiter, err = ratelimiter.New(3, 1, clock.Now); err != nil {
		t.Fatal(err)
	}
	if e.catalog, err = bulkhead.NewRegistry().Register("catalog", 2, 0); err != nil {
		t.Fatal(err)
	}
	e.pages = fallback.New(e.primary, func() (string, error) { return "page:generic", nil })
	if e.health, err = healthcheck.New(clock.Now, 0, nil); err != nil {
		t.Fatal(err)
	}
	e.health.Register("catalog-bulkhead", false, func() (healthcheck.CheckResult, error) {
		detail := fmt.Sprintf("%d/%d active", e.catalog.ActiveCount(), e.catalog.MaxConcurrent())
		if e.catalog.IsSaturated() {
			return healthcheck.Down("saturated: " + detail), nil
		}
		return healthcheck.Up(detail), nil
	})
	return e
}

// primary runs the backend call inside the catalog bulkhead and under the
// request deadline (capped by the per-call timeout).
func (e *productEndpoint) primary(product string) (string, error) {
	var page string
	err := e.catalog.Execute(func() error {
		return e.deadline.CallWithTimeout(func(limit time.Duration) error {
			var err error
			page, err = e.backend.page(product, limit)
			return err
		}, catalogTimeout)
	})
	return page, err
}

func (e *productEndpoint) handle(apiKey, product string) apigateway.Response {
	d, err := e.limiter.TryAcquire(apiKey)
	if err != nil {
		return apigateway.Response{Status: 400, Body: err.Error()}
	}
	if !d.Allowed {
		return apigateway.Response{Status: 429, Body: "rate limited",
			Headers: map[string]string{"Retry-After-Ms": strconv.FormatInt(d.RetryAfter.Milliseconds(), 10)}}
	}
	e.deadline, _ = timeout.NewDeadline(e.clock.Now, requestBudget)
	res, err := e.pages.Get(product)
	if err != nil {
		return apigateway.Response{Status: 503, Body: err.Error()}
	}
	return apigateway.Response{Status: 200, Body: res.Value, Headers: map[string]string{"X-Source": res.Source.String()}}
}

func TestResiliencePathHealthyServesPrimary(t *testing.T) {
	e := newProductEndpoint(t)
	r := e.handle("key-a", "sku-1")
	if r.Status != 200 || r.Body != "page:sku-1" || r.Headers["X-Source"] != "primary" {
		t.Fatalf("response = %+v", r)
	}
	if e.catalog.ActiveCount() != 0 {
		t.Fatal("bulkhead slot was not given back")
	}
	if s := e.health.Readiness().Status; s != healthcheck.StatusUp {
		t.Fatalf("readiness = %v", s)
	}
}

func TestResiliencePathSlowCatalogTimesOutAndServesLastGoodPage(t *testing.T) {
	e := newProductEndpoint(t)
	e.handle("key-a", "sku-1")
	e.backend.latency = 5 * time.Second
	started := e.clock.Now()
	r := e.handle("key-a", "sku-1")
	if r.Body != "page:sku-1" || r.Headers["X-Source"] != "cache" {
		t.Fatalf("response = %+v", r)
	}
	if waited := e.clock.Now().Sub(started); waited != catalogTimeout {
		t.Fatalf("waited %v, want only the %v timeout", waited, catalogTimeout)
	}
	if src := e.handle("key-a", "sku-2").Headers["X-Source"]; src != "default" {
		t.Fatalf("unknown product source = %q, want default", src)
	}
}

func TestResiliencePathSaturatedBulkheadDegradesHealthAndFallsBack(t *testing.T) {
	e := newProductEndpoint(t)
	e.handle("key-a", "sku-1")
	// Two slow catalog calls from other requests are still in flight.
	e.catalog.Acquire("in-flight-1")
	e.catalog.Acquire("in-flight-2")
	report := e.health.Readiness()
	if report.Status != healthcheck.StatusDegraded || report.HTTPStatus != 200 {
		t.Fatalf("readiness = %v %d, want DEGRADED 200", report.Status, report.HTTPStatus)
	}
	if d := report.Components["catalog-bulkhead"].Details; d != "saturated: 2/2 active" {
		t.Fatalf("details = %q", d)
	}
	callsBefore := e.backend.calls
	r := e.handle("key-a", "sku-1")
	if r.Status != 200 || r.Headers["X-Source"] != "cache" {
		t.Fatalf("response = %+v", r)
	}
	if e.backend.calls != callsBefore || e.catalog.RejectedCount() != 1 {
		t.Fatal("a full bulkhead must reject before the backend is called")
	}
	e.catalog.Release("in-flight-1")
	if s := e.health.Readiness().Status; s != healthcheck.StatusUp {
		t.Fatalf("readiness after release = %v", s)
	}
	if src := e.handle("key-a", "sku-1").Headers["X-Source"]; src != "primary" {
		t.Fatalf("source = %q, want primary", src)
	}
}

func TestResiliencePathRateLimitedClientGets429BeforeTheBulkhead(t *testing.T) {
	e := newProductEndpoint(t)
	for range 3 {
		if r := e.handle("key-a", "sku-1"); r.Status != 200 {
			t.Fatalf("status = %d", r.Status)
		}
	}
	callsBefore := e.backend.calls
	e.clock.Advance(time.Millisecond)
	r := e.handle("key-a", "sku-1")
	// Three 50 ms backend calls plus 1 ms refilled 151 of the 1000 milli-tokens needed.
	if r.Status != 429 || r.Headers["Retry-After-Ms"] != "849" {
		t.Fatalf("response = %+v", r)
	}
	if e.backend.calls != callsBefore {
		t.Fatal("a rate-limited request reached the backend")
	}
	if r := e.handle("key-b", "sku-1"); r.Status != 200 {
		t.Fatalf("another client got %d", r.Status)
	}
}

// errEngineDown is a real recommendation engine failure (worth retrying).
var errEngineDown = errors.New("engine unavailable")

// TestFallbackOverCircuitBreakerAndRetry: the recommendations primary is
// retry -> circuit breaker -> engine. While the engine is down the breaker
// opens, the fallback serves each user's last good list without touching the
// engine, and readiness reports the open breaker as DEGRADED.
func TestFallbackOverCircuitBreakerAndRetry(t *testing.T) {
	clock := &fakeClock{t: time.UnixMilli(0)}
	breaker, err := circuitbreaker.New(2, time.Second, clock.Now)
	if err != nil {
		t.Fatal(err)
	}
	var slept []time.Duration
	policy := retry.Policy{
		MaxAttempts: 2, BaseDelay: 10 * time.Millisecond, Multiplier: 2, MaxDelay: 10 * time.Millisecond,
		Sleep: func(d time.Duration) { slept = append(slept, d) },
		// An open breaker is not worth retrying.
		Retryable: func(err error) bool { return errors.Is(err, errEngineDown) },
	}
	healthy, engineCalls := true, 0
	engine := func(user string) (string, error) {
		engineCalls++
		if !healthy {
			return "", errEngineDown
		}
		return fmt.Sprintf("recs-%s-%d", user, engineCalls), nil
	}
	chain := fallback.New(func(user string) (string, error) {
		var recs string
		_, err := policy.Do(func(int) error {
			return breaker.Call(func() error {
				var err error
				recs, err = engine(user)
				return err
			})
		})
		return recs, err
	}, func() (string, error) { return "bestsellers", nil })
	health, _ := healthcheck.New(clock.Now, 0, nil)
	health.Register("recommendations-breaker", false, func() (healthcheck.CheckResult, error) {
		if breaker.State() == circuitbreaker.Open {
			return healthcheck.Down("circuit open"), nil
		}
		return healthcheck.Up(""), nil
	})

	first, _ := chain.Get("u1")
	if first.Source != fallback.Primary {
		t.Fatalf("first source = %v", first.Source)
	}
	healthy = false
	if r, _ := chain.Get("u1"); r.Value != first.Value || r.Source != fallback.Cache {
		t.Fatalf("got %+v, want the cached %q", r, first.Value)
	}
	if breaker.State() != circuitbreaker.Open {
		t.Fatalf("breaker = %v, want open", breaker.State())
	}
	if s := health.Readiness().Status; s != healthcheck.StatusDegraded {
		t.Fatalf("readiness = %v, want DEGRADED", s)
	}
	callsWhenOpen := engineCalls
	if r, _ := chain.Get("u2"); r.Source != fallback.Default {
		t.Fatalf("u2 source = %v, want default", r.Source)
	}
	if engineCalls != callsWhenOpen {
		t.Fatal("the open breaker let a call through to the engine")
	}
	healthy = true
	clock.Advance(time.Second)
	if r, _ := chain.Get("u1"); r.Source != fallback.Primary || r.Value == first.Value {
		t.Fatalf("after recovery got %+v", r)
	}
	if s := health.Readiness().Status; s != healthcheck.StatusUp {
		t.Fatalf("readiness = %v, want UP", s)
	}
	if len(slept) != 1 || slept[0] != 10*time.Millisecond {
		t.Fatalf("slept = %v, want [10ms]", slept)
	}
}
