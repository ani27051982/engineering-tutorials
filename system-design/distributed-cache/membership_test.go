// Unit tests for membership.go: the gossip heartbeat failure detector.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"testing"
	"time"
)

var five = []string{"n1", "n2", "n3", "n4", "n5"}

// run ticks the group every 200 ms from `from` for d and returns the time.
func run(g *Gossip, from time.Time, d time.Duration, each func(now time.Time)) time.Time {
	now := from
	for end := from.Add(d); now.Before(end); {
		now = now.Add(200 * time.Millisecond)
		g.Tick(now)
		if each != nil {
			each(now)
		}
	}
	return now
}

func TestGossipDetectsACrashSuspectThenDead(t *testing.T) {
	g := NewGossip(five, GossipConfig{Seed: 1}, t0)
	now := run(g, t0, 10*time.Second, nil)
	for _, m := range five {
		if v := g.Verdict(m, now); v != Alive {
			t.Fatalf("%s is %v before any failure", m, v)
		}
	}
	g.SetUp("n3", false)
	crash := now
	var suspectAt, deadAt time.Duration
	run(g, now, 5*time.Second, func(now time.Time) {
		v := g.Verdict("n3", now)
		if v >= Suspect && suspectAt == 0 {
			suspectAt = now.Sub(crash)
		}
		if v == Dead && deadAt == 0 {
			deadAt = now.Sub(crash)
		}
		for _, m := range five {
			if m != "n3" && g.Verdict(m, now) != Alive {
				t.Fatalf("healthy %s judged %v", m, g.Verdict(m, now))
			}
		}
	})
	// Silence is measured from the last heartbeat an observer saw, so the
	// verdict comes at the timeout plus at most a round or two of gossip.
	if suspectAt < time.Second || suspectAt > 1600*time.Millisecond {
		t.Fatalf("suspect after %v", suspectAt)
	}
	if deadAt < 2*time.Second || deadAt > 2600*time.Millisecond {
		t.Fatalf("dead after %v", deadAt)
	}
}

func TestGossipHeartbeatAfterSuspicionClearsIt(t *testing.T) {
	g := NewGossip(five, GossipConfig{Seed: 2}, t0)
	now := run(g, t0, 2*time.Second, nil)
	g.SetUp("n2", false)
	now = run(g, now, 1400*time.Millisecond, nil)
	if v := g.Verdict("n2", now); v != Suspect {
		t.Fatalf("verdict %v", v)
	}
	g.SetUp("n2", true) // a long GC pause, not a crash
	now = run(g, now, time.Second, nil)
	if v := g.Verdict("n2", now); v != Alive {
		t.Fatalf("verdict after it came back: %v", v)
	}
}

func TestGossipNeedsAMajorityOfObservers(t *testing.T) {
	g := NewGossip([]string{"a", "b"}, GossipConfig{Seed: 3}, t0)
	now := run(g, t0, time.Second, nil)
	// b is down: a is the only observer left, and 1 of 1 is a majority.
	g.SetUp("b", false)
	now = run(g, now, 3*time.Second, nil)
	if g.Verdict("b", now) != Dead {
		t.Fatal("b should be dead to a")
	}
	g.SetUp("a", false)
	if g.Verdict("b", now) != Alive {
		t.Fatal("with no observer up, nobody may declare b dead")
	}
}

func TestGossipLossAndShortTimeoutsCauseFalseSuspicion(t *testing.T) {
	count := func(cfg GossipConfig) int {
		g := NewGossip(five, cfg, t0)
		wrong := 0
		run(g, t0, 60*time.Second, func(now time.Time) {
			for _, m := range five {
				if g.Verdict(m, now) != Alive {
					wrong++
				}
			}
		})
		return wrong
	}
	if n := count(GossipConfig{Seed: 4}); n != 0 {
		t.Fatalf("%d false suspicions without loss", n)
	}
	tight := count(GossipConfig{Seed: 4, LossRate: 0.5, SuspectAfter: 400 * time.Millisecond, DeadAfter: 800 * time.Millisecond})
	loose := count(GossipConfig{Seed: 4, LossRate: 0.5})
	if tight == 0 || loose >= tight {
		t.Fatalf("tight %d loose %d", tight, loose)
	}
}

func TestGossipJoinAndDeterminism(t *testing.T) {
	a := NewGossip(five, GossipConfig{Seed: 9, LossRate: 0.1}, t0)
	b := NewGossip(five, GossipConfig{Seed: 9, LossRate: 0.1}, t0)
	run(a, t0, 5*time.Second, nil)
	now := run(b, t0, 5*time.Second, nil)
	if a.Messages != b.Messages || a.Dropped != b.Dropped || a.Dropped == 0 {
		t.Fatalf("not reproducible: %d/%d vs %d/%d", a.Messages, a.Dropped, b.Messages, b.Dropped)
	}
	b.Add("n6", now)
	now = run(b, now, 3*time.Second, nil)
	if b.Verdict("n6", now) != Alive || len(b.Members()) != 6 {
		t.Fatalf("n6 %v, members %v", b.Verdict("n6", now), b.Members())
	}
	if MemberState(2).String() != "dead" {
		t.Fatal("String")
	}
}

// One observer with a bad link sees a healthy member dead; it takes more
// than half of the observers to say so.
func TestOneObserverWithABadLinkIsNotAMajority(t *testing.T) {
	now := t0.Add(3 * time.Second)
	g := NewGossip(five, GossipConfig{Seed: 6}, now)
	for i, observer := range []string{"n1", "n2", "n3"} {
		g.views[observer].heardAt["n5"] = t0
		if got, want := g.Verdict("n5", now), []MemberState{Alive, Alive, Dead}[i]; got != want {
			t.Fatalf("%d of 4 observers see it dead: verdict %v, want %v", i+1, got, want)
		}
	}
	for _, observer := range []string{"n1", "n2", "n3"} {
		g.views[observer].heardAt["n5"] = t0.Add(1500 * time.Millisecond)
	}
	if got := g.Verdict("n5", now); got != Suspect {
		t.Fatalf("verdict %v", got)
	}
}
