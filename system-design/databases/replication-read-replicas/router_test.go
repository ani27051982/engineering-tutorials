// Unit tests of read routing: the anomalies each policy allows (a stale
// read after your own write, going back in time across replicas) and the
// ones it prevents, primary fallback, and re-pinning after a failure.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"errors"
	"testing"
	"time"
)

// lagged builds 1 primary + 2 replicas where replica-2 applies 1 s late.
func lagged() *Cluster {
	c := newTestCluster(2, Async, func(cfg *Config) { cfg.Replicas[1].ApplyDelay = time.Second })
	c.Load(map[string]string{"profile": "v0"})
	return c
}

func TestStaleReadAfterWriteWithAnyReplicaButNotWithSessionToken(t *testing.T) {
	for _, tc := range []struct {
		p     Policy
		stale bool
	}{{PolicyAny, true}, {PolicySession, false}, {PolicyLSNFloor, false}, {PolicyPrimary, false}} {
		c := lagged()
		rt := &Router{LagThreshold: time.Hour}
		s := &Session{ID: "alice"}
		cm := c.Write("profile", "v1")
		c.RunFor(20 * time.Millisecond) // replica-1 has it, replica-2 not for 1 s
		s.Wrote(cm.LSN)
		staleSeen := false
		for i := 0; i < 4; i++ {
			res, _, err := rt.Read(c, tc.p, s, "profile")
			if err != nil {
				t.Fatal(err)
			}
			if res.Value != "v1" {
				staleSeen = true
			}
		}
		if staleSeen != tc.stale {
			t.Fatalf("%s: stale read seen %v, want %v", tc.p, staleSeen, tc.stale)
		}
	}
}

func TestGoingBackInTimeAcrossReplicasAndHowPinningAndFloorsPreventIt(t *testing.T) {
	for _, tc := range []struct {
		p    Policy
		back bool
	}{{PolicyAny, true}, {PolicyLagAware, true}, {PolicyPinned, false}, {PolicyLSNFloor, false}} {
		c := lagged()
		rt := &Router{LagThreshold: time.Hour}
		c.Write("profile", "v1") // someone else's write
		c.RunFor(20 * time.Millisecond)
		s := &Session{ID: "bob"}
		seen := map[string]bool{}
		var newest uint64
		back := false
		for i := 0; i < 6; i++ {
			res, _, err := rt.Read(c, tc.p, s, "profile")
			if err != nil {
				t.Fatal(err)
			}
			seen[res.Value] = true
			if res.Version < newest {
				back = true
			}
			newest = max(newest, res.Version)
		}
		if back != tc.back {
			t.Fatalf("%s: went back in time %v, want %v (seen %v)", tc.p, back, tc.back, seen)
		}
	}
}

func TestLagAwareSkipsALaggingReplicaAndFallsBackToThePrimary(t *testing.T) {
	c := lagged()
	rt := &Router{LagThreshold: 100 * time.Millisecond}
	c.Write("profile", "v1")
	c.RunFor(300 * time.Millisecond)
	for i := 0; i < 5; i++ {
		d, err := rt.Route(c, PolicyLagAware, nil)
		if err != nil || d.Node != "replica-1" {
			t.Fatalf("read %d went to %s (%v)", i, d.Node, err)
		}
	}
	_ = c.Crash("replica-1")
	d, err := rt.Route(c, PolicyLagAware, nil)
	if err != nil || d.Node != "primary" || !d.Fallback {
		t.Fatalf("%+v %v", d, err)
	}
}

func TestSessionFallsBackToPrimaryUntilAReplicaHasTheWrite(t *testing.T) {
	c := newTestCluster(1, Async, func(cfg *Config) { cfg.Replicas[0].ApplyDelay = 50 * time.Millisecond })
	rt := &Router{}
	s := &Session{}
	cm := c.Write("k", "v")
	c.RunFor(5 * time.Millisecond)
	s.Wrote(cm.LSN)
	d, _ := rt.Route(c, PolicySession, s)
	if d.Node != "primary" || !d.Fallback {
		t.Fatalf("before the replica applied: %+v", d)
	}
	c.RunFor(100 * time.Millisecond)
	d, _ = rt.Route(c, PolicySession, s)
	if d.Node != "replica-1" || d.Fallback {
		t.Fatalf("after: %+v", d)
	}
}

// Pinning gives monotonic reads only while the pinned replica lives: after
// it fails, the session is re-pinned to a replica that may be further
// behind, and goes back in time. The LSN floor survives the failure.
func TestPinningBreaksWhenThePinnedReplicaFailsButTheFloorHolds(t *testing.T) {
	for _, tc := range []struct {
		p    Policy
		back bool
	}{{PolicyPinned, true}, {PolicyLSNFloor, false}} {
		c := lagged()
		rt := &Router{LagThreshold: time.Hour}
		c.Write("profile", "v1")
		c.RunFor(20 * time.Millisecond)
		s := &Session{Pin: "replica-1"}
		first, _, _ := rt.Read(c, tc.p, s, "profile")
		_ = c.Crash("replica-1")
		second, d, err := rt.Read(c, tc.p, s, "profile")
		if err != nil {
			t.Fatal(err)
		}
		if back := second.Version < first.Version; back != tc.back {
			t.Fatalf("%s: first %s (%s), then %s via %+v", tc.p, first.Value, first.Node, second.Value, d)
		}
	}
}

func TestNoPrimaryDuringFailoverMeansStrongReadsFail(t *testing.T) {
	c := lagged()
	_ = c.Crash("primary")
	rt := &Router{}
	if _, err := rt.Route(c, PolicyPrimary, nil); !errors.Is(err, ErrNoNode) {
		t.Fatalf("err %v", err)
	}
	if d, err := rt.Route(c, PolicyAny, nil); err != nil || d.Node == "primary" {
		t.Fatalf("replica reads keep working: %+v %v", d, err)
	}
	if _, err := ParsePolicy("nope"); err == nil {
		t.Fatal("bad policy parsed")
	}
}
