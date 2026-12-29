// Unit tests for ring.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"fmt"
	"strings"
	"testing"
)

func keys(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("key-%d", i)
	}
	return out
}

func TestRingGetIsStickyAndCoversEveryNode(t *testing.T) {
	r := NewRing(100, "a", "b", "c")
	seen := map[string]bool{}
	for _, k := range keys(300) {
		first, err := r.Get(k)
		if err != nil {
			t.Fatal(err)
		}
		if again, _ := r.Get(k); again != first {
			t.Fatalf("%s moved from %s to %s", k, first, again)
		}
		seen[first] = true
	}
	if len(seen) != 3 {
		t.Fatalf("only %v received keys", seen)
	}
}

func TestRingEmptyAndErrors(t *testing.T) {
	r := NewRing(0) // vnodes < 1 becomes 1
	if r.VNodes() != 1 {
		t.Fatalf("vnodes = %d", r.VNodes())
	}
	if _, err := r.Get("x"); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("Get on empty ring: %v", err)
	}
	if _, err := r.Replicas("x", 1); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("Replicas on empty ring: %v", err)
	}
	if r.NextPoints("x", 2) != nil {
		t.Fatal("NextPoints on empty ring")
	}
	if err := r.Add(""); !errors.Is(err, ErrBadNodeName) {
		t.Fatalf("Add empty: %v", err)
	}
	if err := r.Add("a"); err != nil {
		t.Fatal(err)
	}
	if err := r.Add("a"); !errors.Is(err, ErrDuplicateNode) {
		t.Fatalf("duplicate Add: %v", err)
	}
	if r.Remove("missing") {
		t.Fatal("removed a node that was never added")
	}
	if !r.Has("a") || r.Len() != 1 {
		t.Fatal("membership wrong")
	}
}

func TestRingAddingANodeMovesKeysOnlyToIt(t *testing.T) {
	r := NewRing(160, "a", "b", "c", "d")
	ks := keys(4000)
	before, _ := Assign(r, ks)
	_ = r.Add("e")
	after, _ := Assign(r, ks)
	moved := 0
	for i := range ks {
		if before[i] != after[i] {
			if after[i] != "e" {
				t.Fatalf("%s moved between old nodes %s -> %s", ks[i], before[i], after[i])
			}
			moved++
		}
	}
	if pct := moved * 100 / len(ks); pct < 14 || pct > 26 { // ideal 20%
		t.Fatalf("moved %d%%", pct)
	}
}

func TestRingRemovingANodeMovesOnlyItsKeys(t *testing.T) {
	r := NewRing(160, "a", "b", "c")
	ks := keys(3000)
	before, _ := Assign(r, ks)
	r.Remove("b")
	after, _ := Assign(r, ks)
	gained := map[string]int{}
	for i := range ks {
		if before[i] != "b" && after[i] != before[i] {
			t.Fatalf("%s moved although %s is still there", ks[i], before[i])
		}
		if before[i] == "b" {
			gained[after[i]]++
		}
	}
	// b's points were scattered, so its keys spread over both survivors.
	if gained["a"] == 0 || gained["c"] == 0 {
		t.Fatalf("b's keys all went to one node: %v", gained)
	}
}

func TestRingIsIndependentOfInsertionOrder(t *testing.T) {
	x := NewRing(50, "a", "b", "c")
	y := NewRing(50, "c", "a", "b")
	for _, k := range keys(500) {
		gx, _ := x.Get(k)
		gy, _ := y.Get(k)
		if gx != gy {
			t.Fatalf("%s: %s vs %s", k, gx, gy)
		}
	}
}

func TestReplicasAreDistinctAndStartWithOwner(t *testing.T) {
	r := NewRing(160, "a", "b", "c", "d", "e")
	for _, k := range keys(500) {
		reps, err := r.Replicas(k, 3)
		if err != nil {
			t.Fatal(err)
		}
		owner, _ := r.Get(k)
		if reps[0] != owner {
			t.Fatalf("%s: first replica %s is not the owner %s", k, reps[0], owner)
		}
		if reps[0] == reps[1] || reps[1] == reps[2] || reps[0] == reps[2] {
			t.Fatalf("%s: duplicate replicas %v", k, reps)
		}
	}
	if _, err := r.Replicas("k", 6); !errors.Is(err, ErrTooFewNodes) {
		t.Fatalf("6 replicas of 5 nodes: %v", err)
	}
	if _, err := r.Replicas("k", 0); !errors.Is(err, ErrTooFewNodes) {
		t.Fatalf("0 replicas: %v", err)
	}
	all, _ := r.Replicas("k", 5)
	if len(all) != 5 {
		t.Fatalf("all replicas: %v", all)
	}
}

// When a replica's node fails, the surviving copies stay in the list and
// the next node clockwise is appended: only one new copy must be made.
func TestReplicasAfterFailureKeepSurvivors(t *testing.T) {
	r := NewRing(160, "a", "b", "c", "d", "e")
	for _, k := range keys(300) {
		before, _ := r.Replicas(k, 3)
		fail := before[1]
		r2 := NewRing(160, "a", "b", "c", "d", "e")
		r2.Remove(fail)
		after, _ := r2.Replicas(k, 3)
		if after[0] != before[0] || after[1] != before[2] {
			t.Fatalf("%s: %v -> %v after %s failed", k, before, after, fail)
		}
	}
}

func TestNextPointsCanRepeatAMachine(t *testing.T) {
	r := NewRing(160, "a", "b", "c")
	repeats := 0
	for _, k := range keys(1000) {
		p := r.NextPoints(k, 2)
		if len(p) != 2 {
			t.Fatalf("got %v", p)
		}
		if p[0] == p[1] {
			repeats++
		}
	}
	// With 3 nodes the next virtual node is the same machine ~1/3 of the time.
	if repeats < 200 {
		t.Fatalf("only %d repeats; the naive walk should often repeat", repeats)
	}
}

func TestSharesSumToTheWholeRing(t *testing.T) {
	for _, v := range []int{1, 10, 160} {
		r := NewRing(v, "a", "b", "c", "d")
		total := 0
		for _, s := range r.SharesPPM() {
			total += s
		}
		// Integer division per node loses under 1 ppm each.
		if total < 999_996 || total > 1_000_000 {
			t.Fatalf("vnodes %d: shares sum to %d", v, total)
		}
	}
	if s := NewRing(1, "solo").SharesPPM(); s["solo"] != 1_000_000 {
		t.Fatalf("one point owns the whole ring: %v", s)
	}
	if len(NewRing(3).SharesPPM()) != 0 {
		t.Fatal("empty ring has shares")
	}
	if got := NewRing(3, "b", "a").Nodes(); got[0] != "a" || got[1] != "b" {
		t.Fatalf("Nodes not sorted: %v", got)
	}
}

func TestNodeNamesMustBeShortPrintableText(t *testing.T) {
	r := NewRing(1)
	for _, bad := range []string{"a\x00x", "a\nb", "\u0085", "a\xff", strings.Repeat("n", MaxNodeName+1)} {
		if err := r.Add(bad); !errors.Is(err, ErrBadNodeName) {
			t.Fatalf("%q: %v", bad, err)
		}
	}
	for _, good := range []string{"10.0.0.7:6379", "zone a/node 1", "k\u00f6ln", strings.Repeat("n", MaxNodeName)} {
		if err := r.Add(good); err != nil {
			t.Fatalf("%q: %v", good, err)
		}
	}
}
