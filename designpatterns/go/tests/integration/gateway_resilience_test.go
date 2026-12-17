//go:build integration

// Integration tests: gateway resilience.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"errors"
	"net/http"
	"testing"
	"time"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/circuitbreaker"
	"tutorials/designpatterns/microservices/retry"
)

// fakeClock is shared by the breaker; tests move time by hand.
type fakeClock struct{ t time.Time }

func (c *fakeClock) Now() time.Time          { return c.t }
func (c *fakeClock) Advance(d time.Duration) { c.t = c.t.Add(d) }

// flakyBackend fails while healthy is false and counts every call.
type flakyBackend struct {
	healthy bool
	calls   int
}

func (b *flakyBackend) call() error {
	b.calls++
	if !b.healthy {
		return errors.New("inventory: connection refused")
	}
	return nil
}

// TestGatewayRetryBreakerFlakyBackend wires the request path
// gateway -> retry -> circuit breaker -> backend and checks that the breaker
// opens after repeated failures (gateway answers 503 without touching the
// backend) and closes again after the reset timeout.
func TestGatewayRetryBreakerFlakyBackend(t *testing.T) {
	clock := &fakeClock{t: time.UnixMilli(0)}
	breaker, err := circuitbreaker.New(3, time.Second, clock.Now)
	if err != nil {
		t.Fatal(err)
	}
	var slept []time.Duration
	policy := retry.Policy{
		MaxAttempts: 3, BaseDelay: 10 * time.Millisecond, Multiplier: 2, MaxDelay: time.Second,
		Sleep: func(d time.Duration) { slept = append(slept, d) },
		// Retrying an open breaker is pointless: it would only burn the
		// retry budget while the breaker is deliberately failing fast.
		Retryable: func(err error) bool { return !errors.Is(err, circuitbreaker.ErrOpen) },
	}
	backend := &flakyBackend{}

	router := apigateway.NewRouter()
	router.Add("/inventory", "inventory")
	gw := apigateway.NewGateway(router, nil)
	gw.Register("inventory", apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		_, err := policy.Do(func(int) error { return breaker.Call(backend.call) })
		if err != nil {
			return apigateway.Response{}, err
		}
		return apigateway.Response{Status: http.StatusOK, Body: "in stock"}, nil
	}))
	get := func() apigateway.Response {
		return gw.Handle(apigateway.Request{Method: "GET", Path: "/inventory/sku-1"})
	}

	// 1. Backend down: three retried calls, three failures, breaker opens.
	if r := get(); r.Status != http.StatusServiceUnavailable {
		t.Fatalf("first request: %d %s", r.Status, r.Body)
	}
	if backend.calls != 3 || breaker.State() != circuitbreaker.Open {
		t.Fatalf("calls = %d, state = %s", backend.calls, breaker.State())
	}
	if len(slept) != 2 {
		t.Fatalf("retry slept %v", slept)
	}

	// 2. Breaker open: fail fast, backend untouched, no retry sleeps.
	backend.healthy = true // recovered, but the breaker does not know yet
	r := get()
	if r.Status != http.StatusServiceUnavailable || backend.calls != 3 || len(slept) != 2 {
		t.Fatalf("open breaker: status %d, calls %d, slept %v", r.Status, backend.calls, slept)
	}

	// 3. After the reset timeout the trial call succeeds and closes it.
	clock.Advance(time.Second)
	r = get()
	if r.Status != http.StatusOK || r.Body != "in stock" {
		t.Fatalf("after reset: %d %s", r.Status, r.Body)
	}
	if breaker.State() != circuitbreaker.Closed || backend.calls != 4 {
		t.Fatalf("state = %s, calls = %d", breaker.State(), backend.calls)
	}
	if r.Headers[apigateway.RequestIDHeader] != "req-3" {
		t.Fatalf("request id = %q", r.Headers[apigateway.RequestIDHeader])
	}
}
