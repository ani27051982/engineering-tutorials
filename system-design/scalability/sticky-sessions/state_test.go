// Unit tests for the stateful pieces: stick table, connection table, pool
// and drains, session store and Resolve, LRU cache.
//
// Author: Animesh Kumar Dubey
package sticky

import (
	"errors"
	"fmt"
	"testing"
	"time"
)

func TestStickTableTouchExpiryAndEviction(t *testing.T) {
	st := NewStickTable(30*time.Second, 2)
	if prev := st.Touch("a", "b1", "b2", Epoch); prev != (Stick{}) {
		t.Fatalf("new key returned %+v", prev)
	}
	if prev := st.Touch("a", "b3", "b4", Epoch.Add(time.Second)); prev != (Stick{Node: "b1", Secondary: "b2"}) {
		t.Fatalf("previous: %+v", prev)
	}
	if n, ok := st.Node("a", Epoch.Add(2*time.Second)); !ok || n != "b3" {
		t.Fatalf("node %s %v", n, ok)
	}
	if got := st.Active(Epoch.Add(2 * time.Second)); got["b3"] != 1 || got["b1"] != 0 {
		t.Fatalf("active %v", got)
	}
	// Idle timeout: 30 s after the last touch the session is not active any
	// more, but the table still knows where its cart is.
	if _, ok := st.Node("a", Epoch.Add(31*time.Second)); ok {
		t.Fatal("idle entry still active")
	}
	if got := st.Active(Epoch.Add(31 * time.Second)); len(got) != 0 {
		t.Fatalf("active after the idle timeout: %v", got)
	}
	if prev := st.Touch("a", "b1", "", Epoch.Add(31*time.Second)); prev != (Stick{Node: "b3", Secondary: "b4"}) {
		t.Fatalf("idle key returned %+v", prev)
	}
	// Size cap: the least recently seen entry is evicted.
	st.Touch("b", "b2", "", Epoch.Add(32*time.Second))
	st.Touch("c", "b2", "", Epoch.Add(33*time.Second))
	if st.Len() != 2 || st.Evicted() != 1 {
		t.Fatalf("len %d evicted %d", st.Len(), st.Evicted())
	}
	if _, ok := st.Node("a", Epoch.Add(33*time.Second)); ok {
		t.Fatal("the oldest entry should have been evicted")
	}
	// A day after its last request a session is forgotten.
	if prev := st.Touch("b", "b1", "", Epoch.Add(33*time.Second+SessionTTL)); prev != (Stick{}) || st.Len() != 1 {
		t.Fatalf("forgotten key returned %+v, %d entries", prev, st.Len())
	}
}

func TestConnTable(t *testing.T) {
	ct := NewConnTable()
	ct.Add(Conn{ID: "c2", User: "alice", Node: "b1", Since: Epoch})
	ct.Add(Conn{ID: "c1", User: "alice", Node: "b2", Since: Epoch})
	ct.Add(Conn{ID: "c3", User: "bob", Node: "b1", Since: Epoch})
	if l := ct.Lookup("alice"); len(l) != 2 {
		t.Fatalf("lookup %v", l)
	}
	if pn := ct.PerNode(); pn["b1"] != 2 || pn["b2"] != 1 {
		t.Fatalf("per node %v", pn)
	}
	if on := ct.OnNode("b1"); len(on) != 2 || on[0].ID != "c2" || on[1].ID != "c3" {
		t.Fatalf("on node %v", on)
	}
	ct.Remove("c2")
	ct.Remove("nope")
	if ct.Len() != 2 || len(ct.Lookup("alice")) != 1 || len(ct.Lookup("carol")) != 0 {
		t.Fatalf("after remove: %d", ct.Len())
	}
}

func TestPoolStatesAndDrain(t *testing.T) {
	p, clock := testPool(3)
	if !p.MarkDown("b1") || p.MarkDown("b1") || p.Up("b1") {
		t.Fatal("MarkDown should report the change once")
	}
	if err := p.Drain("b1", time.Minute); err == nil {
		t.Fatal("a down node cannot drain")
	}
	if !p.MarkUp("b1") || p.MarkUp("b1") {
		t.Fatal("MarkUp")
	}
	if err := p.Drain("nope", time.Minute); err == nil {
		t.Fatal("unknown node")
	}
	// b2 drains with one active session and one request in flight.
	p.Sticks.Touch("s1", "b2", "", clock.Now())
	p.Acquire("b2")
	if err := p.Drain("b2", 90*time.Second); err != nil {
		t.Fatal(err)
	}
	if !p.Up("b2") || !p.Draining("b2") || p.StateOf("b2") != StateDraining {
		t.Fatal("a draining node is still up for its sessions")
	}
	clock.Advance(10 * time.Second)
	if ev := p.Tick(); len(ev) != 0 {
		t.Fatalf("drain ended early: %v", ev)
	}
	// The session goes idle (the table's timeout is an hour here, so drop
	// the request and move the clock past the deadline instead).
	p.Release("b2")
	clock.Advance(80 * time.Second)
	ev := p.Tick()
	if len(ev) != 1 || ev[0].Reason != "deadline" || ev[0].Remaining != 1 || ev[0].AfterS != 90 {
		t.Fatalf("deadline: %+v", ev)
	}
	if p.StateOf("b2") != StateDrained || p.Up("b2") || p.MarkUp("b2") {
		t.Fatal("a drained node stays out")
	}
	for _, n := range p.Nodes() {
		if n == "b2" {
			t.Fatal("drained node still listed in Nodes")
		}
	}
	if len(p.All()) != 3 || len(p.Snapshot()) != 3 {
		t.Fatal("All and Snapshot keep drained nodes")
	}
	// b3 drains with nothing on it: it ends at the next tick as empty.
	_ = p.Drain("b3", time.Hour)
	if ev := p.Tick(); len(ev) != 1 || ev[0].Reason != "empty" {
		t.Fatalf("empty: %+v", ev)
	}
	// Adding a node again with the same id brings it back up.
	p.Add("b2", "http://x")
	if p.StateOf("b2") != StateUp || p.URL("b2") != "http://x" {
		t.Fatal("re-add")
	}
}

func TestStoreReplicaOrdering(t *testing.T) {
	st := NewStore()
	s := Session{ID: "u"}
	s.Add("a", Epoch)
	v1 := s
	s.Add("b", Epoch)
	v2 := s
	if !st.ApplyReplica(v2) || st.ApplyReplica(v1) || st.ApplyReplica(v2) {
		t.Fatal("only a newer copy may be applied")
	}
	got, _ := st.Get("u")
	if got.Version != 2 || !got.Replica {
		t.Fatalf("stored %+v", got)
	}
	if owned, replicas := st.Counts(); owned != 0 || replicas != 1 {
		t.Fatalf("counts %d %d", owned, replicas)
	}
	taken, ok := st.Take("u")
	if !ok || taken.Version != 2 {
		t.Fatal("take")
	}
	// The old owner keeps its copy as a replica, in case the answer gets lost.
	if left, ok := st.Get("u"); !ok || !left.Replica || left.Version != 2 {
		t.Fatalf("after the hand-over: %+v %v", left, ok)
	}
}

func TestSessionAddCapsItems(t *testing.T) {
	s := Session{ID: "u"}
	for i := 0; i < MaxItems+5; i++ {
		s.Add(fmt.Sprint(i), Epoch)
	}
	if len(s.Items) != MaxItems || s.Version != uint64(MaxItems+5) || s.Items[0] != "5" {
		t.Fatalf("items %d version %d first %s", len(s.Items), s.Version, s.Items[0])
	}
}

func TestResolve(t *testing.T) {
	with := func(id string, v int, replica bool) *Store {
		st := NewStore()
		s := Session{ID: id}
		for i := 0; i < v; i++ {
			s.Add(fmt.Sprint(i), Epoch)
		}
		if replica {
			st.ApplyReplica(s)
		} else if v > 0 {
			st.Put(s)
		}
		return st
	}
	peers := map[string]*Store{}
	down := map[string]bool{}
	pull := func(node, id string) (Session, bool, error) {
		if down[node] {
			return Session{}, false, errors.New("down")
		}
		s, ok := peers[node].Take(id)
		return s, ok, nil
	}
	cases := []struct {
		name    string
		local   *Store
		peers   map[string]*Store
		down    []string
		l       Lookup
		version uint64
		src     Source
	}{
		{"new", NewStore(), nil, nil, Lookup{ID: "u"}, 0, SourceNew},
		{"local", with("u", 2, false), nil, nil, Lookup{ID: "u", Existing: true}, 2, SourceLocal},
		{"lost", NewStore(), nil, nil, Lookup{ID: "u", Existing: true}, 0, SourceLost},
		{"pulled", NewStore(), map[string]*Store{"b1": with("u", 3, false)}, nil, Lookup{ID: "u", Existing: true, From: "b1", Migrate: true}, 3, SourcePulled},
		{"no migration", NewStore(), map[string]*Store{"b1": with("u", 3, false)}, nil, Lookup{ID: "u", Existing: true, From: "b1"}, 0, SourceLost},
		{"promoted replica", with("u", 3, true), map[string]*Store{"b1": NewStore()}, []string{"b1"}, Lookup{ID: "u", Existing: true, From: "b1", Migrate: true}, 3, SourceReplica},
		{"pull from the replica holder", NewStore(), map[string]*Store{"b1": NewStore(), "b4": with("u", 3, true)}, []string{"b1"}, Lookup{ID: "u", Existing: true, From: "b1", FromReplica: "b4", Migrate: true}, 3, SourcePulled},
		{"newer local copy wins", with("u", 4, true), map[string]*Store{"b1": with("u", 2, false)}, nil, Lookup{ID: "u", Existing: true, From: "b1", Migrate: true}, 4, SourcePulled},
	}
	for _, c := range cases {
		peers, down = c.peers, map[string]bool{}
		for _, d := range c.down {
			down[d] = true
		}
		s, src := Resolve(c.local, c.l, pull)
		if s.Version != c.version || src != c.src {
			t.Errorf("%s: got v%d %s, want v%d %s", c.name, s.Version, src, c.version, c.src)
		}
		if got, ok := c.local.Get("u"); ok != (c.version > 0) || got.Replica {
			t.Errorf("%s: a session with items must be stored as owned, an empty one not at all", c.name)
		}
	}
}

func TestNeedsReplica(t *testing.T) {
	for _, c := range []struct {
		write bool
		src   Source
		want  bool
	}{{true, SourceLocal, true}, {false, SourceLocal, false}, {false, SourcePulled, true}, {false, SourceReplica, true}, {false, SourceNew, false}, {false, SourceLost, false}} {
		if got := NeedsReplica(c.write, c.src); got != c.want {
			t.Errorf("NeedsReplica(%v, %s) = %v", c.write, c.src, got)
		}
	}
}

func TestLRU(t *testing.T) {
	c := NewLRU(2)
	if c.Touch("a") || c.Touch("b") || !c.Touch("a") {
		t.Fatal("hits")
	}
	c.Touch("c") // evicts b, the least recently used
	if c.Touch("b") || !c.Touch("c") || c.Len() != 2 {
		t.Fatal("eviction")
	}
	if h, m := c.Stats(); h != 2 || m != 4 {
		t.Fatalf("stats %d %d", h, m)
	}
}
