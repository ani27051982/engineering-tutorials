// Unit tests of the write path: commit modes, WAL shipping, acks, apply,
// lag, semisync fallback, quorum timeouts and cascading.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"errors"
	"testing"
	"time"
)

func newTestCluster(replicas int, m Mode, mutate func(*Config)) *Cluster {
	cfg := Config{Replicas: StandardReplicas(replicas), Mode: m}
	if mutate != nil {
		mutate(&cfg)
	}
	return New(cfg)
}

func resolved(t *testing.T, cm *Commit) {
	t.Helper()
	if !cm.Resolved() {
		t.Fatalf("commit %s not resolved", cm.Key)
	}
}

func TestAsyncCommitWaitsOnlyForTheLocalFlush(t *testing.T) {
	c := newTestCluster(3, Async, nil)
	cm := c.Write("k", "v1")
	c.RunFor(10 * time.Millisecond)
	resolved(t, cm)
	if cm.Err != nil || cm.Latency() != c.Config().FlushCost || cm.Acks != 0 {
		t.Fatalf("err %v latency %v acks %d", cm.Err, cm.Latency(), cm.Acks)
	}
	if cm.LSN != recordSize("k", "v1") {
		t.Fatalf("LSN %d", cm.LSN)
	}
	for _, id := range c.Nodes() {
		if v, ok := c.Value(id, "k"); !ok || v.Value != "v1" || v.LSN != cm.LSN {
			t.Fatalf("%s has %+v", id, v)
		}
	}
}

func TestSemiSyncWaitsForOneReplicaAndQuorumForAMajority(t *testing.T) {
	for _, tc := range []struct {
		mode     Mode
		replicas int
		acks     int
	}{{SemiSync, 3, 1}, {Quorum, 1, 1}, {Quorum, 3, 2}, {Quorum, 7, 4}} {
		c := newTestCluster(tc.replicas, tc.mode, nil)
		cm := c.Write("k", "v")
		c.RunFor(50 * time.Millisecond)
		resolved(t, cm)
		if cm.Err != nil || cm.Acks < tc.acks {
			t.Fatalf("%v with %d replicas: err %v acks %d, want >= %d", tc.mode, tc.replicas, cm.Err, cm.Acks, tc.acks)
		}
		if cm.Latency() <= c.Config().FlushCost+c.Config().ReplicaFlushCost {
			t.Fatalf("%v committed in %v, before any replica could flush", tc.mode, cm.Latency())
		}
	}
	if QuorumAcks(1) != 1 || QuorumAcks(3) != 2 || QuorumAcks(7) != 4 {
		t.Fatal("quorum sizes")
	}
}

func TestGroupCommitFlushesEverythingThatArrivedTogether(t *testing.T) {
	c := newTestCluster(1, Async, func(cfg *Config) { cfg.Trace = true })
	var cms []*Commit
	for i := 0; i < 5; i++ {
		cms = append(cms, c.Write("k", "v"))
	}
	c.RunFor(5 * time.Millisecond)
	// The first write starts a flush at once; the four that arrive while it
	// runs share the next one.
	f := c.Config().FlushCost
	for i, cm := range cms {
		want := 2 * f
		if i == 0 {
			want = f
		}
		if cm.Latency() != want {
			t.Fatalf("write %d latency %v, want %v", i, cm.Latency(), want)
		}
	}
	flushes := 0
	for _, e := range c.Trace() {
		if e.Node == "primary" && len(e.What) > 7 && e.What[:7] == "flushes" {
			flushes++
		}
	}
	if flushes != 2 {
		t.Fatalf("%d flushes for 5 writes arriving together, want 2", flushes)
	}
}

func TestReplicaLagInBytesAndSeconds(t *testing.T) {
	c := newTestCluster(2, Async, func(cfg *Config) {
		cfg.Replicas[1].ApplyDelay = 500 * time.Millisecond
	})
	cm := c.Write("k", "v")
	c.RunFor(100 * time.Millisecond)
	resolved(t, cm)
	st := c.Status()
	if st[1].LagBytes != 0 || st[1].Applied != cm.LSN {
		t.Fatalf("replica-1 %+v", st[1])
	}
	if st[2].LagBytes != cm.LSN || st[2].Applied != 0 || st[2].Flushed != cm.LSN {
		t.Fatalf("delayed replica %+v", st[2])
	}
	if st[2].LagSeconds < 0.09 || st[2].LagSeconds > 0.11 {
		t.Fatalf("lag %.3f s, want about 0.1", st[2].LagSeconds)
	}
	c.RunFor(time.Second)
	if st := c.Status(); st[2].LagBytes != 0 || st[2].LagSeconds != 0 {
		t.Fatalf("after the delay %+v", st[2])
	}
}

func TestSemiSyncFallsBackToAsyncWhenNoReplicaAnswersAndRecovers(t *testing.T) {
	c := newTestCluster(1, SemiSync, nil)
	if err := c.Crash("replica-1"); err != nil {
		t.Fatal(err)
	}
	cm := c.Write("k", "v1")
	c.RunFor(200 * time.Millisecond)
	resolved(t, cm)
	if cm.Err != nil || !cm.Degraded || cm.Latency() != c.Config().AckTimeout {
		t.Fatalf("err %v degraded %v latency %v", cm.Err, cm.Degraded, cm.Latency())
	}
	cm2 := c.Write("k", "v2") // already degraded: async at once
	c.RunFor(10 * time.Millisecond)
	if !cm2.Degraded || cm2.Latency() != c.Config().FlushCost || !c.Degraded() {
		t.Fatalf("second write %+v", cm2)
	}
	_ = c.Restart("replica-1")
	c.RunFor(100 * time.Millisecond)
	if c.Degraded() {
		t.Fatal("semisync did not come back after the replica caught up")
	}
	st := c.Stats()
	if st.SemiSyncFallbacks != 1 || st.SemiSyncRecoveries != 1 || st.Commits["semisync/committed_degraded"] != 2 {
		t.Fatalf("stats %+v", st)
	}
	cm3 := c.Write("k", "v3")
	c.RunFor(10 * time.Millisecond)
	if cm3.Degraded || cm3.Acks != 1 {
		t.Fatalf("third write %+v", cm3)
	}
}

func TestQuorumCommitFailsWithoutAMajority(t *testing.T) {
	c := newTestCluster(3, Quorum, nil)
	_ = c.Crash("replica-2")
	_ = c.Crash("replica-3")
	cm := c.Write("k", "v")
	c.RunFor(200 * time.Millisecond)
	resolved(t, cm)
	if !errors.Is(cm.Err, ErrCommitTimeout) || cm.Acks != 1 {
		t.Fatalf("err %v acks %d", cm.Err, cm.Acks)
	}
	// Durable on the primary (and replica-1) even though the client got an error.
	if v, ok := c.Value("primary", "k"); !ok || v.Value != "v" {
		t.Fatal("not on the primary")
	}
	if c.Stats().Commits["quorum/timeout"] != 1 {
		t.Fatal("timeout not counted")
	}
}

func TestReplicaRejectsWriteAndUnknownNode(t *testing.T) {
	c := newTestCluster(1, Async, nil)
	if cm := c.WriteTo("replica-1", "k", "v", Async, nil); !errors.Is(cm.Err, ErrNotPrimary) {
		t.Fatalf("err %v", cm.Err)
	}
	if cm := c.WriteTo("nope", "k", "v", Async, nil); !errors.Is(cm.Err, ErrUnknownNode) {
		t.Fatalf("err %v", cm.Err)
	}
}

func TestCascadingReplicaGetsWALThroughItsRelay(t *testing.T) {
	c := New(Config{Replicas: []NodeSpec{
		{ID: "relay", Zone: "eu-west-1a", Region: "eu-west-1"},
		{ID: "eu-1", Zone: "eu-west-1a", Region: "eu-west-1", Upstream: "relay"},
		{ID: "eu-2", Zone: "eu-west-1b", Region: "eu-west-1", Upstream: "relay"},
	}, Mode: Async})
	for i := 0; i < 10; i++ {
		c.Write("k", "v")
	}
	c.RunFor(time.Second)
	for _, st := range c.Status() {
		if st.LagBytes != 0 {
			t.Fatalf("%s lags %d", st.ID, st.LagBytes)
		}
	}
	var cross uint64
	for _, rb := range c.RegionBytes() {
		if rb.From == "us-east-1" && rb.To == "eu-west-1" {
			cross = rb.Bytes
		}
	}
	walBytes := c.Status()[0].Flushed
	// The WAL crossed the ocean once (plus message headers), not three times.
	if cross < walBytes || cross > 2*walBytes {
		t.Fatalf("cross-region bytes %d for %d bytes of WAL", cross, walBytes)
	}
}

func TestDeterministicRuns(t *testing.T) {
	run := func() []NodeStatus {
		c := newTestCluster(3, Quorum, nil)
		for i := 0; i < 200; i++ {
			c.Write("k", "v")
			c.RunFor(137 * time.Microsecond)
		}
		return c.Status()
	}
	a, b := run(), run()
	for i := range a {
		if a[i] != b[i] {
			t.Fatalf("runs differ: %+v vs %+v", a[i], b[i])
		}
	}
}
