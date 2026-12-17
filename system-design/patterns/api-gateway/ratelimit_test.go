// Unit tests for ratelimit.go: the token bucket, per-client buckets with
// eviction, and the accuracy of local, synced and central limits across
// several gateway instances.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"fmt"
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
	a.Sync(t0) // a's 10 kept admissions reach the store
	b.Sync(t0) // b's first successful sync sets its baseline
	later := t0.Add(time.Second)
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
