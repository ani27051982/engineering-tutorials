//go:build regression

// Named bug regressions for the advanced parts of the lesson: membership
// changes under live traffic, weights, failure domains and the load test.
// Each test is named after the bug it guards against. The golden files of
// the advanced scenarios are checked by TestGoldenFiles.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"fmt"
	"testing"

	chash "tutorials/system-design/consistent-hashing"
	"tutorials/system-design/consistent-hashing/internal/sim"
)

func cluster(t *testing.T, rf, n int) (*chash.Cluster, *chash.Client, []string) {
	t.Helper()
	c := chash.NewCluster(chash.NewMembership(100, chash.Nodes("a", "b", "c", "d")...), rf, true)
	cl := c.NewClient()
	keys := make([]string, n)
	for i := range keys {
		keys[i] = fmt.Sprintf("user-%d", i)
		if err := cl.Put(keys[i], "v1"); err != nil {
			t.Fatal(err)
		}
	}
	return c, cl, keys
}

// Bug: the version check let a write through whenever the receiving node
// was still one of the key's write owners. A client that cached the ring
// before e started joining therefore wrote only to the old owners, after
// the data had already been streamed to e; when e took over, it served the
// old value. Writes now need the current version.
func TestRegression_StaleClientWriteDuringJoinSkippedTheJoiningNode(t *testing.T) {
	c, old, keys := cluster(t, 1, 500)
	_, _ = c.Membership().BeginJoin(chash.Node{Name: "e"})
	c.Stream()
	for _, k := range keys {
		_ = old.Put(k, "v2")
	}
	_, _ = c.Membership().FinishJoin("e")
	fresh := c.NewClient()
	for _, k := range keys {
		if v, _, _ := fresh.Get(k); v != "v2" {
			t.Fatalf("%s reads %q after the join: the write skipped e", k, v)
		}
	}
}

// Bug: a node that had left the cluster (its process still running) kept
// accepting writes from clients with an old ring; nobody read them.
func TestRegression_StaleClientWroteToANodeThatLeft(t *testing.T) {
	c, old, keys := cluster(t, 1, 300)
	_, _ = c.Membership().BeginLeave("b")
	c.Stream()
	_, _ = c.Membership().FinishLeave("b")
	for _, k := range keys {
		_ = old.Put(k, "v2")
	}
	fresh := c.NewClient()
	for _, k := range keys {
		if v, _, _ := fresh.Get(k); v != "v2" {
			t.Fatalf("%s reads %q: the write went to the departed node", k, v)
		}
	}
	if old.Redirects == 0 {
		t.Fatal("no redirect")
	}
}

// Bug: reads were routed with the future ring, so a joining node answered
// "not found" before its data had been streamed.
func TestRegression_JoiningNodeServedReadsBeforeItHadTheData(t *testing.T) {
	m := chash.NewMembership(100, chash.Nodes("a", "b", "c")...)
	v, _ := m.BeginJoin(chash.Node{Name: "d"})
	for i := 0; i < 2000; i++ {
		if owners, _ := v.ReadOwners(fmt.Sprintf("k%d", i), 3); len(owners) != 3 || contains(owners, "d") {
			t.Fatalf("read owners %v include the joining node", owners)
		}
	}
}

func contains(l []string, s string) bool {
	for _, x := range l {
		if x == s {
			return true
		}
	}
	return false
}

// Bug: Stream copied the old owner's value over a newer write the joining
// node had already received through the dual write.
func TestRegression_StreamOverwroteANewerWrite(t *testing.T) {
	c, _, keys := cluster(t, 1, 300)
	_, _ = c.Membership().BeginJoin(chash.Node{Name: "e"})
	writer := c.NewClient()
	for _, k := range keys {
		_ = writer.Put(k, "v2") // reaches e and the old owner
	}
	c.Stream()
	_, _ = c.Membership().FinishJoin("e")
	for _, k := range keys {
		if v, _, _ := c.NewClient().Get(k); v != "v2" {
			t.Fatalf("%s: %q", k, v)
		}
	}
}

// Bug: racks were compared by rack name alone, so rack r1 in zone z1 and
// rack r1 in zone z2 counted as one rack and two copies could not be placed.
func TestRegression_SameRackNameInTwoZonesIsTwoRacks(t *testing.T) {
	r := chash.NewRing(50)
	_ = r.AddNode(chash.Node{Name: "x", Zone: "z1", Rack: "r1"})
	_ = r.AddNode(chash.Node{Name: "y", Zone: "z2", Rack: "r1"})
	if reps, err := r.ReplicasAcross("k", 2, chash.LevelRack); err != nil || len(reps) != 2 {
		t.Fatalf("%v %v", reps, err)
	}
}

// Bug: changing a weight removed and re-added the node, which briefly sent
// its keys elsewhere and moved keys between unrelated nodes on rounding.
func TestRegression_WeightChangeMovedKeysBetweenOtherNodes(t *testing.T) {
	r := chash.NewRing(100)
	for _, n := range []chash.Node{{Name: "a"}, {Name: "b", Weight: 2}, {Name: "c"}} {
		_ = r.AddNode(n)
	}
	keys := scenarioKeys(5000)
	before, _ := chash.Assign(r, keys)
	_ = r.SetWeight("b", 4)
	after, _ := chash.Assign(r, keys)
	for i := range keys {
		if before[i] != after[i] && after[i] != "b" {
			t.Fatalf("%s moved %s -> %s, not to b", keys[i], before[i], after[i])
		}
	}
}

func scenarioKeys(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("key-%d", i)
	}
	return out
}

// Bug: multiplying the hash by the weight (score = w x h) gave a weight-2
// node 75% of the keys against a weight-1 node instead of 67%.
func TestRegression_WeightedRendezvousSharesAreProportional(t *testing.T) {
	hrw := chash.NewWeightedRendezvous(map[string]float64{"small": 1, "big": 2})
	big := 0
	for _, k := range scenarioKeys(30000) {
		if n, _ := hrw.Get(k); n == "big" {
			big++
		}
	}
	if share := float64(big) / 30000; share < 0.64 || share > 0.69 {
		t.Fatalf("big node share %.3f, want about 0.667", share)
	}
}

// Bug: the simulation did not release the bounded-load counts of a node
// that crashed, so the total load never fell and capacity drifted upwards.
func TestRegression_BoundedLoadReleasesWorkOfARemovedNode(t *testing.T) {
	ring := chash.NewRing(50, "a", "b", "c")
	b, _ := chash.NewBoundedLoad(ring, 1.25)
	var onB []string
	for i := 0; len(onB) < 3 && i < 1000; i++ {
		if n, _, _ := b.Acquire(fmt.Sprintf("k%d", i)); n == "b" {
			onB = append(onB, n)
		}
	}
	ring.Remove("b")
	for _, n := range onB {
		if err := b.Release(n); err != nil {
			t.Fatalf("release after removal: %v", err)
		}
	}
	if _, ok := b.Loads()["b"]; ok {
		t.Fatal("a removed node still listed")
	}
}

// Bug: the simulation drew routing choices from the workload's random
// stream, so a scheme that used randomness saw different requests.
func TestRegression_SimulationWorkloadDoesNotDependOnTheScheme(t *testing.T) {
	a := sim.Run(shortConfig("ring", "replicas"))
	b := sim.Run(shortConfig("jump", ""))
	if a.Requests != b.Requests {
		t.Fatalf("%d vs %d requests", a.Requests, b.Requests)
	}
}

func shortConfig(scheme, hot string) sim.Config {
	c := sim.Base()
	c.Duration, c.Keys, c.Scheme, c.HotKey = 2e9, 5000, scheme, hot
	return c
}
