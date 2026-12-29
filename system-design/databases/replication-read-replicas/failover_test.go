// Unit tests of failover: lease expiry and election, lost writes with async
// replication, none with semisync or quorum, fencing by lease and by epoch,
// split brain without fencing, rewind of a forked primary, and catch-up by
// WAL or by snapshot.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"errors"
	"fmt"
	"testing"
	"time"
)

// writeBurst sends n writes to the primary, one every gap, and returns them.
func writeBurst(c *Cluster, prefix string, n int, gap time.Duration, m Mode) []*Commit {
	var out []*Commit
	for i := 0; i < n; i++ {
		out = append(out, c.WriteTo(c.Primary(), fmt.Sprintf("%s%d", prefix, i), fmt.Sprintf("v%d", i), m, nil))
		c.RunFor(gap)
	}
	return out
}

func TestPrimaryCrashPromotesTheReplicaWithMostWAL(t *testing.T) {
	c := newTestCluster(3, Async, func(cfg *Config) {
		cfg.Replicas[0].ApplyDelay = time.Hour // replica-1 receives but does not apply: still has the most WAL
		cfg.Replicas[1].ApplyCost = time.Millisecond
	})
	writeBurst(c, "k", 50, time.Millisecond, Async)
	c.RunFor(100 * time.Millisecond)
	crashAt := c.Now()
	_ = c.Crash("primary")
	c.RunFor(5 * time.Second)
	if p := c.Primary(); p == "primary" || c.Epoch() != 2 {
		t.Fatalf("primary %s epoch %d", p, c.Epoch())
	}
	h := c.History()
	if len(h) != 2 || h[1].Epoch != 2 {
		t.Fatalf("history %+v", h)
	}
	// Failover takes the lease TTL at most, plus promotion.
	if d := h[1].At.Sub(crashAt); d > c.Config().LeaseTTL || d <= 0 {
		t.Fatalf("elected %v after the crash", d)
	}
	// The new primary replayed its backlog before accepting writes.
	cm := c.Write("after", "x")
	c.RunFor(10 * time.Millisecond)
	if cm.Err != nil || cm.Epoch != 2 {
		t.Fatalf("write after failover: %v epoch %d", cm.Err, cm.Epoch)
	}
	if v, ok := c.Value(c.Primary(), "k49"); !ok || v.Value != "v49" {
		t.Fatal("new primary lost replicated data")
	}
}

// lostAfterFailover writes continuously, crashes the primary mid-stream,
// waits for the failover, and counts acknowledged writes missing on the new
// primary.
var lostDebug = false

func lostAfterFailover(t *testing.T, m Mode) (acked, lost int) {
	c := newTestCluster(3, m, func(cfg *Config) {
		// A far replica set: acks take a while, so async has a window.
		cfg.Net = NetConfig{CrossZone: LinkSpec{Latency: 2 * time.Millisecond, Jitter: 500 * time.Microsecond, Bandwidth: 1.25e9}}
	})
	var all []*Commit
	for i := 0; i < 400; i++ {
		all = append(all, c.WriteTo("primary", fmt.Sprintf("k%d", i), "v", m, nil))
		c.RunFor(100 * time.Microsecond)
	}
	_ = c.Crash("primary")
	c.RunFor(5 * time.Second)
	np := c.Primary()
	for _, cm := range all {
		if !cm.Resolved() {
			t.Fatalf("%v: commit %s never resolved", m, cm.Key)
		}
		if cm.Err != nil {
			continue
		}
		acked++
		if v, ok := c.Value(np, cm.Key); !ok || v.LSN != cm.LSN {
			lost++
			if lostDebug {
				t.Logf("%v lost %s lsn %d acks %d degraded %v done %v; new primary %s status %+v", m, cm.Key, cm.LSN, cm.Acks, cm.Degraded, cm.Done, np, c.Status())
			}
		}
	}
	return acked, lost
}

func TestAsyncLosesAcknowledgedWritesOnFailoverSemiSyncAndQuorumDoNot(t *testing.T) {
	a, lost := lostAfterFailover(t, Async)
	if lost == 0 || a == 0 {
		t.Fatalf("async: %d acked, %d lost; want some lost", a, lost)
	}
	for _, m := range []Mode{SemiSync, Quorum} {
		a, lost := lostAfterFailover(t, m)
		if lost != 0 || a == 0 {
			t.Fatalf("%v: %d acked, %d lost", m, a, lost)
		}
	}
}

func TestRestartedOldPrimaryRewindsItsForkedTailAndCountsLostWrites(t *testing.T) {
	c := newTestCluster(2, Async, func(cfg *Config) { cfg.Trace = true })
	writeBurst(c, "k", 20, time.Millisecond, Async)
	c.RunFor(50 * time.Millisecond)
	// Cut the primary off from its replicas just before three more writes:
	// they commit locally (async) and never leave.
	_ = c.Partition("primary")
	tail := writeBurst(c, "tail", 3, time.Millisecond, Async)
	for _, cm := range tail {
		if cm.Err != nil {
			t.Fatalf("write in the tail: %v", cm.Err)
		}
	}
	_ = c.Crash("primary")
	c.Heal()
	c.RunFor(5 * time.Second)
	if c.Primary() == "primary" {
		t.Fatal("no failover")
	}
	_ = c.Restart("primary")
	c.RunFor(2 * time.Second)
	st := c.Stats()
	if st.Rewinds != 1 || st.RewoundRecords != 3 || st.RewoundAcked != 3 {
		t.Fatalf("stats %+v", st)
	}
	np := c.Primary()
	for _, s := range c.Status() {
		if s.ID == "primary" && (s.Role != "replica" || s.Upstream != np || s.LagBytes != 0) {
			t.Fatalf("old primary after rejoining: %+v", s)
		}
	}
	// The old primary now has exactly the new primary's data.
	for _, cm := range tail {
		if _, ok := c.Value("primary", cm.Key); ok {
			t.Fatalf("%s survived the rewind", cm.Key)
		}
	}
}

func TestPartitionedPrimaryFencesItselfBeforeTheNewOneIsElected(t *testing.T) {
	c := newTestCluster(2, Async, func(cfg *Config) { cfg.Trace = true })
	writeBurst(c, "k", 5, time.Millisecond, Async)
	_ = c.Partition("primary")
	// Clients that can still reach the old primary keep writing to it.
	var oldAcked []time.Time
	var firstNew time.Time
	for i := 0; i < 1000; i++ {
		cm := c.WriteTo("primary", fmt.Sprintf("x%d", i), "v", Async, nil)
		c.RunFor(5 * time.Millisecond)
		if cm.Err == nil {
			oldAcked = append(oldAcked, cm.Done)
		}
		if p := c.Primary(); p != "primary" && firstNew.IsZero() {
			if w := c.WriteTo(p, "probe", "v", Async, nil); w.Err == nil {
				firstNew = c.Now()
			}
		}
	}
	if firstNew.IsZero() {
		t.Fatal("no new primary")
	}
	last := oldAcked[len(oldAcked)-1]
	if !last.Before(firstNew) {
		t.Fatalf("split brain: old primary acknowledged at %v, new primary wrote at %v", last, firstNew)
	}
	if c.Stats().FencedWrites == 0 {
		t.Fatal("no write was refused by the fenced primary")
	}
}

func TestSplitBrainWithoutFencing(t *testing.T) {
	c := newTestCluster(2, Async, func(cfg *Config) { cfg.NoFencing = true })
	writeBurst(c, "k", 5, time.Millisecond, Async)
	_ = c.Partition("primary")
	both := 0
	for i := 0; i < 1000; i++ {
		cm := c.WriteTo("primary", fmt.Sprintf("x%d", i), "v", Async, nil)
		c.RunFor(5 * time.Millisecond)
		if p := c.Primary(); p != "primary" && cm.Err == nil {
			both++ // the old primary still acknowledges while a new one exists
		}
	}
	if both == 0 {
		t.Fatal("without fencing the old primary should keep accepting writes")
	}
}

func TestPausedPrimaryIsFencedByEpochWhenItWakesUp(t *testing.T) {
	c := newTestCluster(2, Async, func(cfg *Config) { cfg.Trace = true })
	writeBurst(c, "k", 5, time.Millisecond, Async)
	// A write lands just before a long pause: it is flushed after the pause,
	// with the old epoch, and shipped to replicas that follow the new primary.
	late := c.WriteTo("primary", "late", "v", Async, nil)
	_ = c.Pause("primary", 4*time.Second)
	c.RunFor(6 * time.Second)
	st := c.Stats()
	if c.Primary() == "primary" || st.FencedBatches == 0 || st.StepDowns != 1 {
		t.Fatalf("primary %s stats %+v", c.Primary(), st)
	}
	// The lease ended during the pause: the client must not hear "committed".
	if !errors.Is(late.Err, ErrLeaseLost) {
		t.Fatalf("the write from before the pause: %v", late.Err)
	}
	for _, s := range c.Status() {
		if s.ID == "primary" && s.Role != "replica" {
			t.Fatalf("old primary still %s", s.Role)
		}
	}
}

func TestEpochFencingRejectsAnOldEpochBatchEvenWithMatchingLSN(t *testing.T) {
	c := newTestCluster(1, Async, nil)
	r := c.nodes["replica-1"]
	r.epoch = 3
	c.onBatch(r, "primary", 2, []Record{{Start: 0, LSN: 40, Epoch: 2, Key: "k", Value: "vvvvvvvv"}})
	if c.st.FencedBatches != 1 || r.nextLSN != 0 {
		t.Fatalf("fenced %d next %d", c.st.FencedBatches, r.nextLSN)
	}
	c.cfg.NoFencing = true
	c.onBatch(r, "primary", 2, []Record{{Start: 0, LSN: 40, Epoch: 2, Key: "k", Value: "vvvvvvvv"}})
	if r.nextLSN != 40 {
		t.Fatal("without fencing the old epoch's WAL is accepted")
	}
}

func TestReplicaCatchesUpFromWALOrFromSnapshot(t *testing.T) {
	for _, tc := range []struct {
		name     string
		down     time.Duration
		slots    bool
		snapshot bool
	}{{"short outage", 100 * time.Millisecond, false, false},
		{"long outage", 2 * time.Second, false, true},
		{"long outage with a replication slot", 2 * time.Second, true, false}} {
		c := newTestCluster(2, Async, func(cfg *Config) {
			cfg.WALRetainBytes = 20_000
			cfg.ReplicationSlots = tc.slots
		})
		rows := map[string]string{}
		for i := 0; i < 1000; i++ {
			rows[fmt.Sprintf("row-%d", i)] = "initial"
		}
		c.Load(rows)
		_ = c.Crash("replica-2")
		for end := c.Now().Add(tc.down); c.Now().Before(end); {
			c.Write(fmt.Sprintf("row-%d", c.Stats().WALMessages%1000), "value-0123456789")
			c.RunFor(time.Millisecond)
		}
		_ = c.Restart("replica-2")
		c.RunFor(time.Second)
		st := c.Stats()
		if (st.CatchupsSnapshot == 1) != tc.snapshot || (st.CatchupsWAL == 1) == tc.snapshot {
			t.Fatalf("%s: %+v", tc.name, st)
		}
		s := c.Status()
		if s[2].LagBytes != 0 || s[2].Rows != 1000 {
			t.Fatalf("%s: replica-2 %+v", tc.name, s[2])
		}
		pv, _ := c.Value("primary", "row-7")
		rv, _ := c.Value("replica-2", "row-7")
		if pv != rv {
			t.Fatalf("%s: row-7 primary %+v replica %+v", tc.name, pv, rv)
		}
		if tc.slots && s[0].WALStart != 0 {
			// The slot kept every byte the replica had not flushed.
			if s[0].WALStart > s[2].Flushed {
				t.Fatalf("slot did not pin the WAL: %+v", s[0])
			}
		}
	}
}

func TestManualPromotionAndNoPrimaryWhenNoReplicaIsReachable(t *testing.T) {
	c := newTestCluster(1, Async, func(cfg *Config) { cfg.ManualFailover = true })
	_ = c.Crash("primary")
	c.RunFor(5 * time.Second)
	if c.Primary() != "primary" {
		t.Fatal("manual failover promoted on its own")
	}
	if err := c.Promote("replica-1"); err != nil {
		t.Fatal(err)
	}
	c.RunFor(time.Second)
	if cm := c.Write("k", "v"); c.Primary() != "replica-1" {
		t.Fatalf("primary %s err %v", c.Primary(), cm.Err)
	}

	d := newTestCluster(1, Async, nil)
	_ = d.Partition("replica-1")
	_ = d.Crash("primary")
	d.RunFor(5 * time.Second)
	if d.Epoch() != 1 {
		t.Fatal("an unreachable replica was promoted")
	}
	if cm := d.Write("k", "v"); !errors.Is(cm.Err, ErrNodeDown) {
		t.Fatalf("err %v", cm.Err)
	}
}
