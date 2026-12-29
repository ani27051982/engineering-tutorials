// Unit tests for store.go and ring.go: soft and hard TTLs, the fencing and
// version guards, invalidation, flushes, shards and rebalancing.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"fmt"
	"testing"
	"time"
)

func entryAt(v int64, token uint64, fresh, stale time.Duration) Entry {
	return Entry{Value: fmt.Sprintf("v%d", v), Version: v, Token: token, WrittenAt: Epoch,
		FreshUntil: Epoch.Add(fresh), StaleUntil: Epoch.Add(stale)}
}

func TestStoreSoftAndHardTTL(t *testing.T) {
	s := NewStore(2)
	s.Put("k", entryAt(1, 0, 10*time.Second, 20*time.Second))
	e, ok := s.Get("k", Epoch.Add(5*time.Second))
	if !ok || !e.Fresh(Epoch.Add(5*time.Second)) {
		t.Fatal("want fresh at 5 s")
	}
	e, ok = s.Get("k", Epoch.Add(15*time.Second))
	if !ok || e.Fresh(Epoch.Add(15*time.Second)) {
		t.Fatal("want present but stale at 15 s")
	}
	if _, ok := s.Get("k", Epoch.Add(20*time.Second)); ok {
		t.Fatal("want gone at the hard TTL")
	}
	if s.Len() != 0 {
		t.Fatal("expired entry not removed on access")
	}
}

func TestStoreHardTTLIsNeverBeforeSoftTTL(t *testing.T) {
	s := NewStore(1)
	s.Put("k", entryAt(1, 0, 10*time.Second, 0)) // StaleUntil not set
	if _, ok := s.Get("k", Epoch.Add(9*time.Second)); !ok {
		t.Fatal("an entry without a stale window must live until its soft TTL")
	}
}

func TestStoreRejectsLowerFencingToken(t *testing.T) {
	s := NewStore(1)
	if r := s.Put("k", entryAt(1, 5, time.Minute, time.Minute)); r != Stored {
		t.Fatal(r)
	}
	if r := s.Put("k", entryAt(1, 4, time.Minute, time.Minute)); r != Fenced {
		t.Fatalf("token 4 after 5: %s", r)
	}
	if r := s.Put("k", entryAt(1, 0, time.Minute, time.Minute)); r != Stored {
		t.Fatalf("an unleased write of the same version: %s", r)
	}
	if r := s.Put("k", entryAt(1, 6, time.Minute, time.Minute)); r != Stored {
		t.Fatal(r)
	}
}

func TestStoreRejectsOlderVersion(t *testing.T) {
	s := NewStore(1)
	s.Put("k", entryAt(3, 0, time.Minute, time.Minute))
	if r := s.Put("k", entryAt(2, 0, time.Minute, time.Minute)); r != OlderVersion {
		t.Fatalf("v2 after v3: %s", r)
	}
	if e, _ := s.Peek("k"); e.Version != 3 {
		t.Fatalf("store has v%d", e.Version)
	}
}

// The anomaly the guards prevent: with them off, a slow recompute puts an
// old version back over a newer one.
func TestStoreWithoutGuardsAllowsLostUpdate(t *testing.T) {
	s := NewStore(1)
	s.CheckFence, s.CheckVersion = false, false
	s.Put("k", entryAt(3, 7, time.Minute, time.Minute))
	if r := s.Put("k", entryAt(2, 6, time.Minute, time.Minute)); r != Stored {
		t.Fatal(r)
	}
	if e, _ := s.Peek("k"); e.Version != 2 {
		t.Fatal("expected the anomaly: v2 over v3")
	}
}

func TestInvalidateDeletesAndRaisesFenceAndFloor(t *testing.T) {
	s := NewStore(1)
	s.Put("k", entryAt(1, 3, time.Minute, time.Minute))
	s.Invalidate("k", 2, 9)
	if _, ok := s.Peek("k"); ok {
		t.Fatal("entry not deleted")
	}
	if r := s.Put("k", entryAt(1, 8, time.Minute, time.Minute)); r != Fenced {
		t.Fatalf("a recompute that started before the invalidation: %s", r)
	}
	if r := s.Put("k", entryAt(1, 0, time.Minute, time.Minute)); r != OlderVersion {
		t.Fatalf("an unleased write of the old version: %s", r)
	}
	if r := s.Put("k", entryAt(2, 10, time.Minute, time.Minute)); r != Stored {
		t.Fatal(r)
	}
}

func TestExpireKeepsStaleWindow(t *testing.T) {
	s := NewStore(1)
	s.Put("a", entryAt(1, 0, time.Minute, 2*time.Minute))
	s.Put("b", entryAt(1, 0, time.Minute, time.Minute))
	now := Epoch.Add(time.Second)
	if !s.Expire("a", now) || !s.Expire("b", now) || s.Expire("missing", now) {
		t.Fatal("expire results")
	}
	e, ok := s.Get("a", now)
	if !ok || e.Fresh(now) {
		t.Fatal("a should be stale but servable")
	}
	if e, ok := s.Get("b", now); ok && e.Fresh(now) {
		t.Fatal("b should not be fresh")
	}
}

func TestFlushEmptiesEveryShardButKeepsGuards(t *testing.T) {
	s := NewStore(4)
	for i := 0; i < 100; i++ {
		s.Put(fmt.Sprintf("k%d", i), entryAt(5, 0, time.Minute, time.Minute))
	}
	if n := s.Flush(); n != 100 || s.Len() != 0 {
		t.Fatalf("flushed %d, left %d", n, s.Len())
	}
	if r := s.Put("k1", entryAt(4, 0, time.Minute, time.Minute)); r != OlderVersion {
		t.Fatal("the version floor must survive a flush")
	}
}

func TestShardStatsCountReadsAndWrites(t *testing.T) {
	s := NewStore(3)
	for i := 0; i < 30; i++ {
		k := fmt.Sprintf("k%d", i)
		s.Put(k, entryAt(1, 0, time.Minute, time.Minute))
		s.Get(k, Epoch)
		s.Get(k, Epoch)
	}
	var reads, writes uint64
	entries := 0
	for _, st := range s.Shards() {
		reads, writes, entries = reads+st.Reads, writes+st.Writes, entries+st.Entries
		if st.Entries == 0 {
			t.Fatalf("shard %s got no keys", st.Name)
		}
	}
	if reads != 60 || writes != 30 || entries != 30 {
		t.Fatalf("reads %d writes %d entries %d", reads, writes, entries)
	}
}

func TestAddShardDropsOnlyMovedKeys(t *testing.T) {
	s := NewStore(4)
	owners := map[string]string{}
	for i := 0; i < 2000; i++ {
		k := fmt.Sprintf("k%d", i)
		s.Put(k, entryAt(1, 0, time.Minute, time.Minute))
		owners[k] = s.Owner(k)
	}
	moved := s.AddShard("shard-4")
	if moved < 250 || moved > 600 { // about 1/5 of 2,000
		t.Fatalf("moved %d of 2000 keys", moved)
	}
	if s.Len() != 2000-moved {
		t.Fatalf("len %d, want %d", s.Len(), 2000-moved)
	}
	for k, old := range owners {
		_, cached := s.Peek(k)
		if (s.Owner(k) == old) != cached {
			t.Fatalf("%s: owner %s (was %s), cached %v", k, s.Owner(k), old, cached)
		}
	}
	if s.AddShard("shard-4") != 0 {
		t.Fatal("adding the same shard twice moved keys")
	}
}

func TestRemoveShardLosesItsKeysOnly(t *testing.T) {
	s := NewStore(4)
	for i := 0; i < 400; i++ {
		s.Put(fmt.Sprintf("k%d", i), entryAt(1, 0, time.Minute, time.Minute))
	}
	lost := s.RemoveShard("shard-2")
	if lost == 0 || s.Len() != 400-lost {
		t.Fatalf("lost %d, len %d", lost, s.Len())
	}
	for i := 0; i < 400; i++ {
		if s.Owner(fmt.Sprintf("k%d", i)) == "shard-2" {
			t.Fatal("a removed shard still owns keys")
		}
	}
}

func TestRingIsStableAndBalanced(t *testing.T) {
	a := NewRing(64, ShardNames(8)...)
	b := NewRing(64, ShardNames(8)...)
	count := map[string]int{}
	for i := 0; i < 8000; i++ {
		k := fmt.Sprintf("user-%d", i)
		if a.Owner(k) != b.Owner(k) {
			t.Fatal("owner differs between two identical rings")
		}
		count[a.Owner(k)]++
	}
	for n, c := range count {
		if c < 600 || c > 1500 { // ideal 1,000
			t.Fatalf("%s owns %d of 8000 keys", n, c)
		}
	}
	if NewRing(8).Owner("x") != "" {
		t.Fatal("empty ring must own nothing")
	}
}

func TestRingAddMovesAboutOneNth(t *testing.T) {
	r := NewRing(64, ShardNames(8)...)
	before := map[string]string{}
	for i := 0; i < 10000; i++ {
		k := fmt.Sprintf("user-%d", i)
		before[k] = r.Owner(k)
	}
	r.Add("shard-8")
	moved := 0
	for k, o := range before {
		now := r.Owner(k)
		if now != o {
			moved++
			if now != "shard-8" {
				t.Fatalf("%s moved from %s to %s, not to the new shard", k, o, now)
			}
		}
	}
	if moved < 700 || moved > 1800 { // ideal 1/9 = 1,111
		t.Fatalf("moved %d of 10000", moved)
	}
}

func TestSweepRemovesExpiredEntriesAndIdleGuards(t *testing.T) {
	s := NewStore(2)
	s.Put("short", entryAt(1, 0, time.Second, time.Second))
	s.Put("long", entryAt(1, 0, time.Hour, time.Hour))
	s.Invalidate("gone", 5, 9)
	if e, g := s.Sweep(Epoch.Add(2*time.Second), time.Minute); e != 1 || g != 0 || s.Len() != 1 {
		t.Fatalf("first sweep removed %d entries and %d guards, %d entries left", e, g, s.Len())
	}
	// Until the guard has been idle for a minute, it still stops an old write.
	if r := s.Put("gone", entryAt(4, 0, time.Minute, time.Minute)); r != OlderVersion {
		t.Fatalf("old write after a sweep: %s", r)
	}
	s.Sweep(Epoch.Add(3*time.Second), time.Minute)                       // "gone" is idle again from here
	if _, g := s.Sweep(Epoch.Add(62*time.Second), time.Minute); g != 1 { // "short"
		t.Fatalf("%d guards removed, want 1", g)
	}
	if _, g := s.Sweep(Epoch.Add(63*time.Second), time.Minute); g != 1 { // "gone", but not "long", which is cached
		t.Fatalf("%d guards removed, want 1", g)
	}
	if r := s.Put("long", entryAt(0, 0, time.Minute, time.Minute)); r != OlderVersion {
		t.Fatalf("the guard of a cached key is gone: %s", r)
	}
}
