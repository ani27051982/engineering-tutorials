//go:build regression

// Named bugs of failover, catch-up and manual promotion, most of them found by
// a random search over crashes, restarts, pauses and partitions (chaos_test.go,
// next to the code, keeps a short version of it). Each of them lost acknowledged
// writes, left two nodes with different data, or left the cluster without a
// primary for ever.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"errors"
	"fmt"
	"strings"
	"testing"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
)

func newCluster(replicas int, m repl.Mode, mutate func(*repl.Config)) *repl.Cluster {
	cfg := repl.Config{Replicas: repl.StandardReplicas(replicas), Mode: m}
	if mutate != nil {
		mutate(&cfg)
	}
	return repl.New(cfg)
}

// put writes n records of the same size to the primary, 5 ms apart.
func put(c *repl.Cluster, prefix string, n int, m repl.Mode) []*repl.Commit {
	var out []*repl.Commit
	for i := 0; i < n; i++ {
		out = append(out, c.WriteTo(c.Primary(), fmt.Sprintf("%s%d", prefix, i), "v", m, nil))
		c.RunFor(5 * time.Millisecond)
	}
	return out
}

func crash(t *testing.T, c *repl.Cluster, ids ...string) {
	t.Helper()
	for _, id := range ids {
		if err := c.Crash(id); err != nil {
			t.Fatal(err)
		}
	}
}

func restart(t *testing.T, c *repl.Cluster, ids ...string) {
	t.Helper()
	for _, id := range ids {
		if err := c.Restart(id); err != nil {
			t.Fatal(err)
		}
	}
}

// waitPrimary runs until another node than old was elected.
func waitPrimary(t *testing.T, c *repl.Cluster, old string) string {
	t.Helper()
	for i := 0; c.Primary() == old; i++ {
		if i > 10_000 {
			t.Fatalf("no failover from %s after %v", old, c.Now().Sub(repl.Epoch))
		}
		c.RunFor(time.Millisecond)
	}
	return c.Primary()
}

// accepts fails the test if a write in mode m does not commit.
func accepts(t *testing.T, c *repl.Cluster, m repl.Mode) {
	t.Helper()
	cm := c.WriteTo(c.Primary(), "probe", "v", m, nil)
	c.RunFor(time.Second)
	if !cm.Resolved() || cm.Err != nil {
		t.Fatalf("%v write on %s (epoch %d): %v", m, c.Primary(), c.Epoch(), cm.Err)
	}
}

// sameData fails the test unless every node has the primary's value of
// every key, and says so with lag 0.
func sameData(t *testing.T, c *repl.Cluster, keys ...string) {
	t.Helper()
	p := c.Primary()
	for _, st := range c.Status() {
		if st.LagBytes != 0 {
			t.Fatalf("%s did not catch up: %+v", st.ID, st)
		}
		for _, k := range keys {
			want, wok := c.Value(p, k)
			if got, ok := c.Value(st.ID, k); got != want || ok != wok {
				t.Fatalf("lag 0, but %s on %s = %+v (%v), on the primary %s %+v (%v)", k, st.ID, got, ok, p, want, wok)
			}
		}
	}
}

func keys(prefix string, n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("%s%d", prefix, i)
	}
	return out
}

// Bug: the coordinator watched the lease again only after a promotion had
// finished. A node that crashed while it was being promoted ended the
// watch, and nobody was ever elected again.
func TestRegression_ACrashDuringThePromotionElectsAgain(t *testing.T) {
	c := newCluster(3, repl.Quorum, nil)
	put(c, "k", 1, repl.Quorum)
	crash(t, c, "primary")
	first := waitPrimary(t, c, "primary")
	crash(t, c, first) // still replaying: PromoteCost is 50 ms
	second := waitPrimary(t, c, first)
	c.RunFor(time.Second)
	restart(t, c, first)
	accepts(t, c, repl.Quorum)
	if second == first || c.Epoch() != 3 {
		t.Fatalf("primary %s epoch %d", second, c.Epoch())
	}
}

// Bug: the election compared only the number of WAL bytes. An old primary
// that had written a lot on its own came back, won with its long tail of an
// older epoch, and threw away the quorum writes of the epoch after it.
func TestRegression_ElectionPrefersTheNewestEpochOverTheMostWAL(t *testing.T) {
	c := newCluster(2, repl.Quorum, nil)
	put(c, "base", 1, repl.Quorum)
	if err := c.Partition("primary"); err != nil {
		t.Fatal(err)
	}
	put(c, "tail", 50, repl.Async) // on the old primary only
	crash(t, c, "primary")
	c.Heal()
	np := waitPrimary(t, c, "primary")
	c.RunFor(time.Second)
	order := c.Write("order", "paid")
	c.RunFor(50 * time.Millisecond)
	if order.Err != nil {
		t.Fatal(order.Err)
	}
	crash(t, c, np)
	// The old primary cannot reach the crashed one, so it still has its tail
	// when the lease runs out.
	restart(t, c, "primary")
	waitPrimary(t, c, np)
	c.RunFor(time.Second)
	if v, ok := c.Value(c.Primary(), "order"); !ok || c.IsLost(order) {
		t.Fatalf("the quorum write is gone after %s took over: %+v", c.Primary(), v)
	}
}

// Bug: with fewer than a quorum's worth of members left, the coordinator
// still promoted whoever answered. The one replica without the quorum write
// became the primary, and the nodes that had it undid it when they returned.
func TestRegression_NoElectionWhenAQuorumWriteMayBeMissing(t *testing.T) {
	c := newCluster(2, repl.Quorum, nil)
	crash(t, c, "replica-2")
	order := c.Write("order", "paid") // on primary and replica-1: 2 of 3
	c.RunFor(50 * time.Millisecond)
	if order.Err != nil {
		t.Fatal(order.Err)
	}
	crash(t, c, "primary", "replica-1")
	restart(t, c, "replica-2")
	c.RunFor(10 * time.Second)
	restart(t, c, "replica-1") // now 2 of 3 answer, and one of them has it
	c.RunFor(5 * time.Second)
	restart(t, c, "primary")
	c.RunFor(5 * time.Second)
	accepts(t, c, repl.Quorum)
	if c.IsLost(order) {
		t.Fatal("IsLost")
	}
	if v, ok := c.Value(c.Primary(), "order"); !ok || v.LSN != order.LSN {
		t.Fatalf("order on %s = %+v %v", c.Primary(), v, ok)
	}
	sameData(t, c, "order")
}

// Bug: the fork point was looked up in the first epoch after a node's last
// record only. After two failovers, the second one to a replica that was
// far behind, a returning node was told it had not forked: it kept records
// nobody else had, and with records of the same size its lag was 0.
func TestRegression_TheForkPointLooksAtEveryLaterEpoch(t *testing.T) {
	c := newCluster(3, repl.Async, nil)
	take := func(old, next string) { // wait for the election, or promote by hand when too few nodes are up for one
		c.RunFor(5 * time.Second)
		if c.Primary() != next {
			if err := c.Promote(next); err != nil {
				t.Fatal(err)
			}
			c.RunFor(time.Second)
		}
	}
	put(c, "a", 5, repl.Async)
	crash(t, c, "replica-3") // behind: only a0..a4
	put(c, "b", 5, repl.Async)
	crash(t, c, "replica-2", "primary")
	take("primary", "replica-1") // epoch 2 starts after b4
	crash(t, c, "replica-1")
	restart(t, c, "replica-3")
	take("replica-1", "replica-3") // epoch 3 starts after a4
	put(c, "c", 8, repl.Async)
	h := c.History()
	if len(h) != 3 || h[2].LSN >= h[1].LSN {
		t.Fatalf("the test needs a second fork below the first: %+v", h)
	}
	restart(t, c, "replica-1", "replica-2", "primary")
	c.RunFor(10 * time.Second)
	sameData(t, c, append(keys("b", 5), keys("c", 8)...)...)
}

// Bug: only another node could ever be elected. A primary whose lease ran
// out while no replica was up (a reboot, or a cut-off coordinator) stayed
// read-only for ever, and the first replica to return was promoted and the
// primary, which had every acknowledged write, undid them.
func TestRegression_ThePrimaryCanWinItsLeaseBack(t *testing.T) {
	for _, tc := range []struct {
		name      string
		out, back func(c *repl.Cluster) error
	}{
		{"reboot", func(c *repl.Cluster) error { return c.Crash("primary") }, func(c *repl.Cluster) error { return c.Restart("primary") }},
		{"cut off", func(c *repl.Cluster) error { return c.Partition("primary") }, func(c *repl.Cluster) error { c.Heal(); return nil }},
	} {
		t.Run(tc.name, func(t *testing.T) {
			c := newCluster(2, repl.Async, nil)
			crash(t, c, "replica-1", "replica-2")
			acked := put(c, "k", 20, repl.Async)
			if err := tc.out(c); err != nil {
				t.Fatal(err)
			}
			c.RunFor(5 * time.Second) // longer than the lease
			if err := tc.back(c); err != nil {
				t.Fatal(err)
			}
			c.RunFor(5 * time.Second)
			accepts(t, c, repl.Async)
			restart(t, c, "replica-2")
			c.RunFor(5 * time.Second)
			for _, cm := range acked {
				if _, ok := c.Value(c.Primary(), cm.Key); cm.Err != nil || !ok {
					t.Fatalf("%s: err %v, on %s: %v", cm.Key, cm.Err, c.Primary(), ok)
				}
			}
		})
	}
}

// Bug: a node that crashed while it was being promoted and came back inside
// its lease was the primary at once, without the replay of its backlog that
// the promotion is for: strong reads did not find acknowledged writes.
func TestRegression_ARestartDuringThePromotionStillReplaysTheBacklog(t *testing.T) {
	c := newCluster(1, repl.SemiSync, func(cfg *repl.Config) { cfg.Replicas[0].ApplyDelay = 10 * time.Second })
	cm := c.Write("k", "v")
	c.RunFor(50 * time.Millisecond)
	if cm.Err != nil || cm.Acks != 1 {
		t.Fatalf("err %v acks %d", cm.Err, cm.Acks)
	}
	crash(t, c, "primary")
	np := waitPrimary(t, c, "primary")
	crash(t, c, np)
	restart(t, c, np)
	c.RunFor(200 * time.Millisecond)
	if _, ok := c.Value(np, "k"); !ok {
		t.Fatalf("%s is the primary and does not have the write it acknowledged: %+v", np, c.Status())
	}
	accepts(t, c, repl.Async)
}

// Bug: a relay that undid forked records did not tell the replicas that
// stream from it. They kept the records, and the relay believed they already
// had everything up to that LSN: with records of the same size, other data
// and lag 0 for ever.
func TestRegression_ARelayThatRewindsTakesItsChildrenWithIt(t *testing.T) {
	c := repl.New(repl.Config{Replicas: append(repl.StandardReplicas(3),
		repl.NodeSpec{ID: "leaf", Zone: "us-east-1b", Region: "us-east-1", Upstream: "replica-2"})})
	put(c, "a", 1, repl.Async)
	crash(t, c, "replica-1", "replica-3")
	put(c, "x", 1, repl.Async)                         // on primary, replica-2 and leaf
	for _, id := range []string{"replica-2", "leaf"} { // both miss the election
		if err := c.Pause(id, 3*time.Second); err != nil {
			t.Fatal(err)
		}
	}
	crash(t, c, "primary")
	restart(t, c, "replica-1", "replica-3")
	waitPrimary(t, c, "primary")
	c.RunFor(5 * time.Second)
	put(c, "y", 3, repl.Async)
	restart(t, c, "primary")
	c.RunFor(5 * time.Second)
	sameData(t, c, "x0", "y0", "y1", "y2")
}

// Bug: after a restart a relay forgot who streamed from it, and the
// replicas behind it did not notice: they never got WAL again.
func TestRegression_ARelayThatRestartsStreamsAgain(t *testing.T) {
	c := repl.New(repl.Config{Replicas: []repl.NodeSpec{
		{ID: "relay", Zone: "eu-west-1a", Region: "eu-west-1"},
		{ID: "leaf", Zone: "eu-west-1b", Region: "eu-west-1", Upstream: "relay"},
	}})
	put(c, "a", 1, repl.Async)
	c.RunFor(time.Second)
	crash(t, c, "relay")
	put(c, "b", 1, repl.Async)
	restart(t, c, "relay")
	put(c, "c", 3, repl.Async)
	c.RunFor(5 * time.Second)
	sameData(t, c, "a0", "b0", "c0", "c1", "c2")
}

// Bug: the lease was checked when a write arrived, not when it was
// acknowledged. A primary that was paused in between told the client
// "committed" seconds after a new primary, which never saw the write, was
// elected.
func TestRegression_APrimaryPastItsLeaseAcknowledgesNothing(t *testing.T) {
	for _, m := range repl.Modes {
		c := newCluster(2, m, nil)
		put(c, "k", 1, m)
		late := c.Write("late", "v")
		if err := c.Pause("primary", 4*time.Second); err != nil {
			t.Fatal(err)
		}
		c.RunFor(6 * time.Second)
		if !late.Resolved() || late.Err == nil {
			t.Fatalf("%v: acknowledged at %v although %s was elected before (lost: %v)", m, late.Done.Sub(repl.Epoch), c.Primary(), c.IsLost(late))
		}
	}
}

// Bug: Promote never looked at the old primary. With that one cut off, both
// took writes until its lease ended; and a replica that lagged was promoted
// although it lacked writes a quorum had acknowledged.
func TestRegression_ManualPromotionNeverMakesTwoPrimariesOrDropsAcknowledgedWrites(t *testing.T) {
	c := newCluster(3, repl.Quorum, nil)
	if err := c.Partition("primary"); err != nil {
		t.Fatal(err)
	}
	if err := c.Promote("replica-1"); !errors.Is(err, repl.ErrLeaseHeld) {
		t.Fatalf("promoted while the cut-off primary still holds its lease: %v", err)
	}

	c = newCluster(3, repl.Quorum, nil)
	crash(t, c, "replica-3")
	order := put(c, "order", 1, repl.Quorum)[0]
	restart(t, c, "replica-3") // up again, but it has not caught up yet
	if err := c.Promote("replica-3"); !errors.Is(err, repl.ErrBehind) || order.Err != nil {
		t.Fatalf("promoted a replica without the quorum write (%v): %v", order.Err, err)
	}
	c.RunFor(time.Second)
	// A switchover under load: the old primary stops in the same instant,
	// and what it had not acknowledged gets an unknown outcome.
	open := c.Write("open", "v")
	if err := c.Promote("replica-3"); err != nil {
		t.Fatal(err)
	}
	if !errors.Is(open.Err, repl.ErrDeposed) {
		t.Fatalf("write in flight during the switchover: %v", open.Err)
	}
	if cm := c.WriteTo("primary", "old", "v", repl.Async, nil); !errors.Is(cm.Err, repl.ErrNotPrimary) {
		t.Fatalf("the old primary still takes writes: %v", cm.Err)
	}
	c.RunFor(time.Second)
	accepts(t, c, repl.Quorum)
	sameData(t, c, "order0", "open")

	// Without an old primary, a replica that is behind another one is refused.
	c = newCluster(2, repl.Async, func(cfg *repl.Config) { cfg.ManualFailover = true })
	crash(t, c, "replica-2")
	put(c, "k", 3, repl.Async)
	crash(t, c, "primary")
	c.RunFor(5 * time.Second)
	restart(t, c, "replica-2")
	if err := c.Promote("replica-2"); !errors.Is(err, repl.ErrBehind) {
		t.Fatalf("promoted the replica that is behind: %v", err)
	}
	if err := c.Promote("replica-1"); err != nil {
		t.Fatal(err)
	}
	c.RunFor(time.Second)
	accepts(t, c, repl.Async)
}

// Bug: a node whose fork point was older than its WAL threw its data away
// and asked for WAL from LSN 0. The new primary still had that WAL and
// streamed it, so rows from before the WAL (the initial load) were missing
// on that node for ever, with lag 0.
func TestRegression_ANodeThatCannotRewindGetsASnapshot(t *testing.T) {
	c := newCluster(2, repl.Async, func(cfg *repl.Config) { cfg.WALRetainBytes = 1000 })
	c.Load(map[string]string{"init": "1"})
	put(c, "a", 1, repl.Async)
	if err := c.Partition("primary"); err != nil {
		t.Fatal(err)
	}
	put(c, "tail", 100, repl.Async) // far more than 1,000 bytes: the fork point is gone from its WAL
	waitPrimary(t, c, "primary")
	c.RunFor(time.Second)
	c.Heal()
	c.RunFor(5 * time.Second)
	accepts(t, c, repl.Quorum)
	sameData(t, c, "init", "a0", "tail0", "tail99", "probe")
	if st := c.Stats(); st.CatchupsSnapshot != 1 {
		t.Fatalf("%d snapshots", st.CatchupsSnapshot)
	}
}

// Bug: a primary that sent a replica a snapshot counted it at once as an
// acknowledgement of everything in it. A quorum write was acknowledged with
// one copy fewer than promised, while the snapshot was still on its way.
func TestRegression_ASnapshotOnItsWayIsNoAcknowledgement(t *testing.T) {
	c := newCluster(1, repl.Quorum, func(cfg *repl.Config) {
		cfg.WALRetainBytes = 100
		cfg.AckTimeout = 5 * time.Second
		cfg.Net.SameZone = repl.LinkSpec{Latency: 100 * time.Millisecond, Bandwidth: 1e9}
	})
	crash(t, c, "replica-1")
	put(c, "old", 20, repl.Async)
	order := c.WriteTo("primary", "order", "paid", repl.Quorum, nil)
	c.RunFor(10 * time.Millisecond)
	restart(t, c, "replica-1")
	c.RunFor(150 * time.Millisecond) // the primary answered with a snapshot; it arrives 50 ms from now
	c.WriteTo("primary", "next", "v", repl.Async, nil)
	c.RunFor(10 * time.Millisecond)
	if f := c.Status()[1].Flushed; f != 0 || order.Resolved() {
		t.Fatalf("the replica has %d bytes, the quorum write is resolved: %v (err %v, acks %d)", f, order.Resolved(), order.Err, order.Acks)
	}
	c.RunFor(time.Second)
	if order.Err != nil || !order.Resolved() || c.Stats().CatchupsSnapshot == 0 {
		t.Fatalf("after the snapshot: %v, %+v", order.Err, c.Stats())
	}
}

// Bug: a replica that waited for a snapshot went on applying its old WAL,
// which came from a dead branch, and acknowledged it. The new primary took
// that for copies of its own records: a quorum write was acknowledged with
// one copy too few and lost in the next failover.
func TestRegression_AReplicaThatWaitsForASnapshotAcknowledgesNothing(t *testing.T) {
	c := newCluster(3, repl.Quorum, func(cfg *repl.Config) {
		cfg.WALRetainBytes = 200
		cfg.LeaseTTL = 200 * time.Millisecond
		cfg.Net.SameZone = repl.LinkSpec{Latency: time.Millisecond, Bandwidth: 1e6}
		cfg.Net.CrossZone = cfg.Net.SameZone
	})
	c.Load(map[string]string{"big": strings.Repeat("x", 100_000)}) // the snapshot is on the wire for 100 ms
	if err := c.SetApplyDelay("replica-2", time.Second); err != nil {
		t.Fatal(err)
	}
	put(c, "a", 1, repl.Async)
	crash(t, c, "replica-1", "replica-3")
	put(c, "tail", 100, repl.Async) // on the primary and replica-2 only
	crash(t, c, "primary")
	if err := c.Partition("replica-2"); err != nil {
		t.Fatal(err)
	}
	restart(t, c, "replica-1", "replica-3")
	waitPrimary(t, c, "primary")
	c.RunFor(600 * time.Millisecond) // replica-2 applies the dead branch and drops its WAL at the fork point
	c.Heal()
	c.RunFor(20 * time.Millisecond) // the new primary is sending it a snapshot
	order := c.Write("order", "paid")
	c.RunFor(30 * time.Millisecond)
	if st := c.Status()[2]; !st.Forked || st.Applied >= st.Flushed || c.Stats().CatchupsSnapshot != 0 {
		t.Fatalf("replica-2 should still apply its dead branch and wait for the snapshot: %+v", st)
	}
	if order.Resolved() {
		t.Fatalf("the quorum write is resolved with 2 of 4 copies: err %v, acks %d", order.Err, order.Acks)
	}
	c.RunFor(5 * time.Second)
	accepts(t, c, repl.Quorum) // with the snapshot installed, replica-2 counts again
}

// Bug: in the handshake a replica said how much it had received, and the
// upstream took that as flushed. A write was acknowledged that was in the
// replica's memory only.
func TestRegression_TheHandshakeAcknowledgesOnlyWhatIsFlushed(t *testing.T) {
	c := newCluster(1, repl.Quorum, func(cfg *repl.Config) { cfg.ReplicaFlushCost = 50 * time.Millisecond })
	order := c.Write("order", "paid")
	c.RunFor(5 * time.Millisecond) // received, the flush takes 50 ms
	c.Heal()                       // makes every replica shake hands again
	c.RunFor(5 * time.Millisecond)
	c.WriteTo("primary", "next", "v", repl.Async, nil)
	c.RunFor(5 * time.Millisecond)
	if f := c.Status()[1].Flushed; f != 0 || order.Resolved() {
		t.Fatalf("the replica has flushed %d bytes, the quorum write is resolved: %v (acks %d)", f, order.Resolved(), order.Acks)
	}
	c.RunFor(100 * time.Millisecond)
	if order.Err != nil || !order.Resolved() {
		t.Fatalf("after the flush: %v", order.Err)
	}
}

// Bug: a snapshot whose receiver crashed pinned the primary's WAL until that
// replica came back, whatever the retention limit said.
func TestRegression_ACrashedReceiverOfASnapshotDoesNotPinTheWAL(t *testing.T) {
	for _, gone := range []func(*repl.Cluster) error{
		func(c *repl.Cluster) error { return c.Crash("replica-2") },
		func(c *repl.Cluster) error { return c.Partition("replica-2") },
	} {
		c := newCluster(2, repl.Async, func(cfg *repl.Config) {
			cfg.WALRetainBytes = 1000
			cfg.Net.CrossZone = repl.LinkSpec{Latency: 20 * time.Millisecond, Bandwidth: 1e6}
		})
		crash(t, c, "replica-2")
		put(c, "a", 100, repl.Async)
		restart(t, c, "replica-2")
		c.RunFor(25 * time.Millisecond) // the snapshot is on its way
		if err := gone(c); err != nil {
			t.Fatal(err)
		}
		put(c, "b", 300, repl.Async)
		if p := c.Status()[0]; p.Flushed-p.WALStart > 1100 {
			t.Fatalf("the primary keeps %d bytes of WAL, the limit is 1000", p.Flushed-p.WALStart)
		}
	}
}

// Bug: changing the apply delay of a crashed replica started an apply that
// the restart then cancelled without clearing its flag: the replica never
// applied a record again.
func TestRegression_ADelayChangedWhileAReplicaIsDownDoesNotStopItsApply(t *testing.T) {
	c := newCluster(1, repl.Async, func(cfg *repl.Config) { cfg.Replicas[0].ApplyDelay = time.Minute })
	put(c, "a", 1, repl.Async)
	c.RunFor(time.Second)
	crash(t, c, "replica-1")
	if err := c.SetApplyDelay("replica-1", 0); err != nil {
		t.Fatal(err)
	}
	restart(t, c, "replica-1")
	put(c, "b", 3, repl.Async)
	c.RunFor(time.Second)
	sameData(t, c, "a0", "b2")
}

// Bug: "semisync has fallen back" was one flag for the whole cluster, and a
// timeout resolved every waiting semisync commit, whichever node it was on.
// A cut-off old primary switched semisync off on the new one.
func TestRegression_AFallbackOnTheOldPrimaryDoesNotDegradeTheNewOne(t *testing.T) {
	c := newCluster(2, repl.SemiSync, nil)
	if err := c.Partition("primary"); err != nil {
		t.Fatal(err)
	}
	old := c.WriteTo("primary", "old", "v", repl.SemiSync, nil)
	np := waitPrimary(t, c, "primary")
	c.RunFor(time.Second)
	if !old.Degraded {
		t.Fatal("the test needs a fallback on the old primary")
	}
	cm := c.WriteTo(np, "new", "v", repl.SemiSync, nil)
	c.RunFor(50 * time.Millisecond)
	if cm.Err != nil || cm.Degraded || cm.Acks != 1 || c.Degraded() {
		t.Fatalf("semisync on the new primary: err %v degraded %v acks %d", cm.Err, cm.Degraded, cm.Acks)
	}
}

// Bug: a cascaded replica has no vote, but once it was promoted its own copy
// counted as one: with 3 replicas and a relayed one, a "quorum" write was on
// 2 of the 4 members only.
func TestRegression_APromotedCascadedReplicaNeedsAMajorityOfTheMembers(t *testing.T) {
	c := repl.New(repl.Config{Mode: repl.Quorum, AckTimeout: 50 * time.Millisecond, Replicas: append(repl.StandardReplicas(3),
		repl.NodeSpec{ID: "leaf", Zone: "us-east-1b", Region: "us-east-1", Upstream: "replica-1"})})
	put(c, "a", 1, repl.Quorum)
	c.RunFor(time.Second)
	if err := c.Promote("leaf"); err != nil {
		t.Fatal(err)
	}
	c.RunFor(time.Second)
	crash(t, c, "replica-2", "replica-3")
	cm := c.Write("k", "v")
	c.RunFor(time.Second)
	if !errors.Is(cm.Err, repl.ErrCommitTimeout) {
		t.Fatalf("committed with %d of 4 members: %v", cm.Acks, cm.Err)
	}
	restart(t, c, "replica-2")
	c.RunFor(time.Second)
	accepts(t, c, repl.Quorum)
}
