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
	"strings"
	"sync"
	"sync/atomic"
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

// raceCtx is a context whose client leaves at the worst moment: Acquire asks
// for Done when it starts to wait, and by then the worker has been handed over
// and the client is gone. Both are ready, so Acquire picks either at random.
type raceCtx struct {
	context.Context
	handOver func()
}

func (c raceCtx) Done() <-chan struct{} {
	c.handOver()
	gone := make(chan struct{})
	close(gone)
	return gone
}

// Bug: when a queued request's client went away at the same moment a
// worker was handed to it, the grant was lost and the worker stayed busy
// forever. Acquire now takes the grant it raced with and releases it.
func TestRegression_CancelRaceDoesNotLeakAWorker(t *testing.T) {
	t.Run("forced", func(t *testing.T) {
		l, err := ls.NewLimiter(ls.Config{Workers: 1, MaxQueue: 1}, nil)
		if err != nil {
			t.Fatal(err)
		}
		raced := 0
		for i := 0; i < 200; i++ {
			first, err := l.Acquire(context.Background(), &ls.Request{Class: ls.Normal, Cost: 1})
			if err != nil {
				t.Fatalf("round %d: the worker of the round before is gone: %v", i, err)
			}
			p, err := l.Acquire(raceCtx{context.Background(), first.Release}, &ls.Request{Class: ls.Normal, Cost: 1})
			if p != nil {
				p.Release()
			} else if raced++; err == nil {
				t.Fatal("no permit and no error")
			}
			if s := l.Snapshot(); s.Busy != 0 || s.Queued != 0 {
				t.Fatalf("round %d leaked: busy %d queued %d", i, s.Busy, s.Queued)
			}
		}
		if raced == 0 {
			t.Fatal("the race never happened")
		}
	})
	t.Run("random", testCancelRaceRandom)
}

func testCancelRaceRandom(t *testing.T) {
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
	svc.Store().CreateOrder("anonymous", "paid-1", "sku-1", 1, 0)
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

// send runs one request against h without a network.
func send(h http.Handler, method, path, body string, headers ...string) *httptest.ResponseRecorder {
	r := httptest.NewRequest(method, path, strings.NewReader(body))
	for i := 0; i+1 < len(headers); i += 2 {
		r.Header.Set(headers[i], headers[i+1])
	}
	w := httptest.NewRecorder()
	h.ServeHTTP(w, r)
	return w
}

func noWork(context.Context, time.Duration) {}

// until polls a condition that another goroutine makes true.
func until(t *testing.T, what string, cond func() bool) {
	t.Helper()
	for deadline := time.Now().Add(10 * time.Second); !cond(); time.Sleep(time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatalf("timed out waiting for %s", what)
		}
	}
}

// Bug: the key was looked up among finished orders only. A client that
// timed out and retried while its first checkout was still running reserved
// a second time: two units reserved, one ordered. The key is now claimed
// before admission, and the retry waits for the first attempt's order.
func TestRegression_RetryWhileFirstCheckoutRunsReservesOnce(t *testing.T) {
	gate := make(chan struct{})
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, time.Millisecond),
		Work: func(context.Context, time.Duration) { <-gate }})
	var arrived atomic.Int32
	h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		arrived.Add(1)
		svc.Handler().ServeHTTP(w, r)
	})
	answers := make(chan string, 3)
	for i := 0; i < 3; i++ {
		go func() {
			w := send(h, http.MethodPost, "/checkout", `{"item":"sku-1","qty":2}`, ls.HeaderIdemKey, "k")
			answers <- strconv.Itoa(w.Code) + " " + w.Body.String()
		}()
		until(t, "the request to arrive", func() bool { return arrived.Load() == int32(i+1) })
		until(t, "the first to run", func() bool { return svc.Shards().For(0).Snapshot().Busy > 0 })
	}
	close(gate)
	replayed := 0
	for i := 0; i < 3; i++ {
		a := <-answers
		if !strings.HasPrefix(a, "200 ") || !strings.Contains(a, `"order_id":"ord-00001"`) {
			t.Fatalf("answer %s", a)
		}
		if strings.Contains(a, `"replayed":true`) {
			replayed++
		}
	}
	if res, ord, n := svc.Store().Totals(); res != 2 || ord != 2 || n != 1 || replayed != 2 {
		t.Fatalf("reserved %d ordered %d orders %d replayed %d, want 2 2 1 2", res, ord, n, replayed)
	}
}

// The other side of the claim: a first attempt that was shed or refused must
// not keep its key, or the retry could never place the order.
func TestRegression_ShedCheckoutGivesItsKeyBack(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, 10*time.Millisecond), Work: noWork,
		Stock: map[string]int{"sku-1": 1}})
	h := svc.Handler()
	for _, step := range []struct {
		body, deadline string
		code           int
	}{
		{`{"item":"sku-1"}`, "1", 503},            // doomed: 20 ms of work
		{`{"item":"sku-1","qty":2}`, "1000", 409}, // out of stock
		{`{"item":"sku-1"}`, "1000", 200},
	} {
		if w := send(h, http.MethodPost, "/checkout", step.body, ls.HeaderIdemKey, "k", ls.HeaderDeadline, step.deadline); w.Code != step.code {
			t.Fatalf("%+v: got %d %s", step, w.Code, w.Body)
		}
	}
}

// Bug: reserved + qty overflowed. With one unit reserved, the largest int
// passed the check on a stock of 10, the reserved count turned negative and
// from then on every quantity fitted.
func TestRegression_HugeQuantityDoesNotOverflowTheStock(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, time.Millisecond), Work: noWork,
		Stock: map[string]int{"sku-1": 10}})
	h := svc.Handler()
	for i, x := range []struct {
		qty  string
		code int
	}{{"1", 200}, {"9223372036854775807", 409}, {"9223372036854775808", 400}, {"10", 409}, {"9", 200}, {"1", 409}} {
		w := send(h, http.MethodPost, "/checkout", `{"item":"sku-1","qty":`+x.qty+`}`, ls.HeaderIdemKey, strconv.Itoa(i))
		if w.Code != x.code {
			t.Fatalf("step %d, qty %s: got %d %s, want %d", i, x.qty, w.Code, w.Body, x.code)
		}
	}
	if res, ord, _ := svc.Store().Totals(); res != 10 || ord != 10 {
		t.Fatalf("reserved %d ordered %d", res, ord)
	}
}

// Bug: a quantity of 0 or less was silently turned into 1 and charged.
func TestRegression_QuantityBelowOneIsRefused(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, time.Millisecond), Work: noWork})
	for _, qty := range []string{"-5", "0", "1.5", `"2"`} {
		if w := send(svc.Handler(), http.MethodPost, "/checkout", `{"item":"sku-1","qty":`+qty+`}`, ls.HeaderIdemKey, "k"+qty); w.Code != 400 {
			t.Errorf("qty %s: got %d %s", qty, w.Code, w.Body)
		}
	}
	if _, _, n := svc.Store().Totals(); n != 0 {
		t.Fatalf("%d orders were made", n)
	}
}

// Bug: an idempotency key was global and tied to nothing. The same key with
// another item got the old order back (and no new order was made), and
// another tenant that chose the same key was shown the first tenant's order.
func TestRegression_IdempotencyKeyBelongsToOneTenantAndOneOrder(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, time.Millisecond), Work: noWork})
	do := func(tenant, body string) *httptest.ResponseRecorder {
		return send(svc.Handler(), http.MethodPost, "/checkout", body, ls.HeaderIdemKey, "k", ls.HeaderTenant, tenant)
	}
	if w := do("a", `{"item":"sku-1","qty":1}`); w.Code != 200 {
		t.Fatalf("first: %d %s", w.Code, w.Body)
	}
	if w := do("a", `{"item":"sku-9","qty":7}`); w.Code != 422 {
		t.Fatalf("same key, other order: %d %s", w.Code, w.Body)
	}
	if w := do("b", `{"item":"sku-9","qty":7}`); w.Code != 200 || !strings.Contains(w.Body.String(), `"item":"sku-9","qty":7`) {
		t.Fatalf("another tenant: %d %s", w.Code, w.Body)
	}
	if w := do("a", `{"item":"sku-1","qty":1}`); w.Code != 200 || !strings.Contains(w.Body.String(), `"replayed":true`) {
		t.Fatalf("replay: %d %s", w.Code, w.Body)
	}
}

// Bug: a very large X-Deadline-Ms ("no deadline") overflowed into the past,
// so an idle server refused the request with reason deadline.
func TestRegression_HugeDeadlineIsNotInThePast(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, time.Millisecond), Work: noWork})
	for value, code := range map[string]int{"9223372036855": 200, "9223372036854775807": 200, "1e400": 200, "Inf": 200, "NaN": 200,
		"abc": 200, "1000": 200, "0": 503, "-1": 503, "-1e30": 503} {
		if w := send(svc.Handler(), http.MethodGet, "/browse/sku-1", "", ls.HeaderDeadline, value); w.Code != code {
			t.Errorf("X-Deadline-Ms: %s: got %d, want %d", value, w.Code, code)
		}
	}
}

// Bug: a request that no server could finish in time (its own deadline is
// shorter than its work) counted as shedding, so one caller with a bad
// timeout took an idle node out of the load balancer.
func TestRegression_DoomedRequestsDoNotTurnAnIdleNodeUnready(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, 5*time.Millisecond), Work: noWork,
		Clock: ls.NewManualClock(ls.Epoch)})
	for i := 0; i < 50; i++ {
		if w := send(svc.Handler(), http.MethodGet, "/browse/sku-1", "", ls.HeaderDeadline, "1"); w.Code != 503 {
			t.Fatalf("got %d", w.Code)
		}
	}
	if w := send(svc.Handler(), http.MethodGet, "/ready", ""); w.Code != 200 {
		t.Fatalf("/ready on an idle node: %d %s", w.Code, w.Body)
	}
}

// Bug: the sweep stopped at the first request that had not expired. Behind
// one patient request the queue filled with requests that could no longer
// finish, and new ones were refused with concurrency_limit.
func TestRegression_ExpiredRequestsBehindAPatientOneAreDropped(t *testing.T) {
	c := ls.MustCore(ls.Config{Workers: 1, MaxQueue: 4, Deadlines: true, CostUnit: 10 * time.Millisecond})
	busy := &ls.Request{ID: "busy", Cost: 1}
	c.Arrive(busy, at(0))
	patient := &ls.Request{ID: "patient", Cost: 1}
	c.Arrive(patient, at(0))
	for _, deadline := range []float64{70, 50, 60} {
		c.Arrive(&ls.Request{ID: "short", Cost: 1, Deadline: at(deadline)}, at(0))
	}
	a := c.Arrive(&ls.Request{ID: "new", Cost: 1, Deadline: at(5000)}, at(55))
	if a.Decision != ls.Queued || len(a.Dropped) != 2 || a.Dropped[0].Reason != ls.ReasonDeadline {
		t.Fatalf("at 55 ms: %v %s, dropped %d (want queued, the two that had to start by 50 ms dropped)", a.Decision, a.Reason, len(a.Dropped))
	}
	next, dropped := c.Release(busy, at(100))
	if next != patient || len(dropped) != 1 || c.Queued() != 1 {
		t.Fatalf("at 100 ms: next %v, dropped %d, queued %d", next, len(dropped), c.Queued())
	}
}

// Bug: the client always sent its own timeout as the deadline, also when
// its caller had less time left, so the server worked for a caller that was
// gone; and a timeout below 1 ms was sent as 0, "already too late".
func TestRegression_ClientSendsWhatItsCallerHasLeft(t *testing.T) {
	var got atomic.Value
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { got.Store(r.Header.Get(ls.HeaderDeadline)) }))
	defer srv.Close()
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	c := &ls.Client{Base: srv.URL, Timeout: time.Hour}
	c.Do(ctx, http.MethodGet, "/", nil, "", "")
	if ms, err := strconv.Atoi(got.Load().(string)); err != nil || ms < 1 || ms > 60_000 {
		t.Fatalf("the caller has at most 60000 ms left, sent %v", got.Load())
	}
	// The attempt itself may be too short to arrive, so look at what is sent.
	var sent string
	c = &ls.Client{Base: srv.URL, Timeout: 900 * time.Microsecond, HTTP: &http.Client{Transport: roundTrip(func(r *http.Request) (*http.Response, error) {
		sent = r.Header.Get(ls.HeaderDeadline)
		return nil, errors.New("not sent")
	})}}
	c.Do(context.Background(), http.MethodGet, "/", nil, "", "")
	if sent != "1" {
		t.Fatalf("a timeout of 0.9 ms was sent as %q", sent)
	}
}

type roundTrip func(*http.Request) (*http.Response, error)

func (f roundTrip) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

// stuckWriter is a client that stops reading at the text at.
type stuckWriter struct {
	*httptest.ResponseRecorder
	at              string
	writing, resume chan struct{}
	once            sync.Once
}

func newStuckWriter(at string) *stuckWriter {
	return &stuckWriter{at: at, ResponseRecorder: httptest.NewRecorder(), writing: make(chan struct{}), resume: make(chan struct{})}
}

func (s *stuckWriter) Write(p []byte) (int, error) {
	if strings.Contains(string(p), s.at) {
		s.once.Do(func() { close(s.writing) })
		<-s.resume
	}
	return s.ResponseRecorder.Write(p)
}

// Bug: each metric held its lock while it was written to the network, so a
// scraper that did not read its answer stopped every request of the node.
func TestRegression_SlowScrapeDoesNotStopRequests(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 4, time.Millisecond), Work: noWork})
	w := newStuckWriter("TYPE http_requests_total")
	scraped := make(chan struct{})
	go func() {
		svc.Handler().ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/metrics", nil))
		close(scraped)
	}()
	<-w.writing
	served := make(chan int, 1)
	go func() {
		send(svc.Handler(), http.MethodGet, "/browse/sku-1", "", ls.HeaderDeadline, "0") // shed
		send(svc.Handler(), http.MethodPost, "/checkout", `{"item":"sku-1"}`, ls.HeaderIdemKey, "k")
		served <- send(svc.Handler(), http.MethodGet, "/browse/sku-1", "").Code
	}()
	select {
	case code := <-served:
		if code != 200 {
			t.Errorf("browse during a slow scrape: %d", code)
		}
	case <-time.After(5 * time.Second):
		t.Error("a request waited for the slow scraper")
	}
	close(w.resume)
	<-scraped
}

// Bug: the worker was released only after the answer had been written, so a
// client that did not read a long answer kept it.
func TestRegression_SlowReaderDoesNotHoldAWorker(t *testing.T) {
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.Config{Workers: 1, MaxQueue: 0}, Work: noWork})
	w := newStuckWriter("lamp")
	done := make(chan struct{})
	go func() {
		svc.Handler().ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/search?q=lamp", nil))
		close(done)
	}()
	<-w.writing
	if r := send(svc.Handler(), http.MethodGet, "/browse/sku-1", ""); r.Code != 200 {
		t.Errorf("the only worker is still held by the slow reader: %d %s", r.Code, r.Body)
	}
	close(w.resume)
	<-done
}

// Bug: a panic in the work closed the connection without an answer, a log
// line or a count, and a checkout that panicked between its writes left its
// units reserved.
func TestRegression_PanicIsAnsweredAndGivesEverythingBack(t *testing.T) {
	calls := 0
	svc, _ := ls.NewService(ls.ServiceConfig{Shed: ls.Config{Workers: 1, MaxQueue: 0},
		Work: func(context.Context, time.Duration) {
			if calls++; calls == 2 { // after the reservation
				panic("boom")
			}
		}})
	defer func() {
		if v := recover(); v != nil {
			t.Fatalf("the panic reached the server: %v", v)
		}
	}()
	first := send(svc.Handler(), http.MethodPost, "/checkout", `{"item":"sku-1"}`, ls.HeaderIdemKey, "k")
	if res, _, _ := svc.Store().Totals(); first.Code != 500 || res != 0 {
		t.Fatalf("got %d %s, %d units still reserved", first.Code, first.Body, res)
	}
	if n := svc.Metrics().Requests.Value("checkout", "500"); n != 1 {
		t.Fatalf("http_requests_total counts %v answers with 500", n)
	}
	if w := send(svc.Handler(), http.MethodPost, "/checkout", `{"item":"sku-1"}`, ls.HeaderIdemKey, "k"); w.Code != 200 {
		t.Fatalf("the retry after a panic: %d %s", w.Code, w.Body)
	}
}
