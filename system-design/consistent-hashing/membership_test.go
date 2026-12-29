// Unit tests for membership.go: the life cycle of a node and which ring
// reads and writes use at each step.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"testing"
)

func TestJoinWritesBeforeReads(t *testing.T) {
	m := NewMembership(100, Nodes("a", "b", "c")...)
	v1 := m.View()
	if v1.Version != 1 || len(v1.Members()) != 3 {
		t.Fatalf("%+v", v1)
	}
	v2, err := m.BeginJoin(Node{Name: "d"})
	if err != nil || v2.Version != 2 {
		t.Fatalf("%v %v", v2, err)
	}
	if st, _ := v2.State("d"); st != StateJoining {
		t.Fatalf("state %s", st)
	}
	readsToD, writesToD := 0, 0
	for _, k := range keys(2000) {
		if v2.Owns("d", k, 2, false) {
			readsToD++
		}
		if v2.Owns("d", k, 2, true) {
			writesToD++
		}
		// The future owners are always a subset of the write owners.
		w, _ := v2.WriteOwners(k, 2)
		f, _ := v2.FutureRing().Replicas(k, 2)
		for _, n := range f {
			if !contains(w, n) {
				t.Fatalf("%s: future owner %s missing from writes %v", k, n, w)
			}
		}
	}
	if readsToD != 0 || writesToD < 700 { // d will hold about half of all keys (2 copies over 4 nodes)
		t.Fatalf("reads to d %d, writes to d %d", readsToD, writesToD)
	}
	v3, _ := m.FinishJoin("d")
	if v3.Version != 3 || v3.ReadRing().Len() != 4 {
		t.Fatalf("%+v", v3)
	}
	// The old view is immutable: clients holding it still see 3 readers.
	if v2.ReadRing().Len() != 3 || v1.ReadRing().Len() != 3 {
		t.Fatal("an old view changed")
	}
}

func TestLeaveKeepsServingReadsUntilFinished(t *testing.T) {
	m := NewMembership(100, Nodes("a", "b", "c", "d")...)
	v, _ := m.BeginLeave("b")
	reads := 0
	for _, k := range keys(2000) {
		if v.Owns("b", k, 1, false) {
			reads++
		}
	}
	if reads < 300 || v.FutureRing().Has("b") {
		t.Fatalf("leaving b serves %d reads; on the future ring: %v", reads, v.FutureRing().Has("b"))
	}
	v, _ = m.FinishLeave("b")
	if _, ok := v.State("b"); ok || v.ReadRing().Has("b") {
		t.Fatal("b still a member")
	}
}

func TestMembershipTransitionsAreChecked(t *testing.T) {
	m := NewMembership(10, Nodes("a", "b")...)
	cases := []struct {
		name string
		err  error
		do   func() (*View, error)
	}{
		{"finish a join that never started", ErrBadTransition, func() (*View, error) { return m.FinishJoin("a") }},
		{"finish a leave that never started", ErrBadTransition, func() (*View, error) { return m.FinishLeave("a") }},
		{"join twice", ErrDuplicateNode, func() (*View, error) { return m.BeginJoin(Node{Name: "a"}) }},
		{"join without a name", ErrBadNodeName, func() (*View, error) { return m.BeginJoin(Node{}) }},
		{"join with a bad weight", ErrBadWeight, func() (*View, error) { return m.BeginJoin(Node{Name: "z", Weight: -2}) }},
		{"leave an unknown node", ErrNoSuchNode, func() (*View, error) { return m.BeginLeave("x") }},
		{"remove an unknown node", ErrNoSuchNode, func() (*View, error) { return m.Remove("x") }},
	}
	for _, c := range cases {
		if _, err := c.do(); !errors.Is(err, c.err) {
			t.Fatalf("%s: %v, want %v", c.name, err, c.err)
		}
	}
	if m.View().Version != 1 {
		t.Fatalf("failed changes bumped the version to %d", m.View().Version)
	}
	_, _ = m.BeginLeave("b")
	if _, err := m.BeginLeave("b"); !errors.Is(err, ErrBadTransition) {
		t.Fatalf("leave twice: %v", err)
	}
	if v, err := m.Remove("b"); err != nil || v.Version != 3 {
		t.Fatalf("remove a leaving node: %v %v", v, err)
	}
	if v, _ := m.Remove("a"); v.ReadRing().Len() != 0 {
		t.Fatal("not empty")
	}
	if _, err := m.View().ReadOwners("k", 1); !errors.Is(err, ErrEmptyRing) {
		t.Fatalf("empty: %v", err)
	}
}

func TestOwnersClampToClusterSize(t *testing.T) {
	m := NewMembership(10, Nodes("a", "b")...)
	got, err := m.View().ReadOwners("k", 3)
	if err != nil || len(got) != 2 {
		t.Fatalf("%v %v", got, err)
	}
}

// A node with a bad weight used to be counted as an active member while it
// was on neither ring.
func TestNewMembershipSkipsBadNodes(t *testing.T) {
	v := NewMembership(10, Node{Name: "a"}, Node{Name: "heavy", Weight: MaxWeight + 1}, Node{Name: ""}, Node{Name: "x\x00y"}).View()
	if got := v.Members(); len(got) != 1 || got[0] != "a" {
		t.Fatalf("members %q", got)
	}
}
