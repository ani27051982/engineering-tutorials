// Unit tests for store.go in the distributed-cache package.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"testing"
	"time"
)

func TestStoreEvictsLeastRecentlyUsed(t *testing.T) {
	s := NewStore(2, NewFakeClock(t0))
	s.Set("a", "1", 1, 0)
	s.Set("b", "2", 1, 0)
	s.Get("a") // a is now more recent than b
	s.Set("c", "3", 1, 0)
	if _, ok := s.Get("b"); ok {
		t.Fatal("b should have been evicted")
	}
	if _, ok := s.Get("a"); !ok {
		t.Fatal("a was used recently and must stay")
	}
	if st := s.Stats(); st.Evictions != 1 || st.Keys != 2 {
		t.Fatalf("stats %+v", st)
	}
}

func TestStoreTTLExpiresExactlyAtDeadline(t *testing.T) {
	clk := NewFakeClock(t0)
	s := NewStore(10, clk)
	s.Set("k", "v", 1, 10*time.Second)
	clk.Advance(10*time.Second - time.Nanosecond)
	if _, ok := s.Get("k"); !ok {
		t.Fatal("expired too early")
	}
	clk.Advance(time.Nanosecond)
	if _, ok := s.Get("k"); ok {
		t.Fatal("served at its deadline")
	}
	if st := s.Stats(); st.Expirations != 1 || st.Keys != 0 {
		t.Fatalf("stats %+v", st)
	}
	s.Set("forever", "v", 1, 0)
	clk.Advance(1000 * time.Hour)
	if _, ok := s.Get("forever"); !ok {
		t.Fatal("ttl 0 must mean no expiry")
	}
}

func TestStoreVersionsRejectStaleWrites(t *testing.T) {
	s := NewStore(10, NewFakeClock(t0))
	if !s.Set("k", "new", 5, 0) {
		t.Fatal("first write rejected")
	}
	if s.Set("k", "old", 4, 0) {
		t.Fatal("stale write applied")
	}
	if !s.Set("k", "new", 5, 0) {
		t.Fatal("retry of the same version must be accepted")
	}
	if e, _ := s.Get("k"); e.Value != "new" || e.Version != 5 {
		t.Fatalf("got %+v", e)
	}
	if s.Stats().StaleWrites != 1 {
		t.Fatalf("stats %+v", s.Stats())
	}
}

func TestStoreTombstoneBlocksOlderWritesUntilItExpires(t *testing.T) {
	clk := NewFakeClock(t0)
	s := NewStore(10, clk)
	s.Set("k", "v", 1, 0)
	if !s.Delete("k", 3, time.Minute) {
		t.Fatal("delete rejected")
	}
	if _, ok := s.Get("k"); ok {
		t.Fatal("deleted key served")
	}
	if s.Set("k", "late", 2, 0) {
		t.Fatal("older write resurrected a deleted key")
	}
	if s.Delete("k", 2, time.Minute) {
		t.Fatal("older delete applied")
	}
	clk.Advance(time.Minute)
	if !s.Set("k", "late", 2, 0) {
		t.Fatal("after the tombstone expires any write is accepted")
	}
}

func TestStoreWipeAndMinimumCapacity(t *testing.T) {
	s := NewStore(0, nil) // capacity 0 becomes 1, nil clock is the system clock
	s.Set("a", "1", 1, 0)
	s.Set("b", "2", 1, 0)
	if got := s.Keys(); len(got) != 1 || got[0] != "b" {
		t.Fatalf("keys %v", got)
	}
	s.Wipe()
	if s.Stats().Keys != 0 {
		t.Fatal("wipe left keys")
	}
}

func TestLRUPeekDoesNotChangeOrder(t *testing.T) {
	l := newLRU[int](2)
	l.put("a", 1)
	l.put("b", 2)
	if v, ok := l.peek("a"); !ok || v != 1 {
		t.Fatal("peek")
	}
	l.put("c", 3) // a is still least recent
	if _, ok := l.peek("a"); ok {
		t.Fatal("peek must not refresh recency")
	}
	if _, ok := l.peek("zz"); ok || l.remove("zz") {
		t.Fatal("missing key")
	}
	if n := l.put("c", 4); n != 0 {
		t.Fatal("replacing must not evict")
	}
}
