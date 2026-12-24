// Unit tests for cache.go: the versioned cache: TTL, floors, proofs of freshness, hold-off.
//
// Author: Animesh Kumar Dubey

package crossregion

import (
	"testing"
	"time"
)

func row(v int64) Row { return Row{Key: "k", Value: "v", Version: v} }

func TestCacheEntryExpiresAtItsTTL(t *testing.T) {
	c := NewCache(time.Second, time.Minute, 0, 0)
	c.Put(row(1), 1, at(0))
	if _, ok := c.Get("k", at(999*time.Millisecond)); !ok {
		t.Fatal("gone before the TTL")
	}
	if _, ok := c.Get("k", at(time.Second)); ok || c.Len() != 0 {
		t.Fatal("still there at the TTL")
	}
}

func TestDeleteRefusesOlderFillsAndKeepsNewerEntries(t *testing.T) {
	c := NewCache(time.Minute, time.Minute, 0, 0)
	c.Put(row(3), 3, at(0))
	c.Delete("k", 5, at(0))
	if _, ok := c.Get("k", at(0)); ok {
		t.Fatal("the delete left the entry")
	}
	if got := c.Put(row(3), 4, at(0)); got != TooOld {
		t.Fatalf("a value read at 4 after the delete of 5: %s", got)
	}
	if got := c.Put(row(5), 5, at(0)); got != Stored {
		t.Fatalf("a value read at 5: %s", got)
	}
	c.Delete("k", 4, at(0)) // late, and older than what is cached
	if e, ok := c.Get("k", at(0)); !ok || e.Version != 5 {
		t.Fatal("an older delete removed a newer entry")
	}
	if got := c.Put(row(3), 4, at(0)); got != TooOld {
		t.Fatalf("the older delete lowered the floor: %s", got)
	}
	if got := c.Put(Row{Key: "other", Version: 1}, 1, at(0)); got != Stored {
		t.Fatalf("the floor of one key refused another: %s", got)
	}
}

func TestPutNeverReplacesANewerVersion(t *testing.T) {
	c := NewCache(time.Second, time.Minute, 0, 0)
	c.Put(row(7), 7, at(0))
	if got := c.Put(row(6), 6, at(0)); got != OlderCached {
		t.Fatalf("an older version: %s", got)
	}
	if got := c.Put(row(6), 6, at(2*time.Second)); got != Stored {
		t.Fatalf("an expired entry must not refuse: %s", got)
	}
}

func TestPlainDeleteLeavesNothingBehind(t *testing.T) {
	c := NewCache(time.Minute, time.Minute, 0, 0)
	c.Put(row(9), 9, at(0))
	c.Delete("k", 0, at(0))
	if c.Len() != 0 {
		t.Fatal("a plain delete removes whatever is there")
	}
	if got := c.Put(row(1), 1, at(0)); got != Stored {
		t.Fatalf("a plain delete cannot refuse an old fill: %s", got)
	}
}

func TestAppliedDeletesProveSurvivingEntriesFresh(t *testing.T) {
	c := NewCache(time.Minute, time.Minute, 0, 0)
	c.Put(row(1), 1, at(0))
	c.Applied(8)
	c.Applied(6) // never goes back
	if e, _ := c.Get("k", at(0)); e.AsOf != 8 {
		t.Fatalf("as of %d, want 8", e.AsOf)
	}
	c.LostDelete()
	c.Applied(12)
	if e, _ := c.Get("k", at(0)); e.AsOf != 8 {
		t.Fatalf("as of %d: a lost delete must freeze the proof", e.AsOf)
	}
	if n := c.Flush(12); n != 1 {
		t.Fatalf("flushed %d entries", n)
	}
	if got := c.Put(row(1), 11, at(0)); got != TooOld {
		t.Fatalf("a fill from before the flush: %s", got)
	}
	c.Put(row(12), 12, at(0))
	c.Applied(20)
	if e, _ := c.Get("k", at(0)); e.AsOf != 20 {
		t.Fatalf("as of %d: a flush repairs the proof", e.AsOf)
	}
}

func TestOldFloorsAreForgottenWithoutLettingOldValuesIn(t *testing.T) {
	c := NewCache(time.Minute, 10*time.Second, time.Second, 0)
	c.Delete("k", 5, at(0))
	c.Applied(5)
	c.Delete("later", 9, at(5*time.Second)) // a local write the stream has not brought yet
	c.Delete("x", 6, at(11*time.Second))
	if len(c.floors) != 2 || len(c.order) != 2 || len(c.holds) != 2 {
		t.Fatalf("%d floors, %d in order, %d holds; the first should be forgotten", len(c.floors), len(c.order), len(c.holds))
	}
	if got := c.Put(row(4), 4, at(11*time.Second)); got != TooOld {
		t.Fatalf("a fill from before the forgotten delete: %s", got)
	}
	c.Delete("y", 7, at(16*time.Second))
	if c.minAsOf != 5 {
		t.Fatalf("minAsOf %d: a floor ahead of the stream must not block every local fill", c.minAsOf)
	}
	// A key deleted twice keeps the younger floor.
	c.Delete("z", 6, at(20*time.Second))
	c.Delete("z", 8, at(25*time.Second))
	c.Delete("w", 6, at(31*time.Second))
	if c.floors["z"].pos != 8 {
		t.Fatalf("floor of z is %d", c.floors["z"].pos)
	}
}

func TestAddHoldsOffAfterADeleteAndNeverReplaces(t *testing.T) {
	c := NewCache(time.Minute, time.Minute, 2*time.Second, 0)
	c.Delete("k", 0, at(0))
	if got := c.Add(row(1), 1, at(1999*time.Millisecond)); got != HeldOff {
		t.Fatalf("inside the hold-off: %s", got)
	}
	if got := c.Put(row(2), 2, at(time.Second)); got != Stored {
		t.Fatalf("a database read is not held off: %s", got)
	}
	if got := c.Add(row(1), 1, at(3*time.Second)); got != NotAdded {
		t.Fatalf("on a cached key: %s", got)
	}
	if got := c.Add(Row{Key: "new", Version: 1}, 1, at(3*time.Second)); got != Stored {
		t.Fatalf("on a free key: %s", got)
	}
}
