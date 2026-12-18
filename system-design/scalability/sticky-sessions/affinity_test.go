// Unit tests for the affinity methods, run against a real Pool.
//
// Author: Animesh Kumar Dubey
package sticky

import (
	"fmt"
	"testing"
	"time"
)

func testPool(n int) (*Pool, *ManualClock) {
	clock := NewManualClock(Epoch)
	p := NewPool(clock, NewStickTable(time.Hour, 0))
	for i := 1; i <= n; i++ {
		p.Add(fmt.Sprintf("b%d", i), "")
	}
	return p, clock
}

func TestRoundRobinCyclesAndSkipsDown(t *testing.T) {
	p, _ := testPool(3)
	m := &RoundRobin{}
	var got []string
	for i := 0; i < 4; i++ {
		got = append(got, m.Route(Request{SessionID: "s"}, p, Epoch).Node)
	}
	if fmt.Sprint(got) != "[b1 b2 b3 b1]" {
		t.Fatalf("got %v", got)
	}
	p.MarkDown("b2")
	for i := 0; i < 6; i++ {
		if n := m.Route(Request{SessionID: "s"}, p, Epoch).Node; n == "b2" {
			t.Fatal("routed to a down node")
		}
	}
}

func TestSourceIPHashPinsAnAddressAndPrefix24GroupsASubnet(t *testing.T) {
	p, _ := testPool(4)
	m := &SourceIPHash{}
	a := m.Route(Request{ClientIP: "203.0.113.10", SessionID: "x"}, p, Epoch)
	b := m.Route(Request{ClientIP: "203.0.113.10", SessionID: "y"}, p, Epoch)
	if a.Node != b.Node || a.Reason != ReasonHash {
		t.Fatalf("same IP, different sessions: %s %s", a.Node, b.Node)
	}
	m24 := &SourceIPHash{Prefix24: true}
	if m24.IPKey("198.51.100.7") != m24.IPKey("198.51.100.8") || m24.IPKey("2001:db8::1") != "2001:db8::1" {
		t.Fatal("IPKey /24")
	}
	// Everyone behind one NAT address lands on one backend, however many
	// users that is: the hot backend.
	nodes := map[string]int{}
	for i := 0; i < 1000; i++ {
		nodes[m.Route(Request{ClientIP: "198.51.100.7", SessionID: fmt.Sprint(i)}, p, Epoch).Node]++
	}
	if len(nodes) != 1 {
		t.Fatalf("NAT users spread over %v", nodes)
	}
}

func TestSessionHashFailsOverToTheNextIndex(t *testing.T) {
	p, _ := testPool(4)
	m := SessionHash{}
	d := m.Route(Request{SessionID: "alice"}, p, Epoch)
	p.MarkDown(d.Node)
	d2 := m.Route(Request{SessionID: "alice"}, p, Epoch)
	if d2.Node == d.Node || d2.Reason != ReasonFailover || d2.Home != d.Node {
		t.Fatalf("failover: %+v after %+v", d2, d)
	}
	if d.Secondary != d2.Node {
		t.Fatalf("the secondary (%s) should be where the session fails over (%s)", d.Secondary, d2.Node)
	}
}

// A draining node keeps the sessions it already has and gets no new ones.
func TestDrainingNodeKeepsExistingSessionsOnly(t *testing.T) {
	p, clock := testPool(4)
	m := &ConsistentHash{}
	var mine, others []string
	for i := 0; len(mine) < 5 || len(others) < 5; i++ {
		sid := fmt.Sprintf("s%d", i)
		d := m.Route(Request{SessionID: sid}, p, clock.Now())
		if d.Node == "b2" && len(mine) < 5 {
			p.Sticks.Touch(sid, d.Owner, d.Secondary, clock.Now())
			mine = append(mine, sid)
		} else if d.Node == "b2" {
			others = append(others, sid)
		}
	}
	if err := p.Drain("b2", time.Minute); err != nil {
		t.Fatal(err)
	}
	for _, sid := range mine {
		if d := m.Route(Request{SessionID: sid}, p, clock.Now()); d.Node != "b2" || d.Reason != ReasonHash {
			t.Fatalf("existing session %s left the draining node: %+v", sid, d)
		}
	}
	for _, sid := range others {
		if d := m.Route(Request{SessionID: sid}, p, clock.Now()); d.Node == "b2" || d.Reason != ReasonDraining || d.Home != "b2" {
			t.Fatalf("new session %s: %+v", sid, d)
		}
	}
	if d := m.Route(Request{SessionID: mine[0]}, p, clock.Now()); d.Secondary == "b2" {
		t.Fatal("a draining node must not become a secondary")
	}
}

func TestBoundedSpillKeepsTheOwner(t *testing.T) {
	p, _ := testPool(4)
	m := &ConsistentHash{Bound: 1.25}
	home := m.Route(Request{SessionID: "hot"}, p, Epoch)
	for i := 0; i < 10; i++ {
		p.Acquire(home.Node) // the home node is busy
	}
	d := m.Route(Request{SessionID: "hot"}, p, Epoch)
	if d.Reason != ReasonSpill || d.Node == home.Node || d.Owner != home.Node || d.Secondary != home.Secondary {
		t.Fatalf("spill: %+v (home %+v)", d, home)
	}
	if m.Name() != "consistent-hash-bounded-1.25" || (&ConsistentHash{}).Name() != "consistent-hash" {
		t.Fatal("names")
	}
}

func TestCookieInsertLifecycle(t *testing.T) {
	p, clock := testPool(4)
	m := &CookieInsert{Codec: NewCookieCodec("k1", []byte("s"))}
	d := m.Route(Request{SessionID: "alice"}, p, clock.Now())
	if d.Reason != ReasonNew || d.SetCookie == "" || d.Secondary == "" || d.Secondary == d.Node {
		t.Fatalf("first request: %+v", d)
	}
	cookie := d.SetCookie
	again := m.Route(Request{SessionID: "alice", Cookie: cookie}, p, clock.Now())
	if again.Node != d.Node || again.Reason != ReasonCookie || again.SetCookie != "" {
		t.Fatalf("with cookie: %+v", again)
	}
	// Past half the TTL the cookie is reissued (sliding expiry).
	clock.Advance(5 * time.Hour)
	if r := m.Route(Request{SessionID: "alice", Cookie: cookie}, p, clock.Now()); r.SetCookie == "" || r.Node != d.Node {
		t.Fatalf("sliding expiry: %+v", r)
	}
	// The primary crashes: fail over to the secondary named in the cookie.
	p.MarkDown(d.Node)
	f := m.Route(Request{SessionID: "alice", Cookie: cookie}, p, clock.Now())
	if f.Node != d.Secondary || f.Reason != ReasonFailover || f.SetCookie == "" || f.Secondary == d.Node {
		t.Fatalf("failover: %+v", f)
	}
	// Both gone: placed again, reason failover.
	p.MarkDown(d.Secondary)
	g := m.Route(Request{SessionID: "alice", Cookie: cookie}, p, clock.Now())
	if g.Reason != ReasonFailover || g.Node == d.Node || g.Node == d.Secondary {
		t.Fatalf("both down: %+v", g)
	}
}

func TestCookieInsertNewNodeGetsOnlyNewSessions(t *testing.T) {
	p, clock := testPool(4)
	m := &CookieInsert{Codec: NewCookieCodec("k1", []byte("s"))}
	cookies := map[string]string{}
	for i := 0; i < 100; i++ {
		sid := fmt.Sprint(i)
		cookies[sid] = m.Route(Request{SessionID: sid}, p, clock.Now()).SetCookie
	}
	p.Add("b5", "")
	for sid, c := range cookies {
		if d := m.Route(Request{SessionID: sid, Cookie: c}, p, clock.Now()); d.Node == "b5" {
			t.Fatalf("existing session %s moved to the new node", sid)
		}
	}
	got := 0
	for i := 0; i < 50; i++ {
		if m.Route(Request{SessionID: fmt.Sprint("new", i)}, p, clock.Now()).Node == "b5" {
			got++
		}
	}
	if got != 10 {
		t.Fatalf("new node got %d of 50 new sessions, want 10 (round robin over 5)", got)
	}
}

func TestSecondaryForSpreadsFailover(t *testing.T) {
	p, _ := testPool(5)
	count := map[string]int{}
	for i := 0; i < 4000; i++ {
		count[secondaryFor(fmt.Sprint(i), "b1", p)]++
	}
	if count["b1"] != 0 || len(count) != 4 {
		t.Fatalf("secondaries %v", count)
	}
	for n, c := range count {
		if c < 850 || c > 1150 {
			t.Fatalf("%s holds %d of 4000 replicas, want about 1000", n, c)
		}
	}
}

func TestNewMethod(t *testing.T) {
	codec := NewCookieCodec("k", []byte("s"))
	for _, name := range MethodNames {
		m, err := NewMethod(name, 0, codec)
		if err != nil || m == nil {
			t.Fatalf("%s: %v", name, err)
		}
	}
	if m, _ := NewMethod("bounded", 0, nil); m.Name() != "consistent-hash-bounded-1.25" {
		t.Fatalf("default bound: %s", m.Name())
	}
	if _, err := NewMethod("random", 0, codec); err == nil {
		t.Fatal("unknown method accepted")
	}
}

func TestNoBackend(t *testing.T) {
	p, _ := testPool(2)
	p.MarkDown("b1")
	p.MarkDown("b2")
	codec := NewCookieCodec("k", []byte("s"))
	for _, name := range MethodNames {
		m, _ := NewMethod(name, 1.25, codec)
		if d := m.Route(Request{SessionID: "s", ClientIP: "192.0.2.1"}, p, Epoch); d.Node != "" {
			t.Errorf("%s routed to %s with everything down", name, d.Node)
		}
	}
}
