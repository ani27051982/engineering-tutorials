// Scenarios for the advanced half of the lesson: weighted nodes, replica
// placement across zones, membership changes under live traffic, and the
// virtual-clock load test. Their output is written to golden files and
// checked by the regression tests like the scenarios in scenarios.go.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"

	chash "tutorials/system-design/consistent-hashing"
	"tutorials/system-design/consistent-hashing/internal/sim"
)

// Advanced runs every advanced scenario.
func Advanced() Golden {
	return Golden{
		"weighted_nodes":       WeightedNodes(),
		"zone_placement":       ZonePlacement(),
		"membership_live":      MembershipLive(),
		"load_test_simulation": LoadTestSimulation(),
		"hot_key_simulation":   HotKeySimulation(),
	}
}

// Weights are the heterogeneous nodes of WeightedNodes: d is a machine
// four times the size of a and c.
var Weights = map[string]int{"a": 1, "b": 2, "c": 1, "d": 4}

// WeightedNodes places 10,000 keys on nodes of weight 1, 2, 1 and 4 with
// the ring (weight x 160 virtual nodes) and with weighted rendezvous, then
// halves b's weight and counts what moved.
func WeightedNodes() map[string]any {
	keys := Keys(10000)
	ring := chash.NewRing(160)
	hrwWeights := map[string]float64{}
	for _, n := range FourNodes {
		_ = ring.AddNode(chash.Node{Name: n, Weight: Weights[n]})
		hrwWeights[n] = float64(Weights[n])
	}
	ringSpread, _ := chash.MeasureSpread(ring, FourNodes, keys)
	hrwSpread, _ := chash.MeasureSpread(chash.NewWeightedRendezvous(hrwWeights), FourNodes, keys)
	ideal := map[string]int{}
	for _, n := range FourNodes {
		ideal[n] = 10000 * Weights[n] / 8
	}
	shares := ring.SharesPPM() // before b's weight changes below
	before, _ := chash.Assign(ring, keys)
	_ = ring.SetWeight("b", 1)
	after, _ := chash.Assign(ring, keys)
	fromB, other := 0, 0
	for i := range before {
		if before[i] != after[i] {
			if before[i] == "b" {
				fromB++
			} else {
				other++
			}
		}
	}
	return map[string]any{
		"weights":                    Weights,
		"keys":                       len(keys),
		"ideal_counts":               ideal,
		"ring_counts":                ringSpread.Counts,
		"weighted_rendezvous_counts": hrwSpread.Counts,
		"ring_share_ppm":             shares,
		"b_weight_2_to_1": map[string]any{
			"keys_moved_off_b":     fromB,
			"keys_moved_elsewhere": other,
		},
	}
}

// Zones is the nine-node, three-zone cluster of ZonePlacement.
// Two nodes share a rack in each zone, so "different racks" and "different
// zones" give different answers.
var Zones = []chash.Node{
	{Name: "a", Zone: "z1", Rack: "r1"}, {Name: "b", Zone: "z1", Rack: "r1"}, {Name: "c", Zone: "z1", Rack: "r2"},
	{Name: "d", Zone: "z2", Rack: "r1"}, {Name: "e", Zone: "z2", Rack: "r1"}, {Name: "f", Zone: "z2", Rack: "r2"},
	{Name: "g", Zone: "z3", Rack: "r1"}, {Name: "h", Zone: "z3", Rack: "r1"}, {Name: "i", Zone: "z3", Rack: "r2"},
}

// ZonePlacement compares, for 10,000 keys with replication factor 3, the
// distinct-node walk with the zone-aware walk: how many keys put two copies
// in one zone, and what a whole-zone outage (z1) does to each.
func ZonePlacement() map[string]any {
	ring := chash.NewRing(160)
	for _, n := range Zones {
		_ = ring.AddNode(n)
	}
	zoneOf, rackOf := map[string]string{}, map[string]string{}
	for _, n := range Zones {
		zoneOf[n.Name], rackOf[n.Name] = n.Zone, n.Rack
	}
	measure := func(level chash.Level) map[string]any {
		sameRack, sameZone, lost, oneLeft, twoLeft := 0, 0, 0, 0, 0
		for _, k := range Keys(10000) {
			reps, _ := ring.ReplicasAcross(k, 3, level)
			zones, racks := map[string]bool{}, map[string]bool{}
			survivors := 0
			for _, r := range reps {
				zones[zoneOf[r]] = true
				racks[zoneOf[r]+"/"+rackOf[r]] = true
				if zoneOf[r] != "z1" {
					survivors++
				}
			}
			if len(racks) < 3 {
				sameRack++
			}
			if len(zones) < 3 {
				sameZone++
			}
			switch survivors {
			case 0:
				lost++
			case 1:
				oneLeft++
			case 2:
				twoLeft++
			}
		}
		return map[string]any{
			"keys_with_two_copies_in_one_rack": sameRack,
			"keys_with_two_copies_in_one_zone": sameZone,
			"z1_outage_keys_lost":              lost,
			"z1_outage_keys_with_one_copy":     oneLeft,
			"z1_outage_keys_with_two_copies":   twoLeft,
		}
	}
	example := map[string][]string{}
	for _, k := range Keys(3) {
		example[k+" node"], _ = ring.ReplicasAcross(k, 3, chash.LevelNode)
		example[k+" zone"], _ = ring.ReplicasAcross(k, 3, chash.LevelZone)
	}
	_, err := ring.ReplicasAcross("key-0", 4, chash.LevelZone)
	return map[string]any{
		"nodes":                Zones,
		"replication_factor":   3,
		"keys":                 10000,
		"distinct_nodes":       measure(chash.LevelNode),
		"distinct_racks":       measure(chash.LevelRack),
		"distinct_zones":       measure(chash.LevelZone),
		"examples":             example,
		"four_copies_in_zones": errString(err),
	}
}

func errString(err error) string {
	if err == nil {
		return ""
	}
	return err.Error()
}

// liveKeys is the key set of MembershipLive.
func liveKeys(n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("user-%d", i)
	}
	return out
}

// readAll reads every key with cl and counts missing and wrong values.
func readAll(cl *chash.Client, want map[string]string) (missing, wrong int) {
	for k, v := range want {
		got, ok, err := cl.Get(k)
		switch {
		case err != nil || !ok:
			missing++
		case got != v:
			wrong++
		}
	}
	return missing, wrong
}

// MembershipLive runs the membership changes of the lesson on an
// in-memory cluster (4 nodes, replication factor 2, 2,000 keys) and
// records what each one costs or breaks.
func MembershipLive() map[string]any {
	const n = 2000
	keys := liveKeys(n)
	setup := func(rf int, check bool) (*chash.Cluster, *chash.Client, map[string]string) {
		c := chash.NewCluster(chash.NewMembership(160, chash.Nodes("a", "b", "c", "d")...), rf, check)
		cl := c.NewClient()
		want := map[string]string{}
		for _, k := range keys {
			want[k] = "v1-" + k
			_ = cl.Put(k, want[k])
		}
		return c, cl, want
	}
	out := map[string]any{"nodes": FourNodes, "keys": n}

	// 1. Join done right: writes keep coming while e is joining.
	{
		c, cl, want := setup(2, true)
		v, _ := c.Membership().BeginJoin(chash.Node{Name: "e"})
		versionJoining := v.Version
		during := 0
		for i, k := range keys {
			if i%10 == 0 { // 200 writes land while e is joining
				want[k] = "v2-" + k
				_ = cl.Put(k, want[k])
				during++
			}
		}
		streamed := c.Stream()
		v, _ = c.Membership().FinishJoin("e")
		missing, wrong := readAll(c.NewClient(), want)
		owned := 0
		for _, k := range keys {
			if c.Membership().View().Owns("e", k, 2, false) {
				owned++
			}
		}
		cleaned := c.Cleanup()
		out["join_with_streaming"] = map[string]any{
			"version_joining": versionJoining, "version_active": v.Version,
			"writes_during_join": during, "copies_streamed": streamed, "keys_e_now_serves": owned,
			"reads_missing": missing, "reads_wrong": wrong, "stale_copies_cleaned_up": cleaned,
		}
	}
	// 2. Anomaly: e takes reads before its data arrives.
	{
		c, _, want := setup(2, true)
		_, _ = c.Membership().BeginJoin(chash.Node{Name: "e"})
		_, _ = c.Membership().FinishJoin("e")
		missing, wrong := readAll(c.NewClient(), want)
		c.Stream()
		missingAfter, _ := readAll(c.NewClient(), want)
		out["join_reads_before_streaming"] = map[string]any{
			"reads_missing": missing, "reads_wrong": wrong, "reads_missing_after_stream": missingAfter,
		}
	}
	// 3. A client still holding the old ring writes after the join.
	stale := func(check bool) map[string]any {
		c, _, want := setup(2, check)
		old := c.NewClient() // keeps version 1
		_, _ = c.Membership().BeginJoin(chash.Node{Name: "e"})
		c.Stream()
		_, _ = c.Membership().FinishJoin("e")
		for _, k := range keys {
			want[k] = "v3-" + k
			_ = old.Put(k, want[k])
		}
		missing, wrong := readAll(c.NewClient(), want)
		return map[string]any{"reads_missing": missing, "lost_updates": wrong, "redirects": old.Redirects,
			"stale_client_version_after": old.View().Version}
	}
	out["stale_client_without_version_check"] = stale(false)
	out["stale_client_with_version_check"] = stale(true)
	// 4. Graceful leave vs crash.
	{
		c, _, want := setup(2, true)
		_, _ = c.Membership().BeginLeave("b")
		streamed := c.Stream()
		missingDuring, _ := readAll(c.NewClient(), want)
		_, _ = c.Membership().FinishLeave("b")
		missing, _ := readAll(c.NewClient(), want)
		under := 0
		for _, k := range keys {
			if c.Copies(k) < 2 {
				under++
			}
		}
		out["graceful_leave_b"] = map[string]any{"copies_streamed": streamed, "reads_missing_during": missingDuring,
			"reads_missing_after": missing, "keys_under_replicated": under}
	}
	crash := func(rf int) map[string]any {
		c, cl, want := setup(rf, true)
		c.Kill("b")
		// Before the failure detector notices: the client still routes
		// to b, gets no answer and falls over to the next replica.
		missingUndetected, _ := readAll(cl, want)
		failovers := cl.Failovers
		_, _ = c.Membership().Remove("b")
		missing, _ := readAll(c.NewClient(), want)
		under := 0
		for _, k := range keys {
			if c.Copies(k) < rf {
				under++
			}
		}
		streamed := c.Stream()
		underAfter := 0
		for _, k := range keys {
			if c.Copies(k) < rf {
				underAfter++
			}
		}
		return map[string]any{"reads_missing_before_detection": missingUndetected, "failovers_before_detection": failovers,
			"reads_missing_after_removal": missing, "keys_under_replicated": under, "copies_streamed": streamed,
			"keys_under_replicated_after_stream": underAfter}
	}
	out["crash_b_rf1"] = crash(1)
	out["crash_b_rf2"] = crash(2)
	return out
}

// LoadTestSimulation is the first table of make load-test.
func LoadTestSimulation() map[string]any {
	cfgs := sim.SchemeComparison()
	return map[string]any{"workload": sim.Describe(cfgs[0]), "results": sim.RunAll(cfgs)}
}

// HotKeySimulation is the second table of make load-test, plus how well
// the TopK found the hottest keys of the same workload.
func HotKeySimulation() map[string]any {
	cfgs := sim.HotKeyComparison()
	return map[string]any{
		"workload":  sim.Describe(cfgs[0]),
		"results":   sim.RunAll(cfgs),
		"detection": sim.DetectHotKeys(cfgs[0], 64, 5),
	}
}
