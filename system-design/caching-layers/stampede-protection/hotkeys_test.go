// Unit tests for the hot-key tracker, refresh-ahead, the warmer, the
// traffic ramp and the near cache.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"fmt"
	"math/rand/v2"
	"testing"
	"time"
)

func TestTopKFindsEveryKeyAboveNOverK(t *testing.T) {
	tk := NewTopK(20)
	rng := rand.New(rand.NewPCG(1, 2))
	counts := map[string]int{}
	// Five heavy keys with 10% each, then a long tail.
	for i := 0; i < 20000; i++ {
		var k string
		if rng.Float64() < 0.5 {
			k = fmt.Sprintf("heavy-%d", rng.IntN(5))
		} else {
			k = fmt.Sprintf("tail-%d", rng.IntN(5000))
		}
		counts[k]++
		tk.Add(k)
	}
	if tk.Total() != 20000 {
		t.Fatalf("total %d", tk.Total())
	}
	top := tk.Top(5)
	found := map[string]bool{}
	for _, kc := range top {
		found[kc.Key] = true
		if kc.Count < uint64(counts[kc.Key]) || kc.Count-kc.Error > uint64(counts[kc.Key]) {
			t.Fatalf("%s: estimate %d (error %d) does not bound true count %d", kc.Key, kc.Count, kc.Error, counts[kc.Key])
		}
	}
	for i := 0; i < 5; i++ {
		if !found[fmt.Sprintf("heavy-%d", i)] {
			t.Fatalf("heavy-%d missing from top 5: %+v", i, top)
		}
	}
}

func TestRefreshDueListsMissingAndSoonExpiringKeys(t *testing.T) {
	s := NewStore(1)
	now := Epoch
	s.Put("soon", Entry{Value: "a", Version: 1, FreshUntil: now.Add(500 * time.Millisecond)})
	s.Put("later", Entry{Value: "b", Version: 1, FreshUntil: now.Add(10 * time.Second)})
	got := RefreshDue(s, []string{"soon", "later", "missing"}, time.Second, now)
	if fmt.Sprint(got) != "[soon missing]" {
		t.Fatalf("due %v", got)
	}
}

func TestWarmerRespectsRateAndConcurrency(t *testing.T) {
	keys := []string{"a", "b", "c", "d", "e"}
	w := NewWarmer(keys, 2, 2, Epoch) // 2 keys/s, 2 at a time
	if k, ok := w.Next(Epoch); !ok || k != "a" {
		t.Fatalf("first key %q %v", k, ok)
	}
	if _, ok := w.Next(Epoch); ok {
		t.Fatal("rate limit allowed a second key at t=0")
	}
	if want := Epoch.Add(500 * time.Millisecond); !w.NextAt().Equal(want) {
		t.Fatalf("NextAt %v want %v", w.NextAt(), want)
	}
	if _, ok := w.Next(Epoch.Add(500 * time.Millisecond)); !ok {
		t.Fatal("second key not allowed at 0.5 s")
	}
	if _, ok := w.Next(Epoch.Add(5 * time.Second)); ok {
		t.Fatal("concurrency limit of 2 allowed a third load")
	}
	w.Done()
	w.Done()
	n := 2
	for {
		if _, ok := w.Next(Epoch.Add(5 * time.Second)); !ok {
			break
		}
		n++
		w.Done()
	}
	if n != 5 || !w.Finished() || !w.NextAt().IsZero() {
		t.Fatalf("issued %d finished %v", n, w.Finished())
	}
}

func TestRampMovesTrafficLinearlyAndKeepsUsersSticky(t *testing.T) {
	r := Ramp{Start: Epoch.Add(5 * time.Second), Duration: 10 * time.Second}
	for _, c := range []struct {
		at   time.Duration
		want float64
	}{{0, 0}, {5 * time.Second, 0}, {10 * time.Second, 0.5}, {15 * time.Second, 1}, {time.Minute, 1}} {
		if got := r.Share(Epoch.Add(c.at)); got != c.want {
			t.Fatalf("share at %v = %v want %v", c.at, got, c.want)
		}
	}
	// A user routed to the new side stays there as the share grows.
	u := 0.3
	if r.Routes(Epoch.Add(7*time.Second), u) {
		t.Fatal("u=0.3 routed at share 0.2")
	}
	for s := 9; s <= 20; s++ {
		if !r.Routes(Epoch.Add(time.Duration(s)*time.Second), u) {
			t.Fatalf("u=0.3 not routed at %d s", s)
		}
	}
}

func TestNearCacheKeepsOnlyHotKeysForItsTTL(t *testing.T) {
	n := NewNearCache([]string{"hot"}, time.Second)
	n.Put("hot", Entry{Value: "h"}, Epoch)
	n.Put("cold", Entry{Value: "c"}, Epoch)
	if e, ok := n.Get("hot", Epoch.Add(999*time.Millisecond)); !ok || e.Value != "h" {
		t.Fatal("hot key not near-cached")
	}
	if _, ok := n.Get("hot", Epoch.Add(time.Second)); ok {
		t.Fatal("hot key served past near-cache TTL")
	}
	if _, ok := n.Get("cold", Epoch); ok {
		t.Fatal("cold key near-cached")
	}
}
