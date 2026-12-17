// Unit tests for hotkeys.go: the Space-Saving top-k and key salting.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"fmt"
	"testing"
)

func TestTopKFindsTheHeavyHitters(t *testing.T) {
	// 20 counters guarantee every key above 1/20 of the stream (here 335
	// of 6,700) is found: hot-a and hot-b. hot-c (200) is below that line,
	// so the table may or may not hold it.
	tk := NewTopK(20)
	for i := 0; i < 5000; i++ {
		tk.Observe(fmt.Sprintf("light-%d", i))
		if i%5 == 0 {
			tk.Observe("hot-a") // 1,000
		}
		if i%10 == 0 {
			tk.Observe("hot-b") // 500
		}
		if i%25 == 0 {
			tk.Observe("hot-c") // 200
		}
	}
	top := tk.Top(2)
	if len(top) != 2 || top[0].Key != "hot-a" || top[1].Key != "hot-b" {
		t.Fatalf("top %+v", top)
	}
	// Space-Saving never undercounts, and Count - Error never overcounts.
	for _, e := range top {
		trueCount := map[string]uint64{"hot-a": 1000, "hot-b": 500, "hot-c": 200}[e.Key]
		if e.Count < trueCount || e.Count-e.Error > trueCount {
			t.Fatalf("%+v vs true %d", e, trueCount)
		}
	}
	if tk.Total() != 6700 {
		t.Fatalf("total %d", tk.Total())
	}
	if !tk.IsHot("hot-a", 0.1, 100) || tk.IsHot("hot-c", 0.1, 100) || tk.IsHot("light-3", 0.0001, 1) {
		t.Fatal("IsHot")
	}
	if tk.IsHot("hot-a", 0.1, 100000) {
		t.Fatal("hot before enough observations")
	}
	if got := tk.Top(-1); len(got) != 20 {
		t.Fatalf("Top(-1) = %d entries", len(got))
	}
}

func TestTopKIsDeterministic(t *testing.T) {
	run := func() []KeyCount {
		tk := NewTopK(4)
		for i := 0; i < 1000; i++ {
			tk.Observe(fmt.Sprintf("k%d", i%37))
		}
		return tk.Top(4)
	}
	a, b := run(), run()
	for i := range a {
		if a[i] != b[i] {
			t.Fatalf("%v vs %v", a, b)
		}
	}
}

func TestSaltingSpreadsAHotKeyOverNodes(t *testing.T) {
	r := NewRing(160, "a", "b", "c", "d", "e")
	perNode := map[string]int{}
	for _, sk := range SaltedKeys("celebrity", 8) {
		n, _ := r.Get(sk)
		perNode[n]++
	}
	busiest := 0
	for _, c := range perNode {
		busiest = max(busiest, c)
	}
	// Unsalted, one node takes every read; salted, no node takes more
	// than half of them (each copy is placed independently, like any key).
	if len(perNode) < 3 || busiest > 4 {
		t.Fatalf("8 salted copies: %v", perNode)
	}
	if SaltedKey("k", 3) != "k~3" {
		t.Fatal(SaltedKey("k", 3))
	}
}
