//go:build regression

// Regression tests: bugs.
//
// Author: Animesh Kumar Dubey

package regression

// Named regression tests: each guards against a specific bug that is easy
// to reintroduce. The test name says which one.

import (
	"errors"
	"math"
	"testing"
	"time"

	"tutorials/designpatterns/behavioral/observer"
	"tutorials/designpatterns/creational/prototype"
	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/circuitbreaker"
	"tutorials/designpatterns/microservices/outbox"
	"tutorials/designpatterns/microservices/retry"
)

// Bug: computing BaseDelay * Multiplier^i directly overflows int64 after a
// few dozen attempts and produces a negative delay (a hot retry loop).
func TestRegressionRetryDelayDoesNotOverflowOnManyAttempts(t *testing.T) {
	p := retry.Policy{MaxAttempts: 200, BaseDelay: time.Second, Multiplier: 10, MaxDelay: time.Minute}
	for i := range 200 {
		if d := p.Delay(i); d <= 0 || d > time.Minute {
			t.Fatalf("Delay(%d) = %v", i, d)
		}
	}
}

// Bug: sleeping after the final failed attempt delays the error for no gain.
func TestRegressionRetryDoesNotSleepAfterLastAttempt(t *testing.T) {
	sleeps := 0
	p := retry.Policy{MaxAttempts: 3, BaseDelay: time.Millisecond, Multiplier: 2, MaxDelay: time.Second,
		Sleep: func(time.Duration) { sleeps++ }}
	p.Do(func(int) error { return errors.New("x") })
	if sleeps != 2 {
		t.Fatalf("sleeps = %d, want 2", sleeps)
	}
}

// Bug: a plain strings.HasPrefix routes "/usersx" to the "/users" service.
func TestRegressionGatewayPrefixMatchesOnSegmentBoundaryOnly(t *testing.T) {
	r := apigateway.NewRouter()
	r.Add("/users", "users")
	if got := r.Resolve("/usersx"); got != apigateway.NotFound {
		t.Fatalf("/usersx routed to %q", got)
	}
}

// Bug: a failed half-open trial reopened the breaker but kept the OLD
// openedAt, so the very next call was allowed through immediately.
func TestRegressionCircuitBreakerFailedTrialRestartsTimeout(t *testing.T) {
	now := time.UnixMilli(0)
	b, _ := circuitbreaker.New(1, 100*time.Millisecond, func() time.Time { return now })
	fail := func() error { return errors.New("down") }
	b.Call(fail)              // opens at t=0
	now = time.UnixMilli(500) // long after the timeout
	b.Call(fail)              // trial fails: must reopen at t=500
	now = time.UnixMilli(501)
	if err := b.Call(func() error { return nil }); !errors.Is(err, circuitbreaker.ErrOpen) {
		t.Fatalf("call 1ms after a failed trial was allowed: %v", err)
	}
}

// Bug: Clone copied the struct (sharing Sections pointers), so editing a
// document made from a template silently edited the template.
func TestRegressionPrototypeCloneDoesNotShareNestedData(t *testing.T) {
	reg := prototype.NewRegistry()
	tmpl := &prototype.Document{Title: "t"}
	tmpl.AddSection("Intro", "p1")
	reg.Register("t", tmpl)
	a, _ := reg.Create("t")
	a.Sections[0].Paragraphs[0] = "edited"
	b, _ := reg.Create("t")
	if b.Sections[0].Paragraphs[0] != "p1" {
		t.Fatal("template changed through a clone")
	}
}

// Bug: Publish held the bus lock while calling subscribers, so a subscriber
// that unsubscribed itself deadlocked the bus.
func TestRegressionObserverUnsubscribeInsideNotifyDoesNotDeadlock(t *testing.T) {
	bus := observer.NewEventBus()
	bus.Subscribe(observer.NewSubscriber("self", func(topic, _ string) { bus.Unsubscribe("self", topic) }), "t")
	done := make(chan struct{})
	go func() {
		bus.Publish("t", "m")
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("Publish deadlocked")
	}
	if bus.SubscriberCount("t") != 0 {
		t.Fatal("subscriber not removed")
	}
}

// Bug: the relay skipped a failed event and published later ones, so
// consumers saw order.created for o2 before o1.
func TestRegressionOutboxRelayKeepsOrderAfterPublishFailure(t *testing.T) {
	s := outbox.NewStore()
	s.PlaceOrder(outbox.Order{ID: "o1"})
	s.PlaceOrder(outbox.Order{ID: "o2"})
	var seen []string
	first := true
	relay := outbox.NewRelay(s, outbox.PublisherFunc(func(e outbox.Event) error {
		if first {
			first = false
			return errors.New("broker down")
		}
		seen = append(seen, e.AggregateID)
		return nil
	}))
	relay.RunOnce()
	if len(seen) != 0 {
		t.Fatalf("published %v past a failed earlier event", seen)
	}
	relay.RunOnce()
	if len(seen) != 2 || seen[0] != "o1" || seen[1] != "o2" {
		t.Fatalf("order = %v", seen)
	}
}

// Bug: a slow call that started before the breaker opened closed it again when
// it returned, and a late failure restarted the reset timeout.
func TestRegressionCircuitBreakerIgnoresLateOutcomesOfAnEarlierState(t *testing.T) {
	down := errors.New("down")
	for _, late := range []error{nil, errors.New("late failure")} {
		now := time.UnixMilli(0)
		b, _ := circuitbreaker.New(1, 100*time.Millisecond, func() time.Time { return now })
		_ = b.Call(func() error {
			_ = b.Call(func() error { return down }) // OPEN at t=0
			now = time.UnixMilli(60)
			return late
		})
		if b.State() != circuitbreaker.Open {
			t.Fatalf("late outcome %v: state = %v, want OPEN", late, b.State())
		}
		now = time.UnixMilli(100)
		if err := b.Call(func() error { return nil }); err != nil {
			t.Fatalf("late outcome %v: call 100 ms after opening: %v", late, err)
		}
	}
}

// Bug: a panic in the trial skipped the bookkeeping, so the breaker stayed
// HALF_OPEN and rejected every call from then on.
func TestRegressionCircuitBreakerPanickingTrialReopens(t *testing.T) {
	now := time.UnixMilli(0)
	b, _ := circuitbreaker.New(1, 100*time.Millisecond, func() time.Time { return now })
	_ = b.Call(func() error { return errors.New("down") })
	now = time.UnixMilli(100)
	func() {
		defer func() { _ = recover() }()
		_ = b.Call(func() error { panic("boom") })
	}()
	if b.State() != circuitbreaker.Open {
		t.Fatalf("state = %v, want OPEN", b.State())
	}
	now = time.UnixMilli(200)
	if err := b.Call(func() error { return nil }); err != nil {
		t.Fatalf("call after the reset timeout: %v", err)
	}
}

// Bug: with a MaxDelay above MaxInt64/Multiplier ("no cap") the product
// wrapped around to a negative delay before it reached the cap.
func TestRegressionRetryDelayDoesNotOverflowWithoutACap(t *testing.T) {
	p := retry.Policy{MaxAttempts: 100, BaseDelay: time.Second, Multiplier: 10, MaxDelay: math.MaxInt64}
	for i, last := 0, time.Duration(0); i < 100; i++ {
		d := p.Delay(i)
		if d < last || d <= 0 {
			t.Fatalf("Delay(%d) = %v after %v", i, d, last)
		}
		last = d
	}
}

// Bug: err.Error() became the response body, so a client could read internal
// host names.
func TestRegressionGatewayDoesNotTellClientsWhyAServiceFailed(t *testing.T) {
	r := apigateway.NewRouter()
	_ = r.Add("/", "orders")
	gw := apigateway.NewGateway(r, nil)
	gw.Register("orders", apigateway.HandlerFunc(func(apigateway.Request) (apigateway.Response, error) {
		return apigateway.Response{}, errors.New("dial tcp orders-db.internal:5432: connection refused")
	}))
	resp := gw.Handle(apigateway.Request{Method: "GET", Path: "/"})
	if resp.Status != 503 || resp.Body != "orders unavailable" {
		t.Fatalf("response = %d %q, want 503 \"orders unavailable\"", resp.Status, resp.Body)
	}
}
