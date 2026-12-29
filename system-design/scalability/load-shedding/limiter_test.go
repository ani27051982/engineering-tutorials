// Unit tests for the concurrent Limiter, the sharded limiters, the checkout
// store, the HTTP service (through httptest recorders) and the client.
// Work is gated by channels, never by sleeps, so every test is exact.
//
// Author: Animesh Kumar Dubey

package shedding

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func shedReason(err error) Reason {
	var se *ShedError
	if errors.As(err, &se) {
		return se.Reason
	}
	return ""
}

func TestLimiterAdmitQueueReject(t *testing.T) {
	l, err := NewLimiter(Config{Workers: 1, MaxQueue: 1}, NewManualClock(Epoch))
	if err != nil {
		t.Fatal(err)
	}
	p1, err := l.Acquire(context.Background(), req("a", Normal, 1))
	if err != nil {
		t.Fatal(err)
	}
	got := make(chan error, 1)
	go func() {
		p, err := l.Acquire(context.Background(), req("b", Normal, 1))
		if err == nil {
			p.Release()
		}
		got <- err
	}()
	waitFor(t, func() bool { return l.Snapshot().Queued == 1 })
	if _, err := l.Acquire(context.Background(), req("c", Normal, 1)); shedReason(err) != ReasonConcurrency {
		t.Fatalf("third request: %v", err)
	}
	p1.Release()
	p1.Release() // a second release is ignored
	if err := <-got; err != nil {
		t.Fatalf("queued request: %v", err)
	}
	if s := l.Snapshot(); s.Busy != 0 || s.Queued != 0 {
		t.Fatalf("snapshot %+v", s)
	}
}

func TestLimiterCancelWhileQueued(t *testing.T) {
	l, _ := NewLimiter(Config{Workers: 1, MaxQueue: 1}, NewManualClock(Epoch))
	p, _ := l.Acquire(context.Background(), req("a", Normal, 1))
	ctx, cancel := context.WithCancel(context.Background())
	got := make(chan error, 1)
	go func() {
		_, err := l.Acquire(ctx, req("b", Normal, 1))
		got <- err
	}()
	waitFor(t, func() bool { return l.Snapshot().Queued == 1 })
	cancel()
	if err := <-got; shedReason(err) != ReasonCancelled {
		t.Fatalf("got %v", err)
	}
	p.Release()
	if c := l.Counters(); c.Shed[Normal][ReasonCancelled] != 1 || l.Snapshot().Busy != 0 {
		t.Fatalf("counters %+v snapshot %+v", c, l.Snapshot())
	}
}

func TestLimiterWakesDroppedWaiterWithReason(t *testing.T) {
	clock := NewManualClock(Epoch)
	l, _ := NewLimiter(Config{Workers: 1, MaxQueue: 2, Deadlines: true, CostUnit: 10 * time.Millisecond}, clock)
	p, _ := l.Acquire(context.Background(), req("a", Normal, 1))
	r := req("b", Normal, 1)
	r.Deadline = clock.Now().Add(20 * time.Millisecond)
	got := make(chan error, 1)
	go func() {
		_, err := l.Acquire(context.Background(), r)
		got <- err
	}()
	waitFor(t, func() bool { return l.Snapshot().Queued == 1 })
	clock.Advance(15 * time.Millisecond)
	p.Release()
	if err := <-got; shedReason(err) != ReasonDeadline {
		t.Fatalf("got %v", err)
	}
}

func TestShardedSplitsCapacity(t *testing.T) {
	s, err := NewSharded(Config{Workers: 8, MaxQueue: 8}, 4, true, nil)
	if err != nil {
		t.Fatal(err)
	}
	if len(s.Limiters()) != 4 || !s.PerShard() {
		t.Fatal("want 4 limiters")
	}
	if snap := s.For(5).Snapshot(); snap.Workers != 2 || snap.Capacity != 4 {
		t.Fatalf("per-shard snapshot %+v", snap)
	}
	if s.For(1) != s.For(5) || s.For(-3) != s.For(1) {
		t.Fatal("shard routing must wrap")
	}
	for _, c := range []struct{ shards, workers, slots int }{{3, 8, 40}, {5, 8, 40}, {16, 16, 48}} {
		s, _ := NewSharded(Config{Workers: 8, MaxQueue: 32}, c.shards, true, nil)
		workers, slots := 0, 0
		for _, l := range s.Limiters() {
			workers += l.Snapshot().Workers
			slots += l.Snapshot().Capacity
		}
		if workers != c.workers || slots != c.slots {
			t.Fatalf("8 workers and 32 queue places over %d shards: %d workers and %d slots, want %d and %d", c.shards, workers, slots, c.workers, c.slots)
		}
	}
	if _, err := NewSharded(Config{Workers: 0, MaxQueue: 8}, 4, true, nil); err == nil {
		t.Fatal("no workers accepted")
	}
	g, _ := NewSharded(Config{Workers: 8, MaxQueue: 8}, 4, false, nil)
	if len(g.Limiters()) != 1 || g.For(3) != g.For(0) {
		t.Fatal("global mode has one limiter")
	}
}

func TestStoreIsIdempotentPerKey(t *testing.T) {
	s := NewStore(map[string]int{"sku-1": 2})
	if err := s.Reserve("sku-1", 2); err != nil {
		t.Fatal(err)
	}
	if err := s.Reserve("sku-1", 1); !errors.Is(err, ErrOutOfStock) {
		t.Fatalf("got %v", err)
	}
	if err := s.Reserve("sku-1", 0); err == nil {
		t.Fatal("qty 0 accepted")
	}
	o1 := s.CreateOrder("t1", "k1", "sku-1", 2, 0)
	o2 := s.CreateOrder("t1", "k1", "sku-1", 2, 0)
	if o1 != o2 {
		t.Fatalf("same key gave two orders: %v %v", o1, o2)
	}
	if res, ord, n := s.Totals(); res != 2 || ord != 2 || n != 1 {
		t.Fatalf("totals %d %d %d", res, ord, n)
	}
	s.Unreserve("sku-1", 5)
	if res, _, _ := s.Totals(); res != 0 {
		t.Fatalf("unreserve went negative: %d", res)
	}
	if got := s.Orders(); len(got) != 1 || got[0].ID != "ord-00001" {
		t.Fatalf("orders %v", got)
	}
}

func TestOrdersAreSortedByNumber(t *testing.T) {
	s := NewStore(nil)
	s.seq = 99_998
	for _, k := range []string{"a", "b", "c"} {
		s.CreateOrder("t1", k, "sku-1", 1, 0)
	}
	if got := s.Orders(); got[0].ID != "ord-99999" || got[1].ID != "ord-100000" || got[2].ID != "ord-100001" {
		t.Fatalf("order %v", got)
	}
}

func TestClaimWaitsForTheFirstAttempt(t *testing.T) {
	s := NewStore(map[string]int{"sku-1": 10})
	bg := context.Background()
	if _, done, err := s.Claim(bg, "t1", "k", "sku-1", 1); done || err != nil {
		t.Fatalf("first claim: %v %v", done, err)
	}
	if _, _, err := s.Claim(bg, "t1", "k", "sku-2", 1); !errors.Is(err, ErrKeyReused) {
		t.Fatalf("another item while the first runs: %v", err)
	}
	waiting := func() int {
		s.mu.Lock()
		defer s.mu.Unlock()
		if c := s.claims[orderKey{"t1", "k"}]; c != nil {
			return c.waiting
		}
		return 0
	}
	type result struct {
		done bool
		err  error
	}
	got := make(chan result, maxKeyWaiters+1)
	ctx, cancel := context.WithCancel(bg)
	wait := func(ctx context.Context) {
		_, done, err := s.Claim(ctx, "t1", "k", "sku-1", 1)
		got <- result{done, err}
	}
	go wait(ctx)
	waitFor(t, func() bool { return waiting() == 1 })
	cancel() // a client that leaves frees its place
	if r := <-got; !errors.Is(r.err, context.Canceled) || waiting() != 0 {
		t.Fatalf("left while waiting: %+v, still waiting %d", r, waiting())
	}
	for i := 0; i < maxKeyWaiters; i++ {
		go wait(bg)
	}
	waitFor(t, func() bool { return waiting() == maxKeyWaiters })
	if _, _, err := s.Claim(bg, "t1", "k", "sku-1", 1); !errors.Is(err, ErrKeyBusy) {
		t.Fatalf("one more than %d waiting: %v", maxKeyWaiters, err)
	}
	s.EndClaim("t1", "k") // the first attempt was shed: one of them takes over
	owner := <-got
	if owner.done || owner.err != nil {
		t.Fatalf("new owner: %+v", owner)
	}
	s.CreateOrder("t1", "k", "sku-1", 1, 0)
	s.EndClaim("t1", "k")
	for i := 1; i < maxKeyWaiters; i++ {
		if r := <-got; !r.done || r.err != nil {
			t.Fatalf("a request that waited should get the order: %+v", r)
		}
	}
	if len(s.claims) != 0 {
		t.Fatalf("%d claims left", len(s.claims))
	}
}

// A checkout request that waits for a running one with the same key is not
// allowed to pile up or to outlive its client.
func TestServiceBoundsRequestsThatShareAKey(t *testing.T) {
	g := newGate()
	svc, _ := NewService(ServiceConfig{Shed: Config{Workers: 2, MaxQueue: 0}, Work: g.work})
	h := svc.Handler()
	do := func(ctx context.Context) *httptest.ResponseRecorder {
		r := httptest.NewRequest("POST", "/checkout", strings.NewReader(`{"item":"sku-1"}`)).WithContext(ctx)
		r.Header.Set(HeaderIdemKey, "k")
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	answers := make(chan int, maxKeyWaiters+1)
	go func() { answers <- do(context.Background()).Code }()
	waitFor(t, func() bool { return svc.Shards().For(0).Snapshot().Busy == 1 })
	gone, cancel := context.WithCancel(context.Background())
	cancel()
	if w := do(gone); w.Header().Get(HeaderShedReason) != string(ReasonCancelled) {
		t.Fatalf("client left: %d %v", w.Code, w.Header())
	}
	for i := 0; i < maxKeyWaiters; i++ {
		go func() { answers <- do(context.Background()).Code }()
	}
	waitFor(t, func() bool {
		svc.store.mu.Lock()
		defer svc.store.mu.Unlock()
		return svc.store.claims[orderKey{"anonymous", "k"}].waiting == maxKeyWaiters
	})
	if w := do(context.Background()); w.Code != 503 || w.Header().Get(HeaderShedReason) != string(ReasonConcurrency) {
		t.Fatalf("one too many: %d %v", w.Code, w.Header())
	}
	if ratio, _ := svc.Readiness().ShedRatio(); ratio != 0 {
		t.Fatalf("requests on one key made the node look overloaded: %v", ratio)
	}
	g.open()
	for i := 0; i <= maxKeyWaiters; i++ {
		if code := <-answers; code != 200 {
			t.Fatalf("answer %d", code)
		}
	}
	if s := svc.Shards().For(0).Snapshot(); s.Busy != 0 {
		t.Fatalf("busy %d", s.Busy)
	}
}

func TestQueuedRequestReportsItsWait(t *testing.T) {
	clock := NewManualClock(Epoch)
	g := newGate()
	svc, _ := NewService(ServiceConfig{Shed: Config{Workers: 1, MaxQueue: 1, CoDel: true, Target: 50 * time.Millisecond,
		Interval: 100 * time.Millisecond}, Clock: clock, Work: g.work})
	h := svc.Handler()
	get := func(path string) *httptest.ResponseRecorder {
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest("GET", path, nil))
		return w
	}
	answers := make(chan *httptest.ResponseRecorder, 2)
	lim := svc.Shards().For(0)
	go func() { answers <- get("/browse/a") }()
	waitFor(t, func() bool { return lim.Snapshot().Busy == 1 })
	go func() { answers <- get("/browse/b") }()
	waitFor(t, func() bool { return lim.Snapshot().Queued == 1 })
	clock.Advance(30 * time.Millisecond)
	if w := get("/browse/c"); w.Code != 503 || w.Header().Get("Retry-After") != "1" {
		t.Fatalf("queue full: %d %v", w.Code, w.Header())
	}
	if m := get("/metrics").Body.String(); !strings.Contains(m, "standing_queue{shard=\"all\"} 0\n") || !strings.Contains(m, "workers{shard=\"all\"} 1\n") {
		t.Fatalf("metrics after 30 ms:\n%s", m)
	}
	g.open()
	waits := []string{(<-answers).Header().Get("X-Queue-Ms"), (<-answers).Header().Get("X-Queue-Ms")}
	if !(waits[0] == "0" && waits[1] == "30" || waits[0] == "30" && waits[1] == "0") {
		t.Fatalf("X-Queue-Ms %v, want 0 and 30", waits)
	}
	if m := svc.Metrics(); m.QueueWait.Count() != 2 || m.QueueWait.Quantile(0.99) < 0.025 {
		t.Fatalf("queue_wait_seconds: %d samples, p99 %v", m.QueueWait.Count(), m.QueueWait.Quantile(0.99))
	}
}

func TestStandingQueueGauge(t *testing.T) {
	clock := NewManualClock(Epoch)
	svc, _ := NewService(ServiceConfig{Shed: MustPreset(StrategyFull, 1, time.Millisecond), Clock: clock})
	lim := svc.Shards().For(0)
	p, _ := lim.Acquire(context.Background(), req("a", Normal, 1))
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		_, _ = lim.Acquire(ctx, req("b", Normal, 1))
	}()
	waitFor(t, func() bool { return lim.Snapshot().Queued == 1 })
	clock.Advance(PresetInterval + time.Millisecond)
	if m := svc.Metrics().Registry.String(); !strings.Contains(m, "standing_queue{shard=\"all\"} 1\n") {
		t.Fatalf("a queue that stood for more than the interval:\n%s", m)
	}
	cancel()
	<-done
	p.Release()
}

// gate is a Work function that blocks until released, so a test decides
// exactly when each request finishes.
type gate struct{ ch chan struct{} }

func newGate() *gate { return &gate{ch: make(chan struct{})} }

func (g *gate) work(ctx context.Context, _ time.Duration) {
	select {
	case <-g.ch:
	case <-ctx.Done():
	}
}

func (g *gate) open() { close(g.ch) }

func noWork(context.Context, time.Duration) {}

func TestServiceRoutesAndHeaders(t *testing.T) {
	svc, err := NewService(ServiceConfig{Shed: MustPreset(StrategyFull, 4, time.Millisecond), Work: noWork,
		Clock: NewManualClock(Epoch)})
	if err != nil {
		t.Fatal(err)
	}
	h := svc.Handler()
	do := func(method, path, body string, headers ...string) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		for i := 0; i+1 < len(headers); i += 2 {
			r.Header.Set(headers[i], headers[i+1])
		}
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		return w
	}
	if w := do("GET", "/browse/sku-1", ""); w.Code != 200 || w.Header().Get("X-Class") != "normal" || w.Header().Get(HeaderRequestID) == "" {
		t.Fatalf("browse: %d %v", w.Code, w.Header())
	}
	if w := do("GET", "/prefetch/sku-1", ""); w.Header().Get("X-Class") != "background" {
		t.Fatalf("prefetch class %q", w.Header().Get("X-Class"))
	}
	if w := do("GET", "/browse/sku-1", "", HeaderAttempt, "2"); w.Header().Get("X-Class") != "retry" {
		t.Fatalf("a retried browse should be class retry, got %q", w.Header().Get("X-Class"))
	}
	if w := do("POST", "/checkout", `{"item":"sku-1"}`); w.Code != http.StatusBadRequest {
		t.Fatalf("checkout without a key: %d", w.Code)
	}
	if w := do("POST", "/checkout", `nope`, HeaderIdemKey, "k"); w.Code != http.StatusBadRequest {
		t.Fatalf("checkout with a bad body: %d", w.Code)
	}
	w := do("POST", "/checkout", `{"item":"sku-1","qty":1}`, HeaderIdemKey, "k1", HeaderAttempt, "2")
	if w.Code != 200 || w.Header().Get("X-Class") != "critical" || !strings.Contains(w.Body.String(), `"replayed":false`) {
		t.Fatalf("checkout: %d %v %s", w.Code, w.Header(), w.Body)
	}
	if w := do("POST", "/checkout", `{"item":"sku-1","qty":1}`, HeaderIdemKey, "k1"); !strings.Contains(w.Body.String(), `"replayed":true`) {
		t.Fatalf("replay: %s", w.Body)
	}
	w = do("GET", "/search?q=lamp", "", HeaderDeadline, "1") // needs 6 ms
	if w.Code != 503 || w.Header().Get(HeaderShedReason) != "deadline" || w.Header().Get("Retry-After") == "" {
		t.Fatalf("search with a 1 ms deadline: %d %v", w.Code, w.Header())
	}
	if w := do("GET", "/health", ""); w.Code != 200 {
		t.Fatalf("health %d", w.Code)
	}
	if w := do("GET", "/ready", ""); w.Code != 200 {
		t.Fatalf("ready %d", w.Code)
	}
	if w := do("GET", "/stats", ""); !strings.Contains(w.Body.String(), `"ordered_units":1`) {
		t.Fatalf("stats %s", w.Body)
	}
	m := do("GET", "/metrics", "").Body.String()
	for _, want := range []string{
		`requests_shed_total{class="normal",reason="deadline"} 1`,
		`requests_served_total{class="critical"} 1`,
		`http_requests_total{route="checkout",code="200"} 2`,
		`checkout_units{kind="reserved"} 1`,
		`inflight_requests{shard="all"} 0`,
		"# TYPE request_duration_seconds histogram",
	} {
		if !strings.Contains(m, want) {
			t.Errorf("/metrics lacks %q", want)
		}
	}
}

func TestServiceShedsWhenWorkersAreHeld(t *testing.T) {
	g := newGate()
	svc, _ := NewService(ServiceConfig{Shed: Config{Workers: 1, MaxQueue: 0}, Work: g.work})
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	first := make(chan int, 1)
	go func() {
		resp, err := http.Get(srv.URL + "/browse/sku-1")
		if err != nil {
			first <- 0
			return
		}
		resp.Body.Close()
		first <- resp.StatusCode
	}()
	waitFor(t, func() bool { return svc.Shards().For(0).Snapshot().Busy == 1 })
	resp, err := http.Get(srv.URL + "/browse/sku-2")
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != 503 || resp.Header.Get(HeaderShedReason) != "concurrency_limit" {
		t.Fatalf("second request: %d %q", resp.StatusCode, resp.Header.Get(HeaderShedReason))
	}
	g.open()
	if code := <-first; code != 200 {
		t.Fatalf("first request: %d", code)
	}
}

func TestClientDoesNotRetryDoomedRequests(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		if r.Header.Get(HeaderDeadline) != "1000" || r.Header.Get(HeaderAttempt) != "1" {
			t.Errorf("headers %v", r.Header)
		}
		w.Header().Set(HeaderShedReason, "deadline")
		w.WriteHeader(503)
	}))
	defer srv.Close()
	c := &Client{Base: srv.URL, MaxRetries: 3, Sleep: func(time.Duration) {}}
	out := c.Do(context.Background(), "GET", "/browse/x", nil, "", "")
	if calls != 1 || out.Attempts != 1 || out.Reason != "deadline" {
		t.Fatalf("calls %d outcome %+v", calls, out)
	}
}

func TestClientRetriesWithinBudget(t *testing.T) {
	calls := 0
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls++
		w.Header().Set(HeaderShedReason, "concurrency_limit")
		w.WriteHeader(503)
	}))
	defer srv.Close()
	var slept []time.Duration
	c := &Client{Base: srv.URL, MaxRetries: 2, Budget: NewRetryBudget(0.1, 1), Sleep: func(d time.Duration) { slept = append(slept, d) }}
	out := c.Do(context.Background(), "GET", "/browse/x", nil, "", "r1")
	if out.Attempts != 2 || len(slept) != 1 {
		t.Fatalf("budget of 1 allows one retry: attempts %d slept %v", out.Attempts, slept)
	}
	if _, granted, denied := c.Budget.Stats(); granted != 1 || denied != 1 {
		t.Fatalf("granted %d denied %d", granted, denied)
	}
	if slept[0] < 10*time.Millisecond || slept[0] > 30*time.Millisecond {
		t.Fatalf("backoff %v outside 20 ms +/- 50%%", slept[0])
	}
}

func TestClientThrottleRefusesLocally(t *testing.T) {
	clock := NewManualClock(Epoch)
	th := NewThrottle(2, 10*time.Second, 10, clock, 1)
	for i := 0; i < 1000; i++ {
		th.Done(false) // the backend refused everything recently
	}
	c := &Client{Base: "http://127.0.0.1:1", Throttle: th}
	refused := 0
	for i := 0; i < 100; i++ {
		th.Done(false)
		if out := c.Do(context.Background(), "GET", "/x", nil, "", ""); out.Throttled {
			refused++
			if !errors.Is(out.Err, ErrThrottled) || out.Attempts != 0 {
				t.Fatalf("outcome %+v", out)
			}
		}
	}
	if refused < 95 {
		t.Fatalf("only %d of 100 refused locally at p ~ 1", refused)
	}
}

func TestShardOfIsStable(t *testing.T) {
	if ShardOf("sku-1", 1) != 0 {
		t.Fatal("one shard")
	}
	a := ShardOf("sku-1", 4)
	for i := 0; i < 10; i++ {
		if ShardOf("sku-1", 4) != a {
			t.Fatal("unstable")
		}
	}
}

// waitFor polls a condition that another goroutine makes true (no sleeps
// in assertions: it only yields until the state is reached).
func waitFor(t *testing.T, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for !cond() {
		if time.Now().After(deadline) {
			t.Fatal("condition not reached in 5 s")
		}
		time.Sleep(time.Millisecond)
	}
}
