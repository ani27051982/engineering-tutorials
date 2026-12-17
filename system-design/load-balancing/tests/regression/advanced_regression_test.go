//go:build regression

// Named bug regressions for the advanced parts of the lesson. Each test
// name says the bug it guards against.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"errors"
	"io"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	lb "tutorials/system-design/load-balancing"
	"tutorials/system-design/load-balancing/internal/sim"
)

type countingBackend struct {
	mu     sync.Mutex
	hits   int
	bodies []string
}

func (c *countingBackend) handler(status int) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		c.mu.Lock()
		c.hits++
		c.bodies = append(c.bodies, string(body))
		c.mu.Unlock()
		w.WriteHeader(status)
		_, _ = io.WriteString(w, "status "+http.StatusText(status))
	}
}

func twoBackends(t *testing.T, statusA, statusB int) (*lb.Backend, *lb.Backend, *countingBackend, *countingBackend) {
	t.Helper()
	ca, cb := &countingBackend{}, &countingBackend{}
	sa := httptest.NewServer(ca.handler(statusA))
	sb := httptest.NewServer(cb.handler(statusB))
	t.Cleanup(sa.Close)
	t.Cleanup(sb.Close)
	a, _ := lb.NewHTTPBackend("a", 1, sa.URL)
	b, _ := lb.NewHTTPBackend("b", 1, sb.URL)
	return a, b, ca, cb
}

// Bug: the proxy retried every failed request, including a POST to
// /payments whose first attempt had already charged the card before the
// backend crashed: the customer was charged twice.
func TestRegression_PostWithoutIdempotencyKeyIsNeverRetried(t *testing.T) {
	a, b, ca, cb := twoBackends(t, 503, 200)
	p, _ := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewRoundRobin(a, b), Backends: []*lb.Backend{a, b},
		Retry: &lb.RetryPolicy{MaxAttempts: 3}})
	front := httptest.NewServer(p)
	defer front.Close()
	resp, err := http.Post(front.URL+"/payments", "application/json", strings.NewReader(`{"amount":100}`))
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 503 || ca.hits != 1 || cb.hits != 0 {
		t.Fatalf("status %d, a=%d b=%d: a non-idempotent request was retried", resp.StatusCode, ca.hits, cb.hits)
	}
}

// Bug: the first attempt consumed the request body, so the retry was sent
// with an empty body and the second backend saw an empty PUT.
func TestRegression_RetryResendsTheRequestBody(t *testing.T) {
	a, b, _, cb := twoBackends(t, 502, 200)
	p, _ := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewRoundRobin(a, b), Backends: []*lb.Backend{a, b},
		Retry: &lb.RetryPolicy{MaxAttempts: 2}})
	front := httptest.NewServer(p)
	defer front.Close()
	req, _ := http.NewRequest(http.MethodPut, front.URL+"/profile", strings.NewReader(`{"name":"Ada"}`))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 200 || len(cb.bodies) != 1 || cb.bodies[0] != `{"name":"Ada"}` {
		t.Fatalf("status %d, retried body %q", resp.StatusCode, cb.bodies)
	}
}

// Bug: the failed attempt's headers and body were written to the client
// before the retry, so the client got "502 ... 200" glued together.
func TestRegression_FailedAttemptDoesNotLeakIntoTheResponse(t *testing.T) {
	a, b, _, _ := twoBackends(t, 503, 200)
	p, _ := lb.NewProxy(lb.ProxyConfig{Strategy: lb.NewRoundRobin(a, b), Backends: []*lb.Backend{a, b},
		Retry: &lb.RetryPolicy{MaxAttempts: 2}})
	rec := httptest.NewRecorder()
	p.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/", nil))
	if rec.Code != 200 || rec.Body.String() != "status OK" {
		t.Fatalf("code %d body %q", rec.Code, rec.Body.String())
	}
}

// Bug: the retry budget kept a float balance; ten deposits of 0.2 added
// up to 1.9999999999999998, so the second retry was denied.
func TestRegression_RetryBudgetFloatDriftLostARetry(t *testing.T) {
	r := lb.NewRetryBudget(0.2, 0, 10, func() time.Time { return time.Unix(0, 0) })
	for i := 0; i < 10; i++ {
		r.Deposit()
	}
	if !r.TryWithdraw() || !r.TryWithdraw() || r.TryWithdraw() {
		t.Fatal("10 requests at 20% must allow exactly 2 retries")
	}
}

// Bug: membership updates were applied in arrival order. A delayed update
// (version 1, still listing b) arrived after version 2 (b removed) and
// put the decommissioned backend back into rotation.
func TestRegression_StaleConfigUpdateResurrectedRemovedBackend(t *testing.T) {
	a, b := lb.NewBackend("a", 1), lb.NewBackend("b", 1)
	p := lb.NewPool(lb.PoolConfig{}, nil)
	p.Apply(2, []*lb.Backend{a})
	p.Apply(1, []*lb.Backend{a, b})
	if p.Admits(b) {
		t.Fatal("stale version 1 resurrected b")
	}
}

// Bug: during a shared-dependency outage every backend failed at once and
// outlier detection ejected all of them, turning a partial outage into a
// total one (503 for every request).
func TestRegression_OutlierDetectionNeverEjectsTheWholePool(t *testing.T) {
	bs := []*lb.Backend{lb.NewBackend("a", 1), lb.NewBackend("b", 1), lb.NewBackend("c", 1), lb.NewBackend("d", 1)}
	cfg := lb.DefaultOutlierConfig()
	cfg.MaxEjectionPercent = 50
	o := lb.NewOutlierDetector(cfg, func() time.Time { return time.Unix(0, 0) }, bs...)
	for i := 0; i < 10; i++ {
		for _, b := range bs {
			o.Record(b, false)
		}
	}
	if n := len(o.Ejected()); n != 2 {
		t.Fatalf("%d of 4 ejected with a 50%% cap", n)
	}
}

// Bug: the ejection multiplier decayed in the same interval sweep in which
// the ejection ended, so a backend that failed again right after coming
// back always got the base ejection time and flapped in and out forever.
func TestRegression_OutlierMultiplierNotForgivenAtExpiry(t *testing.T) {
	now := time.Unix(0, 0)
	a := lb.NewBackend("a", 1)
	cfg := lb.DefaultOutlierConfig()
	cfg.Consecutive5xx = 1
	o := lb.NewOutlierDetector(cfg, func() time.Time { return now }, a)
	o.Record(a, false) // ejected for 30 s; 30 s is also an interval boundary
	now = now.Add(30 * time.Second)
	o.Alive(a)
	if e := o.Record(a, false); e == nil || e.Multiple != 2 {
		t.Fatalf("second ejection should double: %+v", e)
	}
}

// Bug: every proxy instance started its health checks at boot and used a
// fixed interval, so after a fleet-wide deploy all instances probed every
// backend in the same millisecond, forever.
func TestRegression_ActiveHealthProbesAreNotSynchronised(t *testing.T) {
	now := time.Unix(0, 0)
	var times []time.Time
	for proxy := 0; proxy < 20; proxy++ {
		b := lb.NewBackend("shared", 1)
		a := lb.NewActiveHealth(lb.ActiveHealthConfig{Interval: 5 * time.Second, Jitter: 0.1},
			func(context.Context, *lb.Backend) error { return errors.New("x") }, func() time.Time { return now },
			rand.New(rand.NewPCG(uint64(proxy), 1)), b)
		times = append(times, a.NextProbe(b))
	}
	if n := lb.DistinctProbeMillis(times, 5*time.Second); n < 15 {
		t.Fatalf("20 proxies booted together probe at only %d distinct offsets", n)
	}
}

// Bug (design): least connections sent most traffic to the backend that
// failed fastest, because a backend answering 503 in 2 ms always has the
// fewest connections. Outlier ejection is the fix; this pins both facts
// with the load-test simulation.
func TestRegression_FastFailingBackendBlackHole(t *testing.T) {
	cfgs := sim.StrategyComparison()
	lc, ej := sim.Run(cfgs[1]), sim.Run(cfgs[3])
	for _, n := range []string{"n1", "n2", "n3", "n4"} {
		if lc.ByBackend["flaky"] <= lc.ByBackend[n] {
			t.Fatalf("expected least connections to over-send to the flaky backend: %v", lc.ByBackend)
		}
	}
	if ej.ErrorRatePct >= 1 || lc.ErrorRatePct < 10 {
		t.Fatalf("error rate: least connections %.2f%%, P2C + outlier ejection %.2f%%", lc.ErrorRatePct, ej.ErrorRatePct)
	}
}

// Bug: retries without a budget during an overload nearly doubled the load
// on backends that were failing because of load.
func TestRegression_RetryBudgetStopsRetryStorm(t *testing.T) {
	cfgs := sim.RetryComparison()
	storm, budget := sim.Run(cfgs[4]), sim.Run(cfgs[5])
	if storm.Amplification < 1.8 || budget.Amplification > 1.21 {
		t.Fatalf("attempts per request: no budget %.3f, 20%% budget %.3f", storm.Amplification, budget.Amplification)
	}
}
