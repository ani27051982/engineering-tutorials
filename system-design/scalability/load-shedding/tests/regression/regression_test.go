//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the load-test simulations) and the named bug regressions of the
// load-shedding lesson. Each regression is named after the bug it keeps
// fixed. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"math/rand/v2"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strconv"
	"sync"
	"testing"
	"time"

	ls "tutorials/system-design/scalability/load-shedding"
	"tutorials/system-design/scalability/load-shedding/internal/scenarios"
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

func at(ms float64) time.Time { return ls.Epoch.Add(time.Duration(ms * float64(time.Millisecond))) }

// Bug: the adaptive throttle counted a request when it was sent, so every
// request still in flight looked like one the backend had not accepted. 32
// callers starting at once against a healthy backend saw 32 requests and
// 0 accepts, a 97% local rejection probability, and throttled themselves
// to a standstill. A sent request is now counted when its answer arrives.
func TestRegression_InFlightRequestsDoNotLookRejectedAtStartup(t *testing.T) {
	th := ls.NewThrottle(2, 10*time.Second, 10, ls.NewManualClock(ls.Epoch), 1)
	for i := 0; i < 32; i++ {
		if !th.Allow() {
			t.Fatalf("request %d of a cold start was throttled locally", i)
		}
	}
	if p := th.Probability(); p != 0 {
		t.Fatalf("probability %v with 32 requests in flight and no answers yet", p)
	}
	for i := 0; i < 32; i++ {
		th.Done(true)
	}
	if req, acc, local := th.Totals(); req != 32 || acc != 32 || local != 0 {
		t.Fatalf("totals %v %v %v", req, acc, local)
	}
}

// Bug: the checkout re-checked the deadline between its two writes and
// shed there. The reservation stayed, no order existed, and the client's
// retry reserved a second unit: one unit leaked per shed checkout. Shedding
// now happens only at admission, before the first write.
func TestRegression_ShedBetweenCheckoutWritesLeaksReservation(t *testing.T) {
	run := func(bug bool) (status int, reserved, ordered int, partial float64) {
		clock := ls.NewManualClock(ls.Epoch)
		svc, err := ls.NewService(ls.ServiceConfig{
			Shed:  ls.MustPreset(ls.StrategyPriority, 4, 10*time.Millisecond),
			Clock: clock, Stock: map[string]int{"sku-1": 10}, BugShedBetweenWrites: bug,
			Work: func(_ context.Context, d time.Duration) { clock.Advance(2 * d) }, // slower than estimated
		})
		if err != nil {
			t.Fatal(err)
		}
		for i, deadline := range []int{25, 1000} {
			req := httptest.NewRequest(http.MethodPost, "/checkout", bytes.NewBufferString(`{"item":"sku-1","qty":1}`))
			req.Header.Set(ls.HeaderIdemKey, "key-1")
			req.Header.Set(ls.HeaderDeadline, strconv.Itoa(deadline))
			rec := httptest.NewRecorder()
			svc.Handler().ServeHTTP(rec, req)
			if i == 0 {
				status = rec.Code
			}
		}
		reserved, ordered, _ = svc.Store().Totals()
		return status, reserved, ordered, svc.Metrics().Partial.Total()
	}
	if status, res, ord, partial := run(true); status != 503 || res != 2 || ord != 1 || partial != 1 {
		t.Fatalf("the demonstrated bug should leak one unit: status %d reserved %d ordered %d partial %v", status, res, ord, partial)
	}
	if status, res, ord, partial := run(false); status != 200 || res != 1 || ord != 1 || partial != 0 {
		t.Fatalf("fixed: status %d reserved %d ordered %d partial %v", status, res, ord, partial)
	}
}

// Bug: with adaptive LIFO the newest request is served while the queue
// stands, so the oldest ones at the front were never looked at again and
// sat there (holding queue slots and tenant shares) until the queue fully
// drained. Every arrival and release now sweeps expired requests from the
// front first.
func TestRegression_LIFOQueueFrontIsSweptOfExpiredRequests(t *testing.T) {
	c := ls.MustCore(ls.Config{Workers: 1, MaxQueue: 10, CoDel: true, AdaptiveLIFO: true,
		Target: 5 * time.Millisecond, Interval: 100 * time.Millisecond})
	c.Arrive(&ls.Request{ID: "busy", Class: ls.Normal, Cost: 1}, at(0))
	old := &ls.Request{ID: "old", Class: ls.Normal, Cost: 1}
	c.Arrive(old, at(1))
	a := c.Arrive(&ls.Request{ID: "young", Class: ls.Normal, Cost: 1}, at(200)) // standing: max wait 5 ms
	if len(a.Dropped) != 1 || a.Dropped[0].Req != old || a.Dropped[0].Reason != ls.ReasonQueueTimeout {
		t.Fatalf("the expired front was not swept: %+v", a.Dropped)
	}
	if c.Queued() != 1 {
		t.Fatalf("queued %d, want only the young request", c.Queued())
	}
}

// Bug: a retried checkout was demoted to the Retry class like any other
// retry, so under overload it was the first thing shed, although it is
// the most valuable request and is safe to retry (idempotency key).
func TestRegression_RetriedCheckoutKeepsCriticalClass(t *testing.T) {
	if got := ls.ClassForAttempt(ls.Critical, 3); got != ls.Critical {
		t.Fatalf("retried checkout class %v", got)
	}
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, time.Millisecond),
		Work: func(context.Context, time.Duration) {}})
	req := httptest.NewRequest(http.MethodPost, "/checkout", bytes.NewBufferString(`{"item":"sku-1"}`))
	req.Header.Set(ls.HeaderIdemKey, "k")
	req.Header.Set(ls.HeaderAttempt, "2")
	rec := httptest.NewRecorder()
	svc.Handler().ServeHTTP(rec, req)
	if rec.Header().Get("X-Class") != "critical" {
		t.Fatalf("class %q", rec.Header().Get("X-Class"))
	}
}

// Bug: the retry budget compared a float token count with 1, and ten
// deposits of 0.1 add up to 0.9999999999999999, so a 10% budget granted a
// retry only after 11 first attempts.
func TestRegression_RetryBudgetTenDepositsOfOneTenthEarnOneRetry(t *testing.T) {
	b := ls.NewRetryBudget(0.1, 1)
	if !b.TryRetry() {
		t.Fatal("a full budget grants one retry")
	}
	for i := 0; i < 10; i++ {
		b.OnFirstAttempt()
	}
	if !b.TryRetry() {
		t.Fatal("ten first attempts at ratio 0.1 must earn one retry")
	}
	if tokens, _, _ := b.Stats(); tokens < 0 {
		t.Fatalf("tokens went negative: %v", tokens)
	}
}

// Bug: when a queued request's client went away at the same moment a
// worker was handed to it, the grant was lost and the worker stayed busy
// forever. Acquire now takes the grant it raced with and releases it.
func TestRegression_CancelRaceDoesNotLeakAWorker(t *testing.T) {
	l, err := ls.NewLimiter(ls.Config{Workers: 2, MaxQueue: 4}, nil)
	if err != nil {
		t.Fatal(err)
	}
	var wg sync.WaitGroup
	for g := 0; g < 8; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			rng := rand.New(rand.NewPCG(uint64(g), 7))
			for i := 0; i < 300; i++ {
				ctx, cancel := context.WithCancel(context.Background())
				if rng.IntN(2) == 0 {
					cancel() // the client is already gone, or goes while queued
				} else {
					go cancel()
				}
				p, err := l.Acquire(ctx, &ls.Request{ID: "r", Class: ls.Normal, Cost: 1})
				var se *ls.ShedError
				if err != nil && !errors.As(err, &se) {
					t.Errorf("unexpected error %v", err)
				}
				if p != nil {
					p.Release()
				}
				cancel()
			}
		}(g)
	}
	wg.Wait()
	if s := l.Snapshot(); s.Busy != 0 || s.Queued != 0 {
		t.Fatalf("leaked: busy %d queued %d", s.Busy, s.Queued)
	}
	c := l.Counters()
	var arrived, started uint64
	for i := range c.Arrived {
		arrived += c.Arrived[i]
		started += c.Started[i]
	}
	if arrived != 2400 || started+c.ShedTotal() != arrived {
		t.Fatalf("arrived %d started %d shed %d", arrived, started, c.ShedTotal())
	}
}

// Bug: a retried checkout whose order already existed went through
// admission again; under overload the replay was shed and the client was
// told its paid order failed. A replay is a map lookup and is answered
// without taking a worker.
func TestRegression_ReplayedCheckoutIsAnsweredWhileWorkersAreFull(t *testing.T) {
	gate := make(chan struct{})
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.Config{Workers: 1, MaxQueue: 0},
		Work: func(ctx context.Context, _ time.Duration) { <-gate }})
	svc.Store().CreateOrder("paid-1", "sku-1", 1, 0)
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	defer close(gate)
	done := make(chan struct{})
	go func() {
		resp, err := http.Get(srv.URL + "/browse/sku-1")
		if err == nil {
			resp.Body.Close()
		}
		close(done)
	}()
	for svc.Shards().For(0).Snapshot().Busy != 1 {
		time.Sleep(time.Millisecond)
	}
	req, _ := http.NewRequest(http.MethodPost, srv.URL+"/checkout", bytes.NewBufferString(`{"item":"sku-1"}`))
	req.Header.Set(ls.HeaderIdemKey, "paid-1")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	var body map[string]any
	_ = json.NewDecoder(resp.Body).Decode(&body)
	resp.Body.Close()
	if resp.StatusCode != 200 || body["replayed"] != true {
		t.Fatalf("replay under full load: %d %v", resp.StatusCode, body)
	}
}
