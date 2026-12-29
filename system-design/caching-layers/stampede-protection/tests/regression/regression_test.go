//go:build regression

// Package regression holds the golden-file tests (the worked examples and
// the load-test simulations) and the named bug regressions of the
// stampede-protection lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"math"
	"math/rand/v2"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"testing"
	"time"

	sp "tutorials/system-design/caching-layers/stampede-protection"
	"tutorials/system-design/caching-layers/stampede-protection/internal/scenarios"
	"tutorials/system-design/caching-layers/stampede-protection/internal/sim"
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

func at(d time.Duration) time.Time { return sp.Epoch.Add(d) }

// Bug: Lookup read the store before taking the instance lock. A request
// that missed could take the lock just after the leader's flight had
// stored its value and been removed, find no flight, and recompute again:
// two database reads for one expiry on one instance under singleflight.
func TestRegression_MissRacingAFinishingFlightDoesNotRecomputeTwice(t *testing.T) {
	for round := 0; round < 200; round++ {
		p := sp.MustPolicy(sp.ModeSingleFlight, time.Minute)
		in := sp.NewInstance("app-0", sp.NewStore(2), uint64(round+1))
		var wg sync.WaitGroup
		var mu sync.Mutex
		loads := 0
		for i := 0; i < 32; i++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				d := in.Lookup(&p, "k", sp.Epoch)
				switch d.Action {
				case sp.ActLoad:
					mu.Lock()
					loads++
					mu.Unlock()
					in.Finish(d.Flight, "v1", 1, sp.Epoch)
				case sp.ActJoin:
					<-d.Flight.Done()
				}
			}()
		}
		wg.Wait()
		if loads != 1 {
			t.Fatalf("round %d: %d loads for one key on one instance", round, loads)
		}
	}
}

// Bug: an instance missed, and before its lease request arrived another
// instance took the lease, stored the value and released the lease. The
// late request was granted a lease as well and read the database a second
// time. A grant must be followed by one more look at the store.
func TestRegression_LeaseGrantedAfterTheHolderFinishedDoesNotRecomputeTwice(t *testing.T) {
	store, leases := sp.NewStore(1), sp.NewLeaseService()
	p := sp.MustPolicy(sp.ModeLease, 10*time.Second)
	a, b := sp.NewInstance("app-0", store, 1), sp.NewInstance("app-1", store, 2)
	da, db := a.Lookup(&p, "k", sp.Epoch), b.Lookup(&p, "k", sp.Epoch) // both miss
	a.OnLeaseReply(da.Flight, leases.Acquire("k", a.ID, p.LeaseTTL, sp.Epoch), sp.Epoch)
	done := at(200 * time.Millisecond)
	leases.Release("k", a.Finish(da.Flight, "v1", 1, done).Release, done)

	r := leases.Acquire("k", b.ID, p.LeaseTTL, done)
	d := b.OnLeaseReply(db.Flight, r, done)
	if !r.Granted || d.Action != sp.ActHit || d.Entry.Value != "v1" || db.Flight.Loaded {
		t.Fatalf("granted %v, then %v %+v", r.Granted, d.Action, d.Entry)
	}
	if e, err := db.Flight.Result(); err != nil || e.Value != "v1" || b.Flights() != 0 {
		t.Fatalf("waiters got %+v %v, %d flights left", e, err, b.Flights())
	}
	if d.Token != r.Token || !leases.Release("k", d.Token, done) {
		t.Fatalf("the unused lease %d was not handed back for release (%d)", r.Token, d.Token)
	}
}

// Bug: a lease holder that paused (GC, network) past its lease TTL woke
// up and wrote its old value over the newer one the next holder had
// written. The fencing token stops it.
func TestRegression_PausedLeaseHolderCannotOverwriteNewerValue(t *testing.T) {
	store, leases := sp.NewStore(1), sp.NewLeaseService()
	p := sp.MustPolicy(sp.ModeLease, 10*time.Second)
	a, b := sp.NewInstance("app-0", store, 1), sp.NewInstance("app-1", store, 2)
	da := a.Lookup(&p, "k", sp.Epoch)
	a.OnLeaseReply(da.Flight, leases.Acquire("k", a.ID, p.LeaseTTL, sp.Epoch), sp.Epoch)
	// a pauses; its lease expires and b takes over.
	later := sp.Epoch.Add(p.LeaseTTL + time.Millisecond)
	db := b.Lookup(&p, "k", later)
	r := leases.Acquire("k", b.ID, p.LeaseTTL, later)
	if !r.Granted || r.Token <= da.Flight.Token {
		t.Fatalf("takeover: %+v", r)
	}
	b.OnLeaseReply(db.Flight, r, later)
	b.Finish(db.Flight, "v2", 2, later.Add(200*time.Millisecond))
	res := a.Finish(da.Flight, "v1", 1, later.Add(300*time.Millisecond))
	if res.Write == sp.Stored {
		t.Fatal("paused holder overwrote the newer value")
	}
	if e, _ := store.Peek("k"); e.Value != "v2" || res.Entry.Value != "v2" {
		t.Fatalf("cache %q, holder answered %q", e.Value, res.Entry.Value)
	}
	if leases.Release("k", da.Flight.Token, later) {
		t.Fatal("old token released the new holder's lease")
	}
}

// Bug: a recompute that read the row before a write stored the old value
// after the write had invalidated the key, so the cache served the old
// value for a whole TTL.
func TestRegression_RecomputeFromBeforeInvalidationIsFenced(t *testing.T) {
	store, leases := sp.NewStore(1), sp.NewLeaseService()
	p := sp.MustPolicy(sp.ModeLease, 10*time.Second)
	in := sp.NewInstance("app-0", store, 1)
	d := in.Lookup(&p, "k", sp.Epoch)
	in.OnLeaseReply(d.Flight, leases.Acquire("k", in.ID, p.LeaseTTL, sp.Epoch), sp.Epoch)
	// The write lands while the read is in flight.
	tok := leases.Invalidate("k", at(100*time.Millisecond))
	store.Invalidate("k", 2, tok)
	res := in.Finish(d.Flight, "v1", 1, at(200*time.Millisecond))
	if res.Write != sp.Fenced {
		t.Fatalf("write %s", res.Write)
	}
	if _, ok := store.Peek("k"); ok {
		t.Fatal("old value cached after the invalidation")
	}
}

// Bug: when a lease call timed out and the instance recomputed without
// it, the lease that the service granted a moment later was never
// released, so another instance that missed the key had to wait until that
// lease expired (up to one lease TTL).
func TestRegression_LateLeaseGrantIsReleased(t *testing.T) {
	leases := sp.NewLeaseService()
	clock := sp.NewManualClock(sp.Epoch)
	c := sp.NewLockClient(leases, clock)
	c.SetLatency(40 * time.Millisecond)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Millisecond)
	defer cancel()
	if _, err := c.Acquire(ctx, "k", "app-0", time.Second); err == nil {
		t.Fatal("expected a timeout")
	}
	deadline := time.Now().Add(5 * time.Second)
	for c.LateReleased() == 0 && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if _, _, held := leases.Holder("k", clock.Now()); held || c.LateReleased() != 1 {
		t.Fatalf("late grant left behind (held %v, released %d)", held, c.LateReleased())
	}
}

// Bug: stale-while-revalidate started one background refresh per request
// that saw the stale value instead of one per key.
func TestRegression_StaleRefreshStartsOnlyOncePerInstance(t *testing.T) {
	p := sp.MustPolicy(sp.ModeStale, 10*time.Second)
	in := sp.NewInstance("app-0", sp.NewStore(1), 1)
	in.Seed(&p, "k", "v1", 1, 200*time.Millisecond, sp.Epoch)
	refreshes := 0
	for i := 0; i < 50; i++ {
		d := in.Lookup(&p, "k", at(11*time.Second))
		if d.Action != sp.ActStale {
			t.Fatalf("request %d: %v", i, d.Action)
		}
		if d.Refresh != nil {
			refreshes++
		}
	}
	if refreshes != 1 {
		t.Fatalf("%d background refreshes", refreshes)
	}
}

// Bug: XFetch used -ln(r) with r = 0 from the random source, which is +Inf
// and turned into a huge duration. It must behave like the smallest r.
func TestRegression_XFetchWithZeroRandomDoesNotOverflow(t *testing.T) {
	e := sp.Entry{FreshUntil: at(10 * time.Second), Delta: 200 * time.Millisecond}
	for _, left := range []time.Duration{time.Millisecond, 9 * time.Second, 10 * time.Minute} {
		now := e.FreshUntil.Add(-left)
		e.FreshUntil = now.Add(left)
		if sp.XFetchEarly(e, now, 1, 0) != sp.XFetchEarly(e, now, 1, math.SmallestNonzeroFloat64) {
			t.Fatalf("r = 0 differs from the smallest r with %v left", left)
		}
	}
}

// Bug: jitter was added on both sides of the TTL, so some keys lived
// longer than the TTL the owner of the data had agreed to.
func TestRegression_JitterNeverExtendsTTL(t *testing.T) {
	rng := rand.New(rand.NewPCG(3, 4))
	for i := 0; i < 100000; i++ {
		if d := sp.JitteredTTL(10*time.Second, 0.2, rng.Float64()); d > 10*time.Second || d < 8*time.Second {
			t.Fatalf("ttl %v", d)
		}
	}
	if d := sp.JitteredTTL(10*time.Second, 0.2, 0.9999999999); d > 10*time.Second {
		t.Fatalf("ttl %v", d)
	}
}

// Bug: a flight whose database read failed stayed registered, so every
// later request joined a flight that would never finish.
func TestRegression_FailedFlightIsRemovedSoNextRequestRetries(t *testing.T) {
	p := sp.MustPolicy(sp.ModeSingleFlight, 10*time.Second)
	in := sp.NewInstance("app-0", sp.NewStore(1), 1)
	d := in.Lookup(&p, "k", sp.Epoch)
	in.Fail(d.Flight, sp.ErrDBDown)
	if in.Flights() != 0 {
		t.Fatal("failed flight still registered")
	}
	if n := in.Lookup(&p, "k", sp.Epoch); n.Action != sp.ActLoad {
		t.Fatalf("next request: %v", n.Action)
	}
}

// Bug: a release with an old token (from a holder whose lease had
// expired) deleted the lease of the instance that now held it.
func TestRegression_OldTokenReleaseDoesNotFreeNewHolder(t *testing.T) {
	leases := sp.NewLeaseService()
	old := leases.Acquire("k", "app-0", time.Second, sp.Epoch)
	cur := leases.Acquire("k", "app-1", time.Second, at(2*time.Second))
	if !cur.Granted {
		t.Fatal("expired lease not taken over")
	}
	if leases.Release("k", old.Token, at(2*time.Second)) {
		t.Fatal("old token released the lease")
	}
	if h, _, held := leases.Holder("k", at(2*time.Second)); !held || h != "app-1" {
		t.Fatalf("holder %q", h)
	}
}

// Bug: the request that led a recompute used its own client's context for
// the database read, so when that client hung up, every request that had
// joined the flight got an error too.
func TestRegression_LeaderClientCancelDoesNotFailJoiners(t *testing.T) {
	db := sp.NewDB(time.Millisecond)
	svc, err := sp.NewService(sp.ServiceConfig{Instances: 1, DB: db, Clock: sp.NewManualClock(sp.Epoch)})
	if err != nil {
		t.Fatal(err)
	}
	release := db.Hold()
	ctx, cancel := context.WithCancel(context.Background())
	leader := make(chan error, 1)
	go func() { _, err := svc.Get(ctx, sp.ModeSingleFlight, "k", 0); leader <- err }()
	wctx, wcancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer wcancel()
	if err := db.WaitInflight(wctx, 1); err != nil {
		t.Fatal(err)
	}
	joined := make(chan sp.Item, 1)
	go func() {
		it, err := svc.Get(context.Background(), sp.ModeSingleFlight, "k", 0)
		if err != nil {
			t.Error(err)
		}
		joined <- it
	}()
	for svc.Instances()[0].Waiting() != 1 {
		time.Sleep(time.Millisecond)
	}
	cancel()
	release()
	if it := <-joined; it.Source != "joined" || it.Version != 1 {
		t.Fatalf("joiner got %+v", it)
	}
	if err := <-leader; err != nil {
		t.Fatalf("leader: %v", err)
	}
}

// Bug: an instance polling in the background for another instance's
// lease (stale-while-revalidate was already answering its clients) was
// counted as a request waiting for a recompute, so the waiters metric and
// alert fired although nobody waited.
func TestRegression_BackgroundLeasePollIsNotAWaiter(t *testing.T) {
	clock := sp.NewManualClock(sp.Epoch)
	db := sp.NewDB(time.Millisecond)
	svc, err := sp.NewService(sp.ServiceConfig{Instances: 2, DB: db, Clock: clock, LeaseRetry: time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if _, err := svc.Get(ctx, sp.ModeAll, "k", 0); err != nil {
		t.Fatal(err)
	}
	svc.Store().Expire("k", clock.Now())
	release := db.Hold()
	for i := 0; i < 2; i++ { // both answered stale; instance 0 holds the lease, instance 1 polls
		if it, err := svc.Get(ctx, sp.ModeAll, "k", i); err != nil || it.Source != "stale" {
			t.Fatalf("instance %d: %+v %v", i, it, err)
		}
	}
	time.Sleep(20 * time.Millisecond) // instance 1 polls a few times
	release()
	svc.Close()
	var buf bytes.Buffer
	svc.Registry().WritePrometheus(&buf)
	text := buf.String()
	if w := sim.SumMetricWhere(text, "cache_waiters_total", `kind="lease"`); w != 0 {
		t.Fatalf("background poll counted as %v waiters", w)
	}
	if db.Queries() != 2 { // the first load and one refresh for the fleet
		t.Fatalf("%d database reads", db.Queries())
	}
}

func newService(t *testing.T, cfg sp.ServiceConfig) (*sp.Service, *sp.DB, *sp.ManualClock) {
	t.Helper()
	clock, db := sp.NewManualClock(sp.Epoch), sp.NewDB(0)
	cfg.Clock, cfg.DB = clock, db
	svc, err := sp.NewService(cfg)
	if err != nil {
		t.Fatal(err)
	}
	return svc, db, clock
}

func metric(svc *sp.Service, name, filter string) float64 {
	return sim.SumMetricWhere(svc.Registry().String(), name, filter)
}

func waitInflight(t *testing.T, db *sp.DB, n int) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if err := db.WaitInflight(ctx, n); err != nil {
		t.Fatal(err)
	}
}

// Bug: the default lock timeout was "wait". With the lease service down,
// every miss waited for the whole load timeout and then asked the database
// with no time left: a 503 from a healthy database.
func TestRegression_LockServiceDownWithDefaultsFailsOpen(t *testing.T) {
	svc, db, _ := newService(t, sp.ServiceConfig{})
	db.SetLatency(time.Millisecond)
	svc.Lock().SetLatency(20 * time.Second)
	it, err := svc.Get(context.Background(), sp.ModeAll, "k", 0)
	if err != nil || it.Source != "recomputed" || db.Queries() != 1 {
		t.Fatalf("lease service down, database healthy: %+v %v after %d reads", it, err, db.Queries())
	}
	if n := metric(svc, "cache_fail_open_total", ""); n != 1 {
		t.Fatalf("fail-open counted %v times", n)
	}
}

// Bug: when the wait for the lease service used up the load timeout, the
// service still sent a query to the database, which could only fail, and
// counted a database error.
func TestRegression_NoDatabaseReadWithoutTimeLeft(t *testing.T) {
	svc, db, _ := newService(t, sp.ServiceConfig{LockTimeout: -1, LoadTimeout: 20 * time.Millisecond})
	svc.Lock().SetLatency(20 * time.Second)
	if _, err := svc.Get(context.Background(), sp.ModeLease, "k", 0); err == nil {
		t.Fatal("no error although the lease never came")
	}
	if db.Queries() != 0 || svc.Instances()[0].Flights() != 0 {
		t.Fatalf("%d database reads, %d flights left", db.Queries(), svc.Instances()[0].Flights())
	}
}

// Bug: a request that started after a write had been acknowledged joined
// the recompute that was running since before it, and got the old value.
func TestRegression_ReadAfterWriteDoesNotJoinTheOldFlight(t *testing.T) {
	for _, mode := range []string{sp.ModeSingleFlight, sp.ModeLease, sp.ModeStale, sp.ModeAll} {
		svc, db, _ := newService(t, sp.ServiceConfig{Instances: 1})
		release := db.Hold()
		get := func(out chan<- sp.Item) {
			it, err := svc.Get(context.Background(), mode, "k", 0)
			if err != nil {
				t.Error(err)
			}
			out <- it
		}
		before, after := make(chan sp.Item, 1), make(chan sp.Item, 1)
		go get(before)
		waitInflight(t, db, 1)
		if v := svc.Write("k"); v != 2 {
			t.Fatalf("wrote version %d", v)
		}
		go get(after)
		for db.Inflight() != 2 && svc.Instances()[0].Waiting() == 0 { // leads its own load, or joins the old one
			time.Sleep(time.Millisecond)
		}
		release()
		<-before // may answer v1, or v2 if the other load was stored first
		if it := <-after; it.Version != 2 {
			t.Errorf("%s: a read that started after the write answered v%d (%s)", mode, it.Version, it.Source)
		}
		if it, err := svc.Get(context.Background(), mode, "k", 0); err != nil || it.Version != 2 || it.Source != "hit" {
			t.Errorf("%s: cached afterwards: %+v %v", mode, it, err)
		}
	}
}

// Bug: GET /metrics wrote each counter to the client while holding its
// lock, so one client that stopped reading blocked every request that
// counts something, which is every request.
func TestRegression_SlowMetricsReaderDoesNotBlockRequests(t *testing.T) {
	svc, _, _ := newService(t, sp.ServiceConfig{})
	if _, err := svc.Get(context.Background(), sp.ModeAll, "k", 0); err != nil {
		t.Fatal(err)
	}
	w := &stuckWriter{started: make(chan struct{}), stop: make(chan struct{}), at: `cache_requests_total{mode="all"`}
	scraped := make(chan struct{})
	go func() { defer close(scraped); svc.Registry().WritePrometheus(w) }()
	<-w.started // the reader is stuck in the middle of the answer
	done := make(chan error, 1)
	go func() { _, err := svc.Get(context.Background(), sp.ModeAll, "k", 0); done <- err }()
	select {
	case err := <-done:
		if err != nil {
			t.Error(err)
		}
	case <-time.After(10 * time.Second):
		t.Error("a request waits for a client that reads /metrics slowly")
	}
	close(w.stop)
	<-scraped
}

// stuckWriter blocks on the first write that contains at, until stop.
type stuckWriter struct {
	started, stop chan struct{}
	at            string
	once          sync.Once
}

func (w *stuckWriter) Write(p []byte) (int, error) {
	if strings.Contains(string(p), w.at) {
		w.once.Do(func() { close(w.started); <-w.stop })
	}
	return len(p), nil
}

// Bug: recomputes without a lease were counted after they had succeeded,
// so the counter stood still when the database failed as well.
func TestRegression_FailOpenIsCountedWhenTheDatabaseFails(t *testing.T) {
	svc, db, _ := newService(t, sp.ServiceConfig{LockTimeout: time.Millisecond})
	svc.Lock().SetLatency(20 * time.Second)
	db.SetFailing(true)
	for i := 0; i < 3; i++ {
		if _, err := svc.Get(context.Background(), sp.ModeLease, "k", i); err == nil {
			t.Fatal("no error from a failing database")
		}
	}
	if n := metric(svc, "cache_fail_open_total", `mode="lease"`); n != 3 {
		t.Fatalf("%v fail-open loads counted, want 3", n)
	}
	if n := metric(svc, "cache_recomputes_total", ""); n != 0 {
		t.Fatalf("%v recomputes counted although none returned a value", n)
	}
}

// Bug: an entry left the cache only when the same key was read again, and
// the guards against old writes never did, so requests for ever new keys
// filled the memory.
func TestRegression_DistinctKeysDoNotFillTheMemory(t *testing.T) {
	svc, _, clock := newService(t, sp.ServiceConfig{})
	for i := 0; i < 5000; i++ {
		if _, err := svc.Get(context.Background(), sp.ModeSingleFlight, fmt.Sprintf("random-%d", i), 0); err != nil {
			t.Fatal(err)
		}
	}
	svc.Close()
	for i := 0; i < 3; i++ { // the TTL ends, then the guards have been idle for long enough
		clock.Advance(10 * time.Minute)
		if _, err := svc.Get(context.Background(), sp.ModeSingleFlight, "other", 0); err != nil {
			t.Fatal(err)
		}
		svc.Close()
	}
	if n := svc.Store().Len(); n > 1 {
		t.Fatalf("%d entries still held long after their TTL", n)
	}
	if entries, guards := svc.Store().Sweep(clock.Now(), 0); entries != 0 || guards != 0 {
		t.Fatalf("the service had left %d entries and %d guards", entries, guards)
	}
}

// Bug: the request that recomputed a value answered only after its lease
// had travelled back to the lease service.
func TestRegression_LeaderDoesNotWaitForTheReleaseOfItsLease(t *testing.T) {
	svc, db, _ := newService(t, sp.ServiceConfig{})
	unhold := db.Hold()
	done := make(chan error, 1)
	go func() { _, err := svc.Get(context.Background(), sp.ModeLease, "k", 0); done <- err }()
	waitInflight(t, db, 1) // the lease is granted
	svc.Lock().SetLatency(time.Minute)
	unhold()
	select {
	case err := <-done:
		if err != nil {
			t.Fatal(err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("the answer waits for the lease service")
	}
}

// Bug: in mode xfetch, a failed early recompute was answered with the
// value that was still fresh, but labelled stale_if_error.
func TestRegression_FailedEarlyRecomputeAnswersAFreshHit(t *testing.T) {
	svc, db, clock := newService(t, sp.ServiceConfig{})
	unhold := db.Hold()
	got := make(chan sp.Item, 1)
	go func() { it, _ := svc.Get(context.Background(), sp.ModeXFetch, "k", 0); got <- it }()
	waitInflight(t, db, 1)
	clock.Advance(time.Second) // the recompute takes 1 s, so XFetch starts early enough to see
	unhold()
	if it := <-got; it.Source != "recomputed" {
		t.Fatalf("%+v", it)
	}
	db.SetFailing(true)
	clock.Advance(30*time.Second - time.Nanosecond) // the soft TTL has 1 ns left
	before := db.Queries()
	it, err := svc.Get(context.Background(), sp.ModeXFetch, "k", 0)
	if err != nil || db.Queries() == before {
		t.Fatalf("no early recompute: %+v %v", it, err)
	}
	if it.Source != "hit" {
		t.Fatalf("a value inside its TTL was labelled %s", it.Source)
	}
}

// Bug: Put looked up the shard of a key, and AddShard could move the key to
// another shard before Put wrote. The entry was then stored on a shard that
// no longer owned it, where Invalidate could not find it, and came back as
// an old value when the shards changed again.
func TestRegression_ShardAddedDuringAWriteStrandsNoEntry(t *testing.T) {
	const keys = 50
	for round := 0; round < 200; round++ { // the old code failed in about 1 round of 100
		store := sp.NewStore(2)
		var wg sync.WaitGroup
		stop := make(chan struct{})
		for g := 0; g < 8; g++ {
			wg.Add(1)
			go func(g int) {
				defer wg.Done()
				for i := g; ; i++ {
					select {
					case <-stop:
						return
					default:
						store.Put(fmt.Sprintf("k%d", i%keys), sp.Entry{Version: 1, FreshUntil: at(time.Minute)})
					}
				}
			}(g)
		}
		for store.Len() < keys { // every key is cached and being written
			time.Sleep(10 * time.Microsecond)
		}
		store.AddShard("shard-2")
		close(stop)
		wg.Wait()
		reachable := 0
		for i := 0; i < keys; i++ {
			if _, ok := store.Peek(fmt.Sprintf("k%d", i)); ok {
				reachable++
			}
		}
		if store.Len() != reachable {
			t.Fatalf("round %d: %d entries stored, only %d on the shard that owns them", round, store.Len(), reachable)
		}
	}
}

// Bug: the load timeout stayed at 5 s whatever the database latency was,
// so with a recompute of 6 s every read failed, and from 1.25 s on a
// waiter ran out of time before it could recompute without the lease.
func TestRegression_LoadTimeoutLeavesRoomForASlowDatabase(t *testing.T) {
	for _, latency := range []time.Duration{200 * time.Millisecond, 1250 * time.Millisecond, 6 * time.Second} {
		svc, _, _ := newService(t, sp.ServiceConfig{DBLatency: latency})
		leaseWait := 2 * max(time.Second, 2*latency) // LeaseMaxWait
		if got := svc.LoadTimeout(); got < 5*time.Second || got < leaseWait+latency {
			t.Errorf("recompute %v: load timeout %v is shorter than a lease wait of %v and the recompute", latency, got, leaseWait)
		}
	}
}
