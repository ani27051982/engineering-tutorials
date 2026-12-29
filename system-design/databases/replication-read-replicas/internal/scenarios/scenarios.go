// Package scenarios holds the deterministic scripts behind the worked
// examples and the regression golden files. cmd/golden writes their output
// to tests/regression/golden, cmd/demo prints it, and the regression tests
// run them again and compare, so the three can never drift apart.
//
// Every scenario runs the real cluster on a virtual clock with fixed seeds.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"fmt"
	"math"
	"sort"
	"strings"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
	"tutorials/system-design/databases/replication-read-replicas/internal/sim"
)

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// Examples are the worked examples, in README order.
var Examples = []string{"commit_modes", "read_anomalies", "partitioned_primary", "catch_up", "cascading_regions",
	"partitioning"}

// All runs every scenario, the simulations included.
func All() Golden {
	g := Golden{
		"commit_modes":        CommitModes(),
		"read_anomalies":      ReadAnomalies(),
		"partitioned_primary": PartitionedPrimary(),
		"catch_up":            CatchUp(),
		"cascading_regions":   CascadingRegions(),
		"partitioning":        Partitioning(),
	}
	for k, v := range Simulations() {
		g[k] = v
	}
	return g
}

// Simulations runs the four load-test experiments.
func Simulations() Golden {
	return Golden{
		"write_latency_simulation": map[string]any{"workload": sim.WriteHeavy, "capacity": sim.DefaultCapacity,
			"results": sim.RunAll(sim.WriteHeavy, sim.WriteLatencySetups())},
		"read_scaling_simulation": map[string]any{"workload": sim.ReadHeavy, "capacity": sim.DefaultCapacity,
			"results": sim.RunAll(sim.ReadHeavy, sim.ReadScalingSetups())},
		"routing_simulation": map[string]any{"workload": sim.RoutingMix,
			"replicas": "replica-1 same zone, replica-2 another zone applying 5 ms late, replica-3 another region",
			"results":  sim.RunAll(sim.RoutingMix, sim.RoutingSetups())},
		"failover_simulation": map[string]any{"workload": sim.FailoverMix,
			"crash":   "the primary crashes 1 s after warm-up; lease 2 s unless stated",
			"results": sim.RunAll(sim.FailoverMix, sim.FailoverSetups())},
	}
}

func msf(d time.Duration) float64 { return math.Round(float64(d.Microseconds())/10) / 100 }

// ---------------------------------------------------------------------------
// 1. Commit modes: latency, acks and what survives a crash at the ack.

// ModeRow is one commit mode in example 1.
type ModeRow struct {
	Mode          string  `json:"mode"`
	AcksNeeded    int     `json:"acks_needed"`
	LatencyMs     float64 `json:"commit_latency_ms"`
	Acks          int     `json:"acks"`
	SurvivesCrash bool    `json:"survives_primary_crash_at_ack"`
	NewPrimary    string  `json:"new_primary"`
}

// CommitModes: 1 primary and 3 replicas (one per zone). One write per mode;
// the primary is killed the instant the client gets the acknowledgement,
// a replica is promoted, and the write is looked up there.
func CommitModes() map[string]any {
	var rows []ModeRow
	var trace []string
	for _, m := range repl.Modes {
		c := repl.New(repl.Config{Replicas: repl.StandardReplicas(3), Mode: m, Trace: m == repl.SemiSync})
		var cm *repl.Commit
		crashed := false
		cm = c.WriteTo("primary", "order:42", "paid", m, func(x *repl.Commit) {})
		// Run until the ack, then crash at that exact instant.
		for !cm.Resolved() {
			c.RunFor(10 * time.Microsecond)
		}
		_ = c.Crash("primary")
		crashed = true
		c.RunFor(5 * time.Second)
		v, ok := c.Value(c.Primary(), "order:42")
		need := 0
		switch m {
		case repl.SemiSync:
			need = 1
		case repl.Quorum:
			need = repl.QuorumAcks(3)
		}
		rows = append(rows, ModeRow{Mode: m.String(), AcksNeeded: need, LatencyMs: msf(cm.Latency()), Acks: cm.Acks,
			SurvivesCrash: crashed && ok && v.LSN == cm.LSN, NewPrimary: c.Primary()})
		if m == repl.SemiSync {
			for _, e := range c.Trace() {
				trace = append(trace, fmt.Sprintf("%9.3f ms  %-9s %s", e.AtMs, e.Node, e.What))
			}
		}
	}
	quorum := []map[string]int{}
	for _, n := range []int{1, 2, 3, 4, 5, 7} {
		quorum = append(quorum, map[string]int{"replicas": n, "acks_needed": repl.QuorumAcks(n),
			"replica_failures_tolerated_without_blocking": n - repl.QuorumAcks(n)})
	}
	return map[string]any{
		"setup": "1 primary and 3 replicas (us-east-1a, 1b, 1c); WAL fsync 0.5 ms on the primary, 0.2 ms on a " +
			"replica; one write per mode, and the primary is killed the instant the client is told it committed",
		"modes":          rows,
		"semisync_trace": trace,
		"quorum_sizes":   quorum,
	}
}

// ---------------------------------------------------------------------------
// 2. Read anomalies and the routing policies that prevent them.

// ReadStep is one read in example 2.
type ReadStep struct {
	Read  int    `json:"read"`
	Node  string `json:"node"`
	Value string `json:"value"`
	Note  string `json:"note,omitempty"`
}

// PolicyTrace is one policy in example 2.
type PolicyTrace struct {
	Policy   string     `json:"policy"`
	Reads    []ReadStep `json:"reads"`
	Anomaly  string     `json:"anomaly"`
	Fallback int        `json:"primary_fallbacks"`
}

func anomalyRun(p repl.Policy, ownWrite bool) PolicyTrace {
	c := repl.New(repl.Config{Replicas: []repl.NodeSpec{
		{ID: "replica-1", Zone: "us-east-1a", Region: "us-east-1"},
		{ID: "replica-2", Zone: "us-east-1b", Region: "us-east-1", ApplyDelay: time.Second},
	}})
	c.Load(map[string]string{"profile:alice": "bio v0"})
	rt := &repl.Router{LagThreshold: time.Hour}
	s := &repl.Session{ID: "alice"}
	cm := c.Write("profile:alice", "bio v1")
	c.RunFor(20 * time.Millisecond)
	if ownWrite {
		s.Wrote(cm.LSN)
	}
	t := PolicyTrace{Policy: string(p)}
	var newest uint64
	ryw, back := false, false
	for i := 1; i <= 4; i++ {
		r, d, err := rt.Read(c, p, s, "profile:alice")
		if err != nil {
			panic(err)
		}
		st := ReadStep{Read: i, Node: r.Node, Value: r.Value}
		if d.Fallback {
			st.Note = "fallback: " + d.Reason
			t.Fallback++
		}
		if ownWrite && r.Version < cm.LSN {
			ryw = true
			st.Note = "stale: older than the session's own write"
		}
		if r.Version < newest {
			back = true
			st.Note = "went back in time"
		}
		newest = max(newest, r.Version)
		t.Reads = append(t.Reads, st)
		c.RunFor(time.Millisecond)
	}
	switch {
	case ryw && back:
		t.Anomaly = "stale read after own write, and back in time"
	case ryw:
		t.Anomaly = "stale read after own write"
	case back:
		t.Anomaly = "went back in time"
	default:
		t.Anomaly = "none"
	}
	return t
}

// ReadAnomalies: replica-1 is current, replica-2 applies 1 s late. Alice
// updates her bio and reads it back four times; Bob (who did not write)
// reads it four times.
func ReadAnomalies() map[string]any {
	var own, other []PolicyTrace
	for _, p := range []repl.Policy{repl.PolicyAny, repl.PolicySession, repl.PolicyLSNFloor} {
		own = append(own, anomalyRun(p, true))
	}
	for _, p := range []repl.Policy{repl.PolicyAny, repl.PolicyPinned, repl.PolicyLSNFloor} {
		other = append(other, anomalyRun(p, false))
	}
	return map[string]any{
		"setup": "primary, replica-1 (current) and replica-2 (applies 1 s late); profile:alice is \"bio v0\", " +
			"then the primary commits \"bio v1\"; 20 ms later, four reads 1 ms apart, round robin where the policy allows",
		"read_your_writes": own,
		"monotonic_reads":  other,
	}
}

// ---------------------------------------------------------------------------
// 3. A partitioned primary: fencing, lost writes, split brain.

// PartitionRow is one configuration of example 3.
type PartitionRow struct {
	Mode           string  `json:"mode"`
	Fencing        bool    `json:"fencing"`
	OldAcked       int     `json:"acked_by_old_primary"`
	OldRefused     int     `json:"refused_by_old_primary"`
	OldTimedOut    int     `json:"timed_out_on_old_primary"`
	OldDegraded    int     `json:"acked_after_semisync_fell_back"`
	SplitBrain     int     `json:"acked_by_old_after_new_elected"`
	Lost           int     `json:"acked_writes_lost"`
	LastOldAckMs   float64 `json:"last_old_ack_ms"`
	NewPrimaryAtMs float64 `json:"new_primary_writes_from_ms"`
}

// PartitionedPrimary: 1 primary and 2 replicas; at 3 ms the primary is cut
// off from the replicas and the coordinator, but a client that can still
// reach it writes to it every 5 ms for 3 s; then the network heals.
func PartitionedPrimary() map[string]any {
	var rows []PartitionRow
	var trace []string
	for _, fencing := range []bool{true, false} {
		for _, m := range repl.Modes {
			c := repl.New(repl.Config{Replicas: repl.StandardReplicas(2), Mode: m, NoFencing: !fencing,
				Trace: fencing && m == repl.Async})
			for i := 0; i < 10; i++ {
				c.Write(fmt.Sprintf("before:%d", i), "item")
				c.RunFor(300 * time.Microsecond)
			}
			c.RunFor(3*time.Millisecond - c.Now().Sub(repl.Epoch))
			_ = c.Partition("primary")
			var olds []*repl.Commit
			for i := 0; i < 600; i++ {
				olds = append(olds, c.WriteTo("primary", fmt.Sprintf("cart:%d", i), "item", m, nil))
				c.RunFor(5 * time.Millisecond)
			}
			h := c.History()
			c.Heal()
			c.RunFor(3 * time.Second)
			row := PartitionRow{Mode: m.String(), Fencing: fencing}
			elected := time.Time{}
			if len(h) > 1 {
				elected = h[1].At.Add(c.Config().PromoteCost)
				row.NewPrimaryAtMs = msf(elected.Sub(repl.Epoch))
			}
			for _, cm := range olds {
				switch {
				case cm.Err == nil:
					row.OldAcked++
					if cm.Degraded {
						row.OldDegraded++
					}
					row.LastOldAckMs = msf(cm.Done.Sub(repl.Epoch))
					if !elected.IsZero() && !cm.Done.Before(elected) {
						row.SplitBrain++
					}
					if c.IsLost(cm) {
						row.Lost++
					}
				case strings.Contains(cm.Err.Error(), "lease"):
					row.OldRefused++
				default:
					row.OldTimedOut++
				}
			}
			rows = append(rows, row)
			if fencing && m == repl.Async {
				for _, e := range c.Trace() {
					if strings.HasPrefix(e.What, "flushes") || strings.HasPrefix(e.What, "refuses a write") ||
						strings.HasPrefix(e.What, "tells the client") {
						continue
					}
					trace = append(trace, fmt.Sprintf("%8.1f ms  %-9s %s", e.AtMs, e.Node, e.What))
				}
			}
		}
	}
	return map[string]any{
		"setup": "1 primary, 2 replicas, lease 2 s (renewed every 667 ms, the primary stops writing 200 ms before " +
			"it ends); at 3 ms the primary is cut off from the replicas and the coordinator, a client keeps writing " +
			"to it every 5 ms for 3 s, then the network heals",
		"rows":          rows,
		"trace_async":   trace,
		"note_on_trace": "lines for each flush, each acknowledged write and each refused write are left out",
	}
}

// ---------------------------------------------------------------------------
// 4. Catch-up from WAL or from a snapshot.

// CatchUpRow is one configuration of example 4.
type CatchUpRow struct {
	Case            string  `json:"case"`
	DownS           float64 `json:"replica_down_s"`
	Method          string  `json:"method"`
	WALBytes        uint64  `json:"wal_bytes_streamed"`
	SnapshotBytes   uint64  `json:"snapshot_bytes"`
	CatchUpMs       float64 `json:"caught_up_after_ms"`
	PrimaryWALBytes uint64  `json:"primary_wal_kept_bytes_at_restart"`
}

// CatchUp: 1 primary, 2 replicas, 20,000 rows of 1 KB (about 21 MB),
// 1,000 writes per second of 1 KB, WAL retention 4 MB (about 4 s of
// writes). replica-2 is down for 1 s or 10 s, with and without a
// replication slot. The cross-zone link is throttled to 50 MB/s.
func CatchUp() map[string]any {
	var rows []CatchUpRow
	for _, tc := range []struct {
		name  string
		down  time.Duration
		slots bool
	}{{"down 1 s", time.Second, false}, {"down 10 s", 10 * time.Second, false},
		{"down 10 s, replication slot", 10 * time.Second, true}} {
		net := repl.DefaultNet()
		net.CrossZone.Bandwidth = 50e6
		c := repl.New(repl.Config{Replicas: repl.StandardReplicas(2), WALRetainBytes: 4 << 20,
			ReplicationSlots: tc.slots, Net: net})
		rows0 := map[string]string{}
		val := strings.Repeat("v", 1024)
		for i := 0; i < 20000; i++ {
			rows0[fmt.Sprintf("row:%05d", i)] = val
		}
		c.Load(rows0)
		c.RunFor(100 * time.Millisecond)
		_ = c.Crash("replica-2")
		i := 0
		for end := c.Now().Add(tc.down); c.Now().Before(end); i++ {
			c.Write(fmt.Sprintf("row:%05d", (i*7919)%20000), val)
			c.RunFor(time.Millisecond)
		}
		kept := c.Status()[0].Flushed - c.Status()[0].WALStart
		restart := c.Now()
		_ = c.Restart("replica-2")
		row := CatchUpRow{Case: tc.name, DownS: tc.down.Seconds(), PrimaryWALBytes: kept}
		for k := 0; k < 3000; k++ {
			c.Write(fmt.Sprintf("row:%05d", (i*7919)%20000), val)
			i++
			c.RunFor(time.Millisecond)
			if st := c.Status(); st[2].LagBytes < 4096 && st[2].Applied > 0 && row.CatchUpMs == 0 {
				row.CatchUpMs = msf(c.Now().Sub(restart))
			}
		}
		st := c.Stats()
		row.WALBytes, row.SnapshotBytes = st.CatchupWALBytes, st.SnapshotBytes
		row.Method = "WAL"
		if st.CatchupsSnapshot > 0 {
			row.Method = "snapshot + WAL"
		}
		rows = append(rows, row)
	}
	return map[string]any{
		"setup": "1 primary and 2 replicas, 20,000 rows of 1 KB (about 21 MB), 1,000 writes/s of 1 KB, WAL kept: " +
			"4 MB (about 4 s of writes), cross-zone link 50 MB/s; replica-2 is down, then restarts while writes go on",
		"rows": rows,
	}
}

// ---------------------------------------------------------------------------
// 5. Cascading and cross-region replicas.

// RegionRow is one topology of example 5.
type RegionRow struct {
	Topology         string             `json:"topology"`
	CrossRegionBytes uint64             `json:"cross_region_bytes"`
	PrimaryOutBytes  uint64             `json:"primary_egress_bytes"`
	LagMs            map[string]float64 `json:"p99_lag_ms"`
}

// CascadingRegions: a primary in us-east-1 with 2 local replicas and 3 in
// eu-west-1, 2,000 writes/s of 200 bytes for 2 s. Either every replica
// streams from the primary, or the European replicas stream from one
// European relay.
func CascadingRegions() map[string]any {
	local := []repl.NodeSpec{{ID: "us-1", Zone: "us-east-1b", Region: "us-east-1"}, {ID: "us-2", Zone: "us-east-1c", Region: "us-east-1"}}
	direct := append(append([]repl.NodeSpec{}, local...),
		repl.NodeSpec{ID: "eu-1", Zone: "eu-west-1a", Region: "eu-west-1"},
		repl.NodeSpec{ID: "eu-2", Zone: "eu-west-1b", Region: "eu-west-1"},
		repl.NodeSpec{ID: "eu-3", Zone: "eu-west-1c", Region: "eu-west-1"})
	cascade := append(append([]repl.NodeSpec{}, local...),
		repl.NodeSpec{ID: "eu-1", Zone: "eu-west-1a", Region: "eu-west-1"},
		repl.NodeSpec{ID: "eu-2", Zone: "eu-west-1b", Region: "eu-west-1", Upstream: "eu-1"},
		repl.NodeSpec{ID: "eu-3", Zone: "eu-west-1c", Region: "eu-west-1", Upstream: "eu-1"})
	val := strings.Repeat("r", 200)
	run := func(name string, specs []repl.NodeSpec) RegionRow {
		c := repl.New(repl.Config{Replicas: specs})
		lags := map[string][]float64{}
		for i := 0; i < 4000; i++ {
			c.Write(fmt.Sprintf("k%d", i%500), val)
			c.RunFor(500 * time.Microsecond)
			if i%10 == 0 {
				for _, s := range c.Status() {
					if s.Role == "replica" {
						lags[s.ID] = append(lags[s.ID], s.LagSeconds*1000)
					}
				}
			}
		}
		c.RunFor(time.Second)
		row := RegionRow{Topology: name, LagMs: map[string]float64{}, PrimaryOutBytes: c.Egress("primary")}
		for _, rb := range c.RegionBytes() {
			if rb.From != rb.To {
				row.CrossRegionBytes += rb.Bytes
			}
		}
		for id, xs := range lags {
			row.LagMs[id] = math.Round(repl.Percentile(xs, 99)*100) / 100
		}
		return row
	}
	rows := []RegionRow{run("all 5 replicas stream from the primary", direct),
		run("eu-1 relays to eu-2 and eu-3 (cascading)", cascade)}
	// What a synchronous replica across the ocean costs every commit.
	q := func(specs []repl.NodeSpec) float64 {
		c := repl.New(repl.Config{Replicas: specs, Mode: repl.Quorum})
		var lat []float64
		var cms []*repl.Commit
		for i := 0; i < 400; i++ {
			cms = append(cms, c.Write(fmt.Sprintf("k%d", i), val))
			c.RunFor(2 * time.Millisecond)
		}
		c.RunFor(time.Second)
		for _, cm := range cms {
			if cm.Err == nil {
				lat = append(lat, msf(cm.Latency()))
			}
		}
		return repl.Percentile(lat, 50)
	}
	quorum := []map[string]any{
		{"replicas": "us-1, us-2 (2 of 3 votes in us-east-1)", "acks_needed": 1, "commit_p50_ms": q(local)},
		{"replicas": "us-1, eu-1, eu-2 (2 acks: one must cross the ocean)", "acks_needed": 2, "commit_p50_ms": q(
			[]repl.NodeSpec{local[0], direct[2], direct[3]})},
	}
	return map[string]any{
		"setup": "primary in us-east-1a, us-1 and us-2 in us-east-1, eu-1..eu-3 in eu-west-1 (35 ms one way, 100 MB/s); " +
			"2,000 writes/s of 200 bytes for 2 s, async",
		"rows":   rows,
		"quorum": quorum,
	}
}

// ---------------------------------------------------------------------------
// 6. Partitioning: shards of replication groups, hot keys, adding a shard.

// Partitioning: 4 shards, each 1 primary + 2 replicas, 10,000 keys,
// 20,000 Zipf-distributed writes and reads (s = 1.1). Then a fifth shard.
func Partitioning() map[string]any {
	build := func(name string) *repl.Cluster {
		specs := repl.StandardReplicas(2)
		for i := range specs {
			specs[i].ID = name + "/" + specs[i].ID
		}
		return repl.New(repl.Config{Primary: repl.NodeSpec{ID: name + "/primary", Zone: "us-east-1a", Region: "us-east-1"},
			Replicas: specs})
	}
	sh := repl.NewSharded(4, 64, build)
	keys := make([]string, 10000)
	initial := map[string]string{}
	for i := range keys {
		keys[i] = fmt.Sprintf("user:%05d", i)
		initial[keys[i]] = "v0"
	}
	sh.Load(initial)
	weights := make([]float64, len(keys))
	sum := 0.0
	for i := range keys {
		weights[i] = 1 / math.Pow(float64(i+1), 1.1)
		sum += weights[i]
	}
	keyCount := map[string]int{}
	share := map[string]float64{} // of all writes (and reads): the popularity of the shard's keys, added up
	for _, k := range keys {
		keyCount[sh.Owner(k)]++
	}
	// Writes in proportion to popularity: 20,000 of them, deterministically.
	// The shares come from the weights: most keys get less than half a write.
	total := 20000
	for i, k := range keys {
		n := int(math.Round(weights[i] / sum * float64(total)))
		share[sh.Owner(k)] += weights[i] / sum
		for j := 0; j < n && j < 3; j++ {
			sh.Write(k, fmt.Sprintf("v%d", j))
		}
	}
	sh.RunFor(time.Second)
	hot := keys[0]
	hotShare := weights[0] / sum
	type shardRow struct {
		Shard       string  `json:"shard"`
		Keys        int     `json:"keys"`
		WriteShare  float64 `json:"write_share_pct"`
		ReadsPerRep float64 `json:"read_share_per_replica_pct"`
	}
	var rows []shardRow
	for _, s := range sh.Shards() {
		w := share[s] * 100
		rows = append(rows, shardRow{Shard: s, Keys: keyCount[s], WriteShare: math.Round(w*10) / 10,
			ReadsPerRep: math.Round(w/2*10) / 10})
	}
	before := map[string]string{}
	for _, k := range keys {
		before[k] = sh.Owner(k)
	}
	moved, bytes := sh.AddShard("shard-4", keys)
	modMoved := 0
	for _, k := range keys {
		h := repl.HashKey(k)
		if h%4 != h%5 {
			modMoved++
		}
	}
	// Every moved key is on the new shard's primary and replicas.
	g := sh.Group("shard-4")
	ok := 0
	for _, k := range keys {
		if sh.Owner(k) == "shard-4" {
			if _, found := g.Value("shard-4/replica-2", k); found {
				ok++
			}
		}
	}
	sort.Slice(rows, func(i, j int) bool { return rows[i].Shard < rows[j].Shard })
	return map[string]any{
		"setup": "4 shards on a consistent-hash ring (64 virtual nodes each), each shard 1 primary + 2 replicas; " +
			"10,000 keys, writes and reads Zipf-distributed (s = 1.1)",
		"shards":                     rows,
		"hot_key":                    hot,
		"hot_key_share_pct":          math.Round(hotShare*1000) / 10,
		"hot_key_shard":              before[hot],
		"add_shard_moved_keys":       moved,
		"add_shard_moved_pct":        math.Round(float64(moved)/float64(len(keys))*1000) / 10,
		"add_shard_bytes_copied":     bytes,
		"moved_keys_on_new_replicas": ok,
		"mod_n_would_move_pct":       math.Round(float64(modMoved)/float64(len(keys))*1000) / 10,
	}
}
