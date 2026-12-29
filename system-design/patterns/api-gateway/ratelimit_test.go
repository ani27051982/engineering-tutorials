// Unit tests for ratelimit.go: the token bucket, per-client buckets with
// eviction, and the accuracy of local, synced and central limits across
// several gateway instances.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"fmt"
	"sync"
	"testing"
	"time"
)

func TestTokenBucketBurstRefillAndRetryAfter(t *testing.T) {
	b := NewTokenBucket(Limits{Rate: 10, Burst: 5}, t0)
	for i := 0; i < 5; i++ {
		if !b.Take(t0).Allowed {
			t.Fatalf("burst token %d refused", i)
		}
	}
	d := b.Take(t0)
	if d.Allowed || d.RetryAfter != 100*time.Millisecond {
		t.Fatalf("%+v", d)
	}
	if !b.Take(t0.Add(100 * time.Millisecond)).Allowed {
		t.Fatal("one token after 100 ms at 10/s")
	}
	// Debt: draining below zero delays the next admission.
	b.Drain(t0.Add(100*time.Millisecond), 2)
	if b.Take(t0.Add(250 * time.Millisecond)).Allowed {
		t.Fatal("still in debt")
	}
}

func TestLocalLimiterTiersAndEviction(t *testing.T) {
	l := NewLocalLimiter(Limits{Rate: 1, Burst: 1})
	l.Tiers = map[string]Limits{"gold": {Rate: 10, Burst: 3}}
	l.MaxClients = 2
	if !l.Allow("a", "gold", t0).Allowed || !l.Allow("a", "gold", t0).Allowed || !l.Allow("a", "gold", t0).Allowed {
		t.Fatal("gold burst is 3")
	}
	if l.Allow("b", "", t0).Allowed != true || l.Allow("b", "", t0).Allowed {
		t.Fatal("default burst is 1")
	}
	// Ten seconds later both buckets are full again and can be forgotten.
	l.Allow("c", "", t0.Add(10*time.Second))
	if l.Clients() != 1 {
		t.Fatalf("clients %d, want 1 after eviction", l.Clients())
	}
}

// admit sends one client's requests round robin over instances for 10 s
// at rate rps and returns how many were allowed.
func admit(lims []Limiter, rps int, syncEvery time.Duration, synced []*SyncedLimiter) int {
	allowed := 0
	step := time.Second / time.Duration(rps)
	nextSync := syncEvery
	for i := 0; i < rps*10; i++ {
		now := t0.Add(time.Duration(i) * step)
		if synced != nil && time.Duration(i)*step >= nextSync {
			for _, s := range synced {
				s.Sync(now)
			}
			nextSync += syncEvery
		}
		if lims[i%len(lims)].Allow("abuser", "", now).Allowed {
			allowed++
		}
	}
	return allowed
}

func TestDistributedAccuracyLocalVsSyncedVsCentral(t *testing.T) {
	lim := Limits{Rate: 100, Burst: 100}
	// 4 instances, each with its own bucket: the client gets about 4x.
	var local []Limiter
	for i := 0; i < 4; i++ {
		local = append(local, NewLocalLimiter(lim))
	}
	gotLocal := admit(local, 600, 0, nil)

	store := NewSyncStore()
	var synced []*SyncedLimiter
	var syncedL []Limiter
	for i := 0; i < 4; i++ {
		s := NewSyncedLimiter(fmt.Sprintf("gw%d", i), lim, store, 0) // synced by the test
		synced = append(synced, s)
		syncedL = append(syncedL, s)
	}
	gotSynced := admit(syncedL, 600, 100*time.Millisecond, synced)

	central := NewCentralStore()
	var cl []Limiter
	for i := 0; i < 4; i++ {
		cl = append(cl, NewCentralLimiter(central, lim, 4))
	}
	gotCentral := admit(cl, 600, 0, nil)

	// The exact answer is burst + 10 s x 100/s = 1,100.
	t.Logf("allowed: local %d, synced %d, central %d (exact 1,100)", gotLocal, gotSynced, gotCentral)
	if gotLocal < 3800 {
		t.Errorf("local: %d allowed, expected about 4x the limit", gotLocal)
	}
	if gotSynced < 1100 || gotSynced > 1300 {
		t.Errorf("synced: %d allowed, expected close to 1,100", gotSynced)
	}
	if gotCentral < 1099 || gotCentral > 1100 {
		t.Errorf("central: %d allowed, want 1,100 (one token of float rounding allowed)", gotCentral)
	}
	if central.Calls != 6000 || store.Calls != 4*99 {
		t.Errorf("store calls: central %d (one per request), synced %d (one per instance per sync)", central.Calls, store.Calls)
	}
}

func TestSyncStoreDownFailsOpenAndCatchesUp(t *testing.T) {
	store := NewSyncStore()
	a := NewSyncedLimiter("a", Limits{Rate: 10, Burst: 10}, store, 0)
	b := NewSyncedLimiter("b", Limits{Rate: 10, Burst: 10}, store, 0)
	store.SetDown(true)
	for i := 0; i < 10; i++ {
		a.Allow("c", "", t0)
	}
	a.Sync(t0)
	if a.SyncErrors != 1 {
		t.Fatal("sync error not counted")
	}
	b.Allow("c", "", t0) // b knows the client now
	b.Sync(t0)           // store still down
	store.SetDown(false)
	a.Sync(t0)                   // a's 10 kept admissions reach the store
	b.Sync(t0)                   // b's first successful sync sets its baseline
	later := t0.Add(time.Second) // both buckets are full again
	a.Sync(later)
	b.Sync(later)
	for i := 0; i < 5; i++ {
		a.Allow("c", "", later)
	}
	a.Sync(later)
	b.Sync(later)
	if tok := b.Local.buckets["c"].Tokens(later); tok != 5 {
		t.Fatalf("b should be drained by a's 5 admissions after the store came back: %v tokens", tok)
	}
}

func TestCentralStoreDownFallsBackToShare(t *testing.T) {
	c := NewCentralStore()
	l := NewCentralLimiter(c, Limits{Rate: 100, Burst: 100}, 4)
	c.SetDown(true)
	n := 0
	for i := 0; i < 100; i++ {
		if l.Allow("x", "", t0).Allowed {
			n++
		}
	}
	if n != 25 || l.Fallbacks != 100 {
		t.Fatalf("fallback allowed %d (want 25 = burst/4), fallbacks %d", n, l.Fallbacks)
	}
}

// A client at 40 requests per second, below its limit of 50.
func TestSyncAfterALongGapDoesNotPunishAClientBelowItsLimit(t *testing.T) {
	lim := Limits{Rate: 50, Burst: 100}
	const interval = 100 * time.Millisecond

	t.Run("instance without traffic", func(t *testing.T) {
		store := NewSyncStore()
		a, b := NewSyncedLimiter("a", lim, store, interval), NewSyncedLimiter("b", lim, store, interval)
		b.Allow("alice", "", t0)
		b.Allow("alice", "", t0.Add(interval))
		now := t0
		for i := 0; i < 40*600; i++ { // ten minutes, all through a
			now = t0.Add(2*interval + time.Duration(i)*25*time.Millisecond)
			if !a.Allow("alice", "", now).Allowed {
				t.Fatalf("a refused request %d", i)
			}
		}
		if d := b.Allow("alice", "", now); !d.Allowed {
			t.Fatalf("the first request through b was refused, retry after %v", d.RetryAfter)
		}
	})

	t.Run("client that moves from instance to instance", func(t *testing.T) {
		store := NewSyncStore()
		var ls []*SyncedLimiter
		for i := 0; i < 4; i++ {
			ls = append(ls, NewSyncedLimiter(fmt.Sprint(i), lim, store, interval))
		}
		for i := 0; i < 240; i++ { // 20 at once, twice a second, two seconds with each instance
			now := t0.Add(time.Duration(i) * 500 * time.Millisecond)
			for n := 0; n < 20; n++ {
				if d := ls[i/4%4].Allow("alice", "", now); !d.Allowed {
					t.Fatalf("request %d at %v refused, retry after %v", n, now.Sub(t0), d.RetryAfter)
				}
			}
		}
	})

	t.Run("store outage", func(t *testing.T) {
		store := NewSyncStore()
		var ls []*SyncedLimiter
		for i := 0; i < 4; i++ {
			ls = append(ls, NewSyncedLimiter(fmt.Sprint(i), lim, store, interval))
		}
		for i := 0; i < 40*300; i++ {
			store.SetDown(i >= 40*10 && i < 40*70) // one minute
			if d := ls[i%4].Allow("alice", "", t0.Add(time.Duration(i)*25*time.Millisecond)); !d.Allowed {
				t.Fatalf("refused %v after the start, retry after %v", time.Duration(i)*25*time.Millisecond, d.RetryAfter)
			}
		}
		if ls[0].StoreErrors() == 0 {
			t.Fatal("the outage was not counted")
		}
	})
}

// An abusive client gets what the fail-open fallback gives it during the
// outage, and is back at its limit soon after, not blocked for minutes.
func TestLimitHoldsAgainSoonAfterAStoreOutage(t *testing.T) {
	store := NewSyncStore()
	var ls []*SyncedLimiter
	for i := 0; i < 4; i++ {
		ls = append(ls, NewSyncedLimiter(fmt.Sprint(i), Limits{Rate: 100, Burst: 100}, store, 100*time.Millisecond))
	}
	perSecond := make([]int, 60)
	for i := 0; i < 600*60; i++ {
		at := time.Duration(i) * time.Second / 600
		store.SetDown(at >= 10*time.Second && at < 30*time.Second)
		if ls[i%4].Allow("abuser", "", t0.Add(at)).Allowed {
			perSecond[int(at/time.Second)]++
		}
	}
	if perSecond[20] < 390 {
		t.Errorf("store down: %d/s admitted, want 4 x 100 (fail open)", perSecond[20])
	}
	for from := 36; from < 60; from += 12 { // the store is back since second 30
		sum := 0
		for _, n := range perSecond[from : from+12] {
			sum += n
		}
		if sum < 12*92 || sum > 12*108 {
			t.Errorf("12 s from second %d: %d admitted, want about 1,200 (%v)", from, sum, perSecond[from:from+12])
		}
	}
	t.Logf("admitted per second: %v", perSecond)
}

// A client that sends a burst to every instance, then waits until each bucket
// has refilled. No instance sees it between two bursts, so every count reaches
// the store late, and must count all the same.
func TestBurstsToEveryInstanceShareOneLimit(t *testing.T) {
	store := NewSyncStore()
	var ls []*SyncedLimiter
	for i := 0; i < 4; i++ {
		ls = append(ls, NewSyncedLimiter(fmt.Sprint(i), Limits{Rate: 50, Burst: 100}, store, 100*time.Millisecond))
	}
	allowed := 0
	for at := time.Duration(0); at <= 2*time.Minute; at += 2 * time.Second {
		for _, l := range ls {
			for l.Allow("c", "", t0.Add(at)).Allowed {
				allowed++
			}
		}
	}
	// One bucket allows 100 + 120 s x 50/s = 6,100. The first bursts come on
	// top, before the instances have heard of each other: up to 100 on each.
	if allowed > 6100+2*4*100 {
		t.Fatalf("%d allowed, one shared bucket would allow 6,100", allowed)
	}
}

// A client sends a burst to one instance after the other, then pauses for ten
// seconds. With a sync every interval also on an instance without requests
// (StartSyncLoop), each instance knows of the bursts before its turn comes.
// If only requests sync, the tokens of the whole pause count for each of them.
func TestQuietInstancesHearOfBurstsOnOthers(t *testing.T) {
	const interval = 100 * time.Millisecond
	run := func(loop bool) int {
		store := NewSyncStore()
		var ls []*SyncedLimiter
		for i := 0; i < 4; i++ {
			ls = append(ls, NewSyncedLimiter(fmt.Sprint(i), Limits{Rate: 50, Burst: 100}, store, interval))
		}
		allowed := 0
		for i := 0; i < 1300; i++ { // 130 s
			at := t0.Add(time.Duration(i) * interval)
			for _, l := range ls {
				if loop {
					l.syncIfDue(at)
				}
			}
			if turn := i % 100; turn < 8 && turn%2 == 0 {
				for ls[turn/2].Allow("c", "", at).Allowed {
					allowed++
				}
			}
			if turn := i % 100; turn < 8 && turn%2 == 1 {
				ls[turn/2].Allow("someone else", "", at)
			}
		}
		return allowed
	}
	// One bucket: 100 in each of 13 rounds, and what comes in during the 0.6 s
	// of a round (30). The first round finds four full buckets.
	if n := run(true); n > 13*130+2*4*100 {
		t.Errorf("%d allowed with the loop, one shared bucket would allow %d", n, 13*130)
	}
	if n := run(false); n < 13*300 {
		t.Errorf("%d allowed without the loop: the guide says up to one burst on each instance after a pause", n)
	}
}

func TestSyncLoopNeedsNoRequests(t *testing.T) {
	store := NewSyncStore()
	lim := Limits{Rate: 0.001, Burst: 100}
	quiet := NewSyncedLimiter("quiet", lim, store, time.Millisecond)
	quiet.Allow("c", "", time.Now())
	stop := quiet.StartSyncLoop()
	busy := NewSyncedLimiter("busy", lim, store, time.Millisecond)
	left := func() float64 {
		quiet.Local.mu.Lock()
		defer quiet.Local.mu.Unlock()
		return quiet.Local.buckets["c"].tokens
	}
	for deadline := time.Now().Add(20 * time.Second); left() > 95; time.Sleep(time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatalf("the quiet instance never heard of the other's requests: %v tokens", left())
		}
		busy.Allow("c", "", time.Now())
		busy.Sync(time.Now())
	}
	stop()
	stop() // a second call does nothing
}

// Redis can lose its data; the totals then start again at 0.
func TestSyncedLimiterSurvivesAnEmptyStore(t *testing.T) {
	run := func(loseData bool) int {
		store := NewSyncStore()
		var ls []*SyncedLimiter
		for i := 0; i < 4; i++ {
			ls = append(ls, NewSyncedLimiter(fmt.Sprint(i), Limits{Rate: 100, Burst: 100}, store, 100*time.Millisecond))
		}
		allowed := 0
		for i := 0; i < 600*60; i++ {
			if loseData && i == 600*30 {
				store.mu.Lock()
				store.counts = map[string]map[string]float64{}
				store.mu.Unlock()
			}
			if ls[i%4].Allow("abuser", "", t0.Add(time.Duration(i)*time.Second/600)).Allowed && i >= 600*31 {
				allowed++
			}
		}
		return allowed
	}
	if kept, lost := run(false), run(true); float64(lost) > 1.05*float64(kept) {
		t.Fatalf("29 s after the store lost its data: %d admitted, %d without the loss", lost, kept)
	}
}

func TestLimiterMemoryIsBounded(t *testing.T) {
	store := NewSyncStore()
	s := NewSyncedLimiter("a", Limits{Rate: 50, Burst: 100}, store, 0)
	s.Local.MaxClients = 100
	central := NewCentralStore()
	central.MaxClients = 100
	c := NewCentralLimiter(central, Limits{Rate: 50, Burst: 100}, 1)
	for i := 0; i < 20_000; i++ { // one request from each of 20,000 addresses, one per second
		now := t0.Add(time.Duration(i) * time.Second)
		id := fmt.Sprint("ip:", i)
		if !s.Allow(id, "", now).Allowed || !c.Allow(id, "", now).Allowed {
			t.Fatal("a new client was refused")
		}
		if i%50 == 0 {
			store.SetDown(i > 10_000 && i < 15_000)
			s.Sync(now)
		}
	}
	s.Sync(t0.Add(20_000 * time.Second))
	if n := s.Local.Clients(); n > 100 {
		t.Errorf("local buckets: %d", n)
	}
	if len(s.lastOthers) > 100 || len(s.pending) > 100 {
		t.Errorf("last totals %d, waiting counts %d", len(s.lastOthers), len(s.pending))
	}
	if n := store.Clients(); n > 1300 { // two times IdleAfter (10 minutes) at one new client per second
		t.Errorf("shared store: %d clients", n)
	}
	if n := len(central.buckets); n > 100 {
		t.Errorf("central buckets: %d", n)
	}
}

func TestSyncStoreStopsCountingNewClientsAtItsLimit(t *testing.T) {
	store := NewSyncStore()
	store.MaxClients = 1
	if _, err := store.Exchange("a", map[string]float64{"first": 1}, nil); err != nil {
		t.Fatal(err)
	}
	out, err := store.Exchange("b", map[string]float64{"second": 1}, []string{"first", "second"})
	if err != nil || out["first"] != 1 || out["second"] != 0 || store.Clients() != 1 {
		t.Fatalf("%v %v, %d clients", out, err, store.Clients())
	}
}

// All buckets are in use: the limit on clients must hold all the same, and
// the client that is furthest from its limit is the one to forget.
func TestMaxClientsHoldsWhenNoBucketIsFull(t *testing.T) {
	l := NewLocalLimiter(Limits{Rate: 1, Burst: 10})
	l.MaxClients = 20
	for i := 0; i < 20; i++ {
		for n := 0; n <= i%10; n++ { // clients 0 and 10 use one token, 9 and 19 all ten
			l.Allow(fmt.Sprint("c", i), "", t0)
		}
	}
	l.Allow("new", "", t0)
	if l.Clients() != 20 {
		t.Fatalf("%d clients, want 20", l.Clients())
	}
	if l.buckets["c0"] != nil && l.buckets["c10"] != nil {
		t.Fatal("neither of the two fullest buckets was dropped")
	}
	if l.Allow("c19", "", t0).Allowed {
		t.Fatal("a client at its limit got a new bucket")
	}
}

func TestTierChangeAppliesToTheRunningBucket(t *testing.T) {
	l := NewLocalLimiter(Limits{Rate: 1, Burst: 1})
	l.Tiers = map[string]Limits{"gold": {Rate: 100, Burst: 100}}
	l.Allow("a", "", t0)
	n := 0
	for i := 1; i <= 1000; i++ { // 100 per second for 10 s with the new token
		if l.Allow("a", "gold", t0.Add(time.Duration(i)*10*time.Millisecond)).Allowed {
			n++
		}
	}
	if n < 990 {
		t.Fatalf("upgraded to 100/s, but only %d of 1000 allowed", n)
	}
	if d := l.Allow("a", "", t0.Add(20*time.Second)); d.Remaining != 0 || d.Limit.Burst != 1 {
		t.Fatalf("back to the default tier: %+v", d)
	}
}

func TestCentralFallbackKeepsTheTier(t *testing.T) {
	c := NewCentralStore()
	l := NewCentralLimiter(c, Limits{Rate: 10, Burst: 10}, 4)
	l.Tiers = map[string]Limits{"gold": {Rate: 1000, Burst: 1000}}
	c.SetDown(true)
	n := 0
	for i := 0; i < 1000; i++ {
		if l.Allow("g", "gold", t0).Allowed {
			n++
		}
	}
	if n != 250 || l.StoreErrors() != 1000 {
		t.Fatalf("%d allowed, want 250 (burst 1000 / 4 instances); store errors %d", n, l.StoreErrors())
	}
}

// Many requests at the moment a sync is due: one of them does it. Run with
// -race this also covers the limiter's own fields.
func TestOneSyncPerInterval(t *testing.T) {
	store := NewSyncStore()
	s := NewSyncedLimiter("a", Limits{Rate: 50, Burst: 100}, store, time.Hour)
	var wg sync.WaitGroup
	for i := 0; i < 16; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for j := 0; j < 100; j++ {
				s.Allow("x", "", t0)
			}
		}()
	}
	wg.Wait()
	if store.Calls != 1 {
		t.Fatalf("%d syncs in one interval", store.Calls)
	}
}
