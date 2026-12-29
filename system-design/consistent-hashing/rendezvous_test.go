// Unit tests for rendezvous.go in the consistent-hashing package.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"testing"
)

func TestRendezvousOwnerHasTheHighestScore(t *testing.T) {
	h := NewRendezvous("a", "b", "c", "d")
	for _, k := range keys(200) {
		owner, err := h.Get(k)
		if err != nil {
			t.Fatal(err)
		}
		for _, n := range []string{"a", "b", "c", "d"} {
			if Score(n, k) > Score(owner, k) {
				t.Fatalf("%s: %s scores higher than owner %s", k, n, owner)
			}
		}
	}
}

func TestRendezvousRemovalMovesKeysToRunnerUp(t *testing.T) {
	h := NewRendezvous("a", "b", "c", "d")
	ks := keys(2000)
	tops := map[string][]string{}
	for _, k := range ks {
		tops[k], _ = h.Top(k, 2)
	}
	if !h.Remove("b") || h.Remove("b") {
		t.Fatal("Remove result wrong")
	}
	for _, k := range ks {
		got, _ := h.Get(k)
		want := tops[k][0]
		if want == "b" {
			want = tops[k][1]
		}
		if got != want {
			t.Fatalf("%s: got %s, want %s", k, got, want)
		}
	}
}

func TestRendezvousAddMovesAboutOneNth(t *testing.T) {
	ks := keys(5000)
	m, _ := MeasureMovement(NewRendezvous("a", "b", "c", "d"), NewRendezvous("a", "b", "c", "d", "e"), []string{"a", "b", "c", "d"}, ks)
	if m.BetweenSurvivors != 0 || m.MovedPermille < 150 || m.MovedPermille > 250 {
		t.Fatalf("%+v", m)
	}
}

func TestRendezvousErrors(t *testing.T) {
	h := NewRendezvous()
	if _, err := h.Get("k"); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty: %v", err)
	}
	if err := h.Add(""); !errors.Is(err, ErrBadNodeName) {
		t.Fatalf("empty name: %v", err)
	}
	_ = h.Add("b")
	_ = h.Add("a")
	if err := h.Add("a"); !errors.Is(err, ErrDuplicateNode) {
		t.Fatalf("duplicate: %v", err)
	}
	if _, err := h.Top("k", 3); !errors.Is(err, ErrTooFewNodes) {
		t.Fatalf("too many: %v", err)
	}
	top, _ := h.Top("k", 2)
	if len(top) != 2 || top[0] == top[1] {
		t.Fatalf("top %v", top)
	}
	if Score("ab", "c") == Score("a", "bc") {
		t.Fatal("separator missing from score input")
	}
}

// Get used to sort every score to find the largest. It must agree with Top
// and allocate nothing beyond what computing the scores does.
func TestRendezvousGetOnlyScansTheScores(t *testing.T) {
	names := keys(100)
	h := NewRendezvous(names...)
	for _, k := range keys(300) {
		top, _ := h.Top(k, 1)
		if got, _ := h.Get(k); got != top[0] {
			t.Fatalf("%s: Get %s, Top %s", k, got, top[0])
		}
	}
	var sink uint64
	scores := testing.AllocsPerRun(50, func() {
		for _, n := range names {
			sink += Score(n, "user-42")
		}
	})
	if get := testing.AllocsPerRun(50, func() { _, _ = h.Get("user-42") }); get > scores {
		t.Fatalf("Get allocates %v times, scoring %d nodes %v times", get, len(names), scores)
	}
}
