// Unit tests for cacheaside.go in the distributed-cache package.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"testing"
	"time"
)

func TestCacheAsideMissThenHit(t *testing.T) {
	clk, nodes := cluster(100)
	c := client(t, clk, nodes, nil, NewCounter(0))
	db := NewSlowDB(map[string]string{"user:1": "Ada"}, 5*time.Millisecond, clk.Advance)
	a := NewCacheAside(c, db, time.Minute)
	for i := 0; i < 3; i++ {
		if v, err := a.Get("user:1"); v != "Ada" || err != nil {
			t.Fatalf("read %d: %q %v", i, v, err)
		}
	}
	if db.Reads() != 1 {
		t.Fatalf("db reads %d, want 1", db.Reads())
	}
	if clk.Now().Sub(t0) != 5*time.Millisecond {
		t.Fatalf("simulated db time %v", clk.Now().Sub(t0))
	}
	st := a.Stats()
	if st.Hits != 2 || st.Misses != 1 || st.HitPermille != 666 {
		t.Fatalf("stats %+v", st)
	}
	if _, err := a.Get("user:404"); !errors.Is(err, ErrNotFound) {
		t.Fatalf("missing row: %v", err)
	}
}

func TestCacheAsideUpdateInvalidates(t *testing.T) {
	clk, nodes := cluster(100)
	c := client(t, clk, nodes, nil, NewCounter(0))
	db := NewSlowDB(map[string]string{"k": "v1"}, 0, nil)
	a := NewCacheAside(c, db, time.Minute)
	a.Get("k")
	if err := a.Update("k", "v2"); err != nil {
		t.Fatal(err)
	}
	if v, _ := a.Get("k"); v != "v2" {
		t.Fatalf("got %s after update", v)
	}
	if db.Writes() != 1 || db.Reads() != 2 {
		t.Fatalf("db reads %d writes %d", db.Reads(), db.Writes())
	}
}

func TestCacheAsideTTLExpiryReloads(t *testing.T) {
	clk, nodes := cluster(100)
	c := client(t, clk, nodes, nil, NewCounter(0))
	db := NewSlowDB(map[string]string{"k": "v"}, 0, nil)
	a := NewCacheAside(c, db, time.Minute)
	a.Get("k")
	clk.Advance(time.Minute)
	a.Get("k")
	if db.Reads() != 2 {
		t.Fatalf("db reads %d", db.Reads())
	}
}

func TestCacheAsideFallsBackToDatabaseWhenCacheIsDown(t *testing.T) {
	clk, nodes := cluster(100)
	c := client(t, clk, nodes, nil, NewCounter(0))
	for _, n := range nodes {
		n.SetDown(true)
	}
	a := NewCacheAside(c, NewSlowDB(map[string]string{"k": "v"}, 0, nil), time.Minute)
	if v, err := a.Get("k"); v != "v" || err != nil {
		t.Fatalf("got %q %v", v, err)
	}
	if st := a.Stats(); st.CacheErrors != 1 || st.Misses != 1 {
		t.Fatalf("stats %+v", st)
	}
	if a.Stats().HitPermille != 0 || (NewCacheAside(c, nil, 0).Stats() != AsideStats{}) {
		t.Fatal("empty stats")
	}
}
