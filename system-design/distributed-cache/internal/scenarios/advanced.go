// The advanced scenarios behind the "Going deeper" golden files: the
// virtual-clock load test, memory pressure with slab classes, the gossip
// failure detector's speed and false positives, and the replication and
// fencing story.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"errors"
	"fmt"
	"math/rand/v2"
	"strings"
	"time"

	dcache "tutorials/system-design/distributed-cache"
	"tutorials/system-design/distributed-cache/internal/sim"
)

// LoadTestSimulation is make load-test's simulation, as stored in
// load_test_simulation.json.
func LoadTestSimulation() map[string]any {
	wl := sim.DefaultWorkload()
	return map[string]any{
		"workload": map[string]any{
			"keys": wl.Keys, "zipf_s": wl.ZipfS, "reads_per_s": wl.ReadRate, "updates_per_s": wl.WriteRate,
			"duration_s": wl.Duration.Seconds(), "warm_up_s": wl.WarmUp.Seconds(),
			"crash_node": wl.CrashNode, "crash_at_ms": wl.CrashAt.Milliseconds(),
			"join_node": wl.JoinNode, "join_at_ms": wl.JoinAt.Milliseconds(),
			"node_memory_bytes": wl.NodeMemory, "ttl_s": wl.TTL.Seconds(),
			"db_capacity_qps": wl.DBCapacity, "db_latency_ms": wl.DBLatency.Milliseconds(),
			"cache_rtt_us": wl.RTT.Microseconds(), "timeout_ms": wl.Timeout.Milliseconds(),
			"gossip_every_ms": wl.GossipEvery.Milliseconds(), "dead_after_ms": wl.DeadAfter.Milliseconds(),
			"map_refresh_ms": wl.RefreshEvery.Milliseconds(), "async_flush_ms": wl.FlushEvery.Milliseconds(),
		},
		"results": sim.RunAll(),
	}
}

// zipfFill reads n Zipf keys through one memory store with cache-aside
// fills and returns hits and the store's stats. sizeOf gives each key's
// value size.
func zipfFill(s *dcache.Store, prefix string, seed uint64, keys, n int, sizeOf func(k int) int) (int, int) {
	z := rand.NewZipf(rand.New(rand.NewPCG(seed, 1)), 1.1, 1, uint64(keys-1))
	hits, refused := 0, 0
	for i := 0; i < n; i++ {
		k := int(z.Uint64())
		key := fmt.Sprintf("%s:%05d", prefix, k)
		if _, ok := s.Get(key); ok {
			hits++
			continue
		}
		if err := s.Put(key, strings.Repeat("v", sizeOf(k)), 1, 0); dcache.IsRefusal(err) {
			refused++
		}
	}
	return hits, refused
}

func pct(a, b int) float64 {
	if b == 0 {
		return 0
	}
	return float64(int(1000*float64(a)/float64(b)+0.5)) / 10
}

// MemoryEviction measures what memory pressure does: the hit ratio as the
// memory limit shrinks below the working set, slab calcification when the
// value sizes change, and how big values are stored.
func MemoryEviction() map[string]any {
	const keys, reads = 20_000, 200_000
	size := func(k int) int { return 100 + int(uint32(k)*2654435761%300) }
	working := int64(0)
	for k := 0; k < keys; k++ {
		working += dcache.ItemSize(fmt.Sprintf("item:%05d", k), strings.Repeat("v", size(k)))
	}
	curve := []map[string]any{}
	for _, mib := range []int64{1, 2, 4, 8} {
		s := dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: mib << 20, PageBytes: 64 << 10}, nil)
		hits, _ := zipfFill(s, "item", 3, keys, reads, size)
		st := s.Stats()
		curve = append(curve, map[string]any{
			"max_bytes":           st.MaxBytes,
			"memory_vs_working":   pct(int(st.MaxBytes), int(working)),
			"hit_ratio_pct":       pct(hits, reads),
			"evictions":           st.Evictions,
			"keys_held":           st.Keys,
			"fragmentation_pct":   pct(int(st.ChunkBytes-st.ItemBytes), int(st.ChunkBytes)),
			"size_classes_in_use": len(s.SlabClasses()),
		})
	}
	// Calcification: 1 MiB first fills with 100-byte values, then the
	// application switches to 1,000-byte values (a new serialisation
	// format, say). Without page reassignment the new class has no pages.
	calc := []map[string]any{}
	for _, automove := range []bool{false, true} {
		s := dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 1 << 20, PageBytes: 64 << 10, Automove: automove}, nil)
		zipfFill(s, "v1", 5, keys, 100_000, func(int) int { return 100 })
		hits, refused := zipfFill(s, "v2", 6, 2_000, 50_000, func(int) int { return 1000 })
		st := s.Stats()
		calc = append(calc, map[string]any{
			"automove":              automove,
			"phase2_hit_ratio_pct":  pct(hits, 50_000),
			"phase2_refused_writes": refused,
			"page_moves":            st.PageMoves,
			"classes":               s.SlabClasses(),
		})
	}
	// Big values on 1 MiB pages: values above half a page are chains of
	// 512 KiB chunks; above MaxItemBytes (1 MiB) they are refused.
	big := []map[string]any{}
	for _, kib := range []int{100, 300, 700, 2048} {
		s := dcache.NewMemoryStore(dcache.MemoryConfig{MaxBytes: 16 << 20}, nil)
		err := s.Put("big", strings.Repeat("b", kib<<10), 1, 0)
		st := s.Stats()
		row := map[string]any{"value_kib": kib, "stored": err == nil, "chunk_bytes": st.ChunkBytes}
		if err == nil {
			row["waste_pct"] = pct(int(st.ChunkBytes-st.ItemBytes), int(st.ChunkBytes))
		} else {
			row["error"] = map[bool]string{true: "too_large", false: err.Error()}[errors.Is(err, dcache.ErrTooLarge)]
		}
		big = append(big, row)
	}
	return map[string]any{
		"keys": keys, "reads": reads, "zipf_s": 1.1, "value_bytes": "100 to 399",
		"working_set_bytes": working, "page_bytes": 64 << 10,
		"hit_ratio_by_memory": curve,
		"calcification":       calc,
		"big_values":          big,
	}
}

// FailureDetection measures the gossip failure detector: how long after a
// crash a majority declares the node dead, and how many false suspicions
// and false removals a lossy network causes, for three timeouts.
func FailureDetection() map[string]any {
	members := []string{"n1", "n2", "n3", "n4", "n5", "n6", "n7", "n8", "n9"}
	round := 200 * time.Millisecond
	rows := []map[string]any{}
	for _, dead := range []time.Duration{600 * time.Millisecond, 2 * time.Second, 5 * time.Second} {
		suspect := dead / 2
		row := map[string]any{"suspect_after_ms": suspect.Milliseconds(), "dead_after_ms": dead.Milliseconds()}
		// Detection time, averaged over crashes of each member in turn.
		total := time.Duration(0)
		for i, victim := range members {
			g := dcache.NewGossip(members, dcache.GossipConfig{SuspectAfter: suspect, DeadAfter: dead, Seed: uint64(i + 1)}, Start)
			now := Start
			for j := 0; j < 25; j++ {
				now = now.Add(round)
				g.Tick(now)
			}
			crash := now.Add(round / 2)
			g.SetUp(victim, false)
			for g.Verdict(victim, now) != dcache.Dead {
				now = now.Add(round)
				g.Tick(now)
			}
			total += now.Sub(crash)
		}
		row["mean_detection_ms"] = (total / time.Duration(len(members))).Milliseconds()
		// False positives: no crash at all, 10 minutes, 30% and 60% of
		// gossip messages lost. Counted in member-rounds.
		for _, loss := range []float64{0.3, 0.6} {
			g := dcache.NewGossip(members, dcache.GossipConfig{SuspectAfter: suspect, DeadAfter: dead, LossRate: loss, Seed: 99}, Start)
			now := Start
			suspects, deads := 0, 0
			for j := 0; j < int(10*time.Minute/round); j++ {
				now = now.Add(round)
				g.Tick(now)
				for _, m := range members {
					switch g.Verdict(m, now) {
					case dcache.Dead:
						deads++
					case dcache.Suspect:
						suspects++
					}
				}
			}
			key := fmt.Sprintf("loss_%d_pct", int(loss*100))
			row[key+"_false_suspect_rounds"] = suspects
			row[key+"_false_dead_rounds"] = deads
		}
		rows = append(rows, row)
	}
	return map[string]any{"members": len(members), "fanout": 2, "round_ms": round.Milliseconds(), "rows": rows}
}

// replCluster is three in-process nodes in cluster mode on one fake clock.
type replCluster struct {
	clk   *dcache.FakeClock
	nodes map[string]*dcache.Node
	coord *dcache.Coordinator
}

type cutOff struct{}

func (cutOff) ApplyMap(dcache.ClusterMap, time.Duration) error { return dcache.ErrNodeDown }
func (cutOff) HandOff(string, dcache.ClusterMap, int) (int, error) {
	return 0, dcache.ErrNodeDown
}

func newReplCluster(mode dcache.ReplicationMode, fencing bool, reach map[string]bool) *replCluster {
	rc := &replCluster{clk: dcache.NewFakeClock(Start), nodes: map[string]*dcache.Node{}}
	members := map[string]dcache.Member{}
	for _, n := range []string{"a", "b", "c"} {
		rc.nodes[n] = dcache.NewNode(n, 100, rc.clk)
	}
	for _, n := range []string{"a", "b", "c"} {
		peers := map[string]dcache.Replicator{}
		for _, p := range []string{"a", "b", "c"} {
			if p != n {
				peers[p] = rc.nodes[p]
			}
		}
		rc.nodes[n].ConfigureCluster(dcache.ClusterNodeConfig{Peers: peers, DisableFencing: !fencing})
		members[n] = rc.nodes[n]
		if reach != nil && !reach[n] {
			members[n] = cutOff{}
		}
	}
	rc.coord = dcache.NewCoordinator(dcache.CoordinatorConfig{Replication: 2, Mode: mode, Clock: rc.clk}, members)
	for _, n := range []string{"a", "b", "c"} {
		_ = rc.nodes[n].ApplyMap(rc.coord.Map(), 1500*time.Millisecond)
	}
	return rc
}

func (rc *replCluster) client(refresh time.Duration) *dcache.ClusterClient {
	apis := map[string]dcache.ClusterNodeAPI{}
	for n, node := range rc.nodes {
		apis[n] = node
	}
	c, err := dcache.NewClusterClient(dcache.ClusterClientConfig{
		MapSource: func() (dcache.ClusterMap, error) { return rc.coord.Map(), nil },
		Nodes:     apis, Clock: rc.clk, RefreshEvery: refresh,
	})
	if err != nil {
		panic(err)
	}
	return c
}

func keyOwnedBy(m dcache.ClusterMap, p, r string) string {
	for i := 0; ; i++ {
		k := fmt.Sprintf("user:%d", i)
		if o := m.Owners(k); o[0] == p && o[1] == r {
			return k
		}
	}
}

func outcome(err error) string {
	for _, e := range []error{dcache.ErrLeaseExpired, dcache.ErrFenced, dcache.ErrStaleEpoch, dcache.ErrNotPrimary,
		dcache.ErrReplicaUnavailable, dcache.ErrNodeDown} {
		if errors.Is(err, e) {
			return strings.TrimPrefix(e.Error(), "dcache: ")
		}
	}
	if err != nil {
		return err.Error()
	}
	return "ok"
}

// ReplicationFailover tells the replication story with exact outcomes:
// what a promoted replica serves after the primary crashes with sync and
// with async replication, and what happens to writes sent to an old
// primary after a partition, with and without fencing.
func ReplicationFailover() map[string]any {
	crash := []map[string]any{}
	for _, mode := range []dcache.ReplicationMode{dcache.Async, dcache.Sync} {
		rc := newReplCluster(mode, true, nil)
		cl := rc.client(time.Second)
		k := keyOwnedBy(rc.coord.Map(), "a", "b")
		_ = cl.SetAt(k, "row v1", 1, time.Minute)
		rc.nodes["a"].FlushReplication()
		_ = cl.DeleteAt(k, 2) // the row is updated to v2; invalidate
		outboxAtCrash := rc.nodes["a"].ReplStats().Outbox
		rc.nodes["a"].SetDown(true)
		rc.clk.Advance(2 * time.Second) // the dead timeout; a's lease ended before
		rc.coord.Tick(func(n string) dcache.MemberState {
			if n == "a" {
				return dcache.Dead
			}
			return dcache.Alive
		})
		_ = cl.Refresh()
		r, _ := cl.GetEntry(k)
		crash = append(crash, map[string]any{
			"mode":                 mode.String(),
			"outbox_at_crash":      outboxAtCrash,
			"new_primary":          cl.Owners(k)[0],
			"epoch_after_failover": cl.Map().Epoch,
			"read_after_failover":  r.Status.String(),
			"version_read":         r.Version,
			"database_version":     2,
			"stale_read":           r.Status == dcache.Hit && r.Version < 2,
		})
	}

	partition := []map[string]any{}
	for _, fencing := range []bool{true, false} {
		rc := newReplCluster(dcache.Async, fencing, map[string]bool{"a": false, "b": true, "c": true})
		fresh := rc.client(time.Second)
		stale := rc.client(time.Hour) // refreshes only when a node says its map is old
		k := keyOwnedBy(rc.coord.Map(), "a", "b")
		steps := []map[string]any{}
		step := func(what, result string) {
			steps = append(steps, map[string]any{"at_ms": rc.clk.Now().Sub(Start).Milliseconds(), "step": what, "result": result})
		}
		_ = fresh.SetAt(k, "v1", 1, 0)
		rc.nodes["a"].FlushReplication()
		step("a is primary of the key at epoch 1, then is cut off from the coordinator", "ok")
		rc.clk.Advance(1500 * time.Millisecond)
		step("a's lease (1.5 s) runs out; a write to a with the old map", outcome(rc.nodes["a"].ClusterSet(k, "x", 2, 0, 1)))
		rc.clk.Advance(500 * time.Millisecond)
		rc.coord.Tick(func(n string) dcache.MemberState {
			if n == "a" {
				return dcache.Dead
			}
			return dcache.Alive
		})
		step(fmt.Sprintf("2 s: detector says dead; coordinator publishes epoch %d, b promoted", rc.coord.Map().Epoch), "ok")
		step("a client with the new map writes v3 to b", outcome(fresh.SetAt(k, "v3 via b", 3, 0)))
		err := stale.SetAt(k, "v4 via a", 4, 0)
		ra, _ := rc.nodes["a"].Get(k, 0)
		rb, _ := rc.nodes["b"].Get(k, 0)
		step("a client with the old map writes v4", fmt.Sprintf("%s after %d retries; a holds %q, b holds %q",
			outcome(err), stale.Stats().Retries, ra.Value, rb.Value))
		shipped := rc.nodes["a"].FlushReplication()
		rb2, _ := rc.nodes["b"].Get(k, 0)
		step("a flushes its async replication queue to b", fmt.Sprintf("%d entries applied; b holds %q", shipped, rb2.Value))
		_ = rc.nodes["a"].ApplyMap(rc.coord.Map(), time.Second)
		step("the partition heals and a receives the new map", fmt.Sprintf("a holds %d keys", rc.nodes["a"].Store().Stats().Keys))
		st := stale.Stats()
		partition = append(partition, map[string]any{
			"fencing":              fencing,
			"steps":                steps,
			"stale_client_retries": st.Retries,
			"old_primary_accepted_a_write_after_promotion": ra.Value == "v4 via a",
			"promoted_primary_write_overwritten":           rb2.Value != "v3 via b" && rb.Value == "v3 via b",
		})
	}
	return map[string]any{"primary_crash": crash, "partition": partition}
}
