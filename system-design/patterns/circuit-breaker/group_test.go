// Unit tests for group.go: scopes, route templates, the key cap and
// eviction, and pruning hosts that left the pool.
//
// Author: Animesh Kumar Dubey

package breaker

import (
	"fmt"
	"testing"
	"time"
)

func TestScopeKeys(t *testing.T) {
	if PerHost.Key("inv:80", "GET", "/a/{id}") != "inv:80" {
		t.Fatal("per host")
	}
	if PerEndpoint.Key("inv:80", "GET", "/a/{id}") != "inv:80 GET /a/{id}" {
		t.Fatal("per endpoint")
	}
	if PerHost.String() != "host" || PerEndpoint.String() != "endpoint" {
		t.Fatal("names")
	}
}

func TestRouteTemplate(t *testing.T) {
	cases := map[string]string{
		"/users/42/orders":                        "/users/{id}/orders",
		"/price/sku-17?x=1":                       "/price/{id}",
		"/o/0f8fad5b-d9cb-469f-a165-70867728950e": "/o/{id}",
		"/blob/deadbeefdeadbeef01":                "/blob/{id}",
		"/search":                                 "/search",
		"/users/alice":                            "/users/alice",
	}
	for in, want := range cases {
		if got := RouteTemplate(in); got != want {
			t.Errorf("%s: got %s want %s", in, got, want)
		}
	}
}

func TestGroupCreatesOneBreakerPerKeyWithItsOwnName(t *testing.T) {
	g := NewGroup(DefaultConfig(""), 10, 1)
	a, b := g.Get("a"), g.Get("b")
	if a == b || g.Get("a") != a || a.Name() != "a" {
		t.Fatal("one breaker per key, named by key")
	}
	if got := g.Keys(); len(got) != 2 || got[0] != "a" {
		t.Fatal(got)
	}
	if snaps := g.Snapshots(); len(snaps) != 2 || snaps[1].Name != "b" {
		t.Fatal(snaps)
	}
}

func TestGroupEvictsLeastRecentlyUsedClosedBreaker(t *testing.T) {
	clock := NewManualClock(Epoch)
	cfg := DefaultConfig("")
	cfg.Clock = clock
	g := NewGroup(cfg, 3, 1)
	g.Get("a")
	g.Get("b")
	g.Get("c")
	g.Get("a") // b is now the least recently used
	g.Get("d")
	if got := fmt.Sprint(g.Keys()); got != "[a c d]" {
		t.Fatalf("keys %s", got)
	}
}

func TestGroupNeverEvictsOpenBreakersAndUsesOverflow(t *testing.T) {
	clock := NewManualClock(Epoch)
	cfg := DefaultConfig("")
	cfg.Clock = clock
	g := NewGroup(cfg, 2, 1)
	for _, k := range []string{"a", "b"} {
		br := g.Get(k)
		for i := 0; i < 20; i++ {
			p, _ := br.Acquire()
			p.Done(errTest)
		}
		if br.State() != Open {
			t.Fatal("setup")
		}
	}
	o := g.Get("c")
	if o.Name() != OverflowKey || g.Get("e") != o {
		t.Fatalf("got %s", o.Name())
	}
	if got := fmt.Sprint(g.Keys()); got != "[a b ~overflow]" {
		t.Fatalf("open breakers must survive: %s", got)
	}
}

func TestGroupRetainDropsHostsThatLeft(t *testing.T) {
	g := NewGroup(DefaultConfig(""), 10, 1)
	for _, k := range []string{"10.0.0.1:80 GET /a", "10.0.0.1:80 GET /b", "10.0.0.2:80 GET /a", "10.0.0.3:80"} {
		g.Get(k)
	}
	removed := g.Retain([]string{"10.0.0.1:80"})
	if fmt.Sprint(removed) != "[10.0.0.2:80 GET /a 10.0.0.3:80]" || len(g.Keys()) != 2 {
		t.Fatalf("removed %v keys %v", removed, g.Keys())
	}
}

func TestGroupGivesEachBreakerItsOwnJitterSource(t *testing.T) {
	clock := NewManualClock(Epoch)
	cfg := DefaultConfig("")
	cfg.Clock = clock
	cfg.OpenJitter = 0.5
	g := NewGroup(cfg, 10, 7)
	opens := map[string]time.Duration{}
	for _, k := range []string{"a", "b", "c", "d"} {
		br := g.Get(k)
		for i := 0; i < 20; i++ {
			p, _ := br.Acquire()
			p.Done(errTest)
		}
		opens[k] = br.Snapshot().RetryAfter
	}
	distinct := map[time.Duration]bool{}
	for _, d := range opens {
		distinct[d] = true
	}
	if len(distinct) < 3 {
		t.Fatalf("breakers opened for the same durations %v: they would probe in lockstep", opens)
	}
}

// Bug: the group asked each breaker for its state while holding its own
// lock, which could fire OnEvent under that lock: a hook that used the
// group (here Keys) hung every later call.
func TestHookMayUseTheGroupDuringEviction(t *testing.T) {
	clock := NewManualClock(Epoch)
	cfg := DefaultConfig("")
	cfg.Clock = clock
	var g *Group
	cfg.OnEvent = func(e Event) {
		if e.Kind == EventTransition {
			g.Keys()
		}
	}
	g = NewGroup(cfg, 1, 1)
	br := g.Get("a")
	for i := 0; i < 20; i++ {
		p, _ := br.Acquire()
		p.Done(errTest)
	}
	clock.Advance(time.Second) // a is due to go half-open
	done := make(chan string, 1)
	go func() { done <- g.Get("b").Name() }()
	select {
	case name := <-done:
		if name != OverflowKey {
			t.Fatalf("an open breaker was evicted for %s", name)
		}
	case <-time.After(20 * time.Second):
		t.Fatal("Get deadlocked: OnEvent ran under the group's lock")
	}
}
