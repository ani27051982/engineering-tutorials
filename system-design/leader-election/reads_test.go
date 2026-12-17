// Unit tests for reads.go: which read paths can return stale data, and
// when.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"testing"
)

func TestFollowerReadIsStaleWhileItLags(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "x", "1")
	converge(t, c)
	leader, _ := elect(t, c)
	f := leader%5 + 1
	c.Partition([]int{f})
	put(t, c, "x", "2")
	if r := c.ReadNow(f, "x", ReadFollower, 0); r.Value != "1" || r.Err != "" {
		t.Fatalf("expected the stale value from the cut-off follower: %+v", r)
	}
	if r := c.ReadNow(leader, "x", ReadLinearizable, 50); r.Value != "2" {
		t.Fatalf("linearizable read: %+v", r)
	}
	c.Heal()
	converge(t, c)
	if r := c.ReadNow(f, "x", ReadFollower, 0); r.Value != "2" {
		t.Fatalf("follower never caught up: %+v", r)
	}
}

// Without CheckQuorum a deposed leader keeps its role; a read that trusts
// the role returns stale data, ReadIndex refuses to answer.
func TestStaleLeaderReadIndexNeverAnswersStale(t *testing.T) {
	c := newReplCluster(t, five, false, 0, 1)
	put(t, c, "x", "1")
	old, _ := elect(t, c)
	c.Partition([]int{old})
	c.Run(200)
	newLeader, _, _ := c.Leader()
	p, _ := c.Propose(newLeader, Command{Kind: "put", Key: "x", Value: "2"})
	c.Await(p, 100)
	if r := c.ReadNow(old, "x", ReadLeaderLocal, 0); r.Value != "1" {
		t.Fatalf("leader-local read should be stale: %+v", r)
	}
	if r := c.ReadNow(old, "x", ReadLinearizable, 100); r.Err == "" {
		t.Fatalf("ReadIndex on a cut-off leader answered: %+v", r)
	}
	if _, err := c.Read(old, "x", ReadLease); !errors.Is(err, ErrLeaseExpired) {
		t.Fatalf("lease read on a cut-off leader: %v", err)
	}
	if r := c.ReadNow(newLeader, "x", ReadLinearizable, 100); r.Value != "2" {
		t.Fatalf("%+v", r)
	}
	// A read in flight fails when its leader steps down.
	r, err := c.Read(old, "x", ReadLinearizable)
	if err != nil {
		t.Fatal(err)
	}
	c.Heal()
	c.Run(50)
	if res, done := r.Result(); !done || res.Error() == nil {
		t.Fatalf("pending read on a deposed leader: %+v %v", res, done)
	}
}

// leaseRace builds the race that breaks lease reads without PreVote: a
// follower that has missed heartbeats (so its timer fires early, while
// the old leader's lease still runs) wins an election as soon as the old
// leader is cut off, and commits a write; the old leader then serves a
// lease read. It returns that read and whether the write committed.
func leaseRace(t *testing.T, preVote bool) (ReadResult, bool) {
	t.Helper()
	cfg := ReplicationConfig()
	cfg.PreVote = preVote
	cfg.ElectionTimeoutMin, cfg.ElectionTimeoutMax = 30, 60
	c, err := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 1}, 1)
	if err != nil {
		t.Fatal(err)
	}
	put(t, c, "x", "1")
	converge(t, c)
	old, _ := elect(t, c)
	f := old%5 + 1
	c.Partition([]int{f})
	c.RunUntil(200, func() bool { return c.Now() >= c.ElectionDeadline(f)-5 })
	var rest []int
	for _, id := range five {
		if id != old {
			rest = append(rest, id)
		}
	}
	c.Partition([]int{old}, rest)
	committed := false
	c.RunUntil(12, func() bool {
		if id, _, ok := c.Leader(); ok && id != old && !committed {
			if p, err := c.Propose(id, Command{Kind: "put", Key: "x", Value: "2"}); err == nil {
				c.RunUntil(6, func() bool { d, _ := p.Result(); return d })
				d, err := p.Result()
				committed = d && err == nil
			}
		}
		return committed
	})
	return c.ReadNow(old, "x", ReadLease, 0), committed
}

func TestLeaseReadWithoutPreVoteCanBeStale(t *testing.T) {
	r, committed := leaseRace(t, false)
	if !committed || r.Err != "" || r.Value != "1" {
		t.Fatalf("expected a stale lease read after x=2 committed elsewhere: committed=%v read=%+v", committed, r)
	}
}

func TestLeaseReadWithPreVoteIsSafe(t *testing.T) {
	r, committed := leaseRace(t, true)
	if committed {
		t.Fatal("with PreVote no node may be elected while the old leader's lease runs")
	}
	if r.Err != "" || r.Value != "1" {
		t.Fatalf("lease read: %+v", r)
	}
}

func TestReadErrors(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	if _, err := c.Read(9, "x", ReadFollower); err == nil {
		t.Fatal("unknown node")
	}
	leader, _ := elect(t, c)
	f := leader%5 + 1
	if _, err := c.Read(f, "x", ReadLinearizable); err == nil {
		t.Fatal("follower served a linearizable read")
	}
	// Just elected: the no-op has not committed yet.
	if _, err := c.Read(leader, "x", ReadLease); !errors.Is(err, ErrNotReady) {
		t.Fatalf("%v", err)
	}
	if _, err := c.Read(leader, "x", "bogus"); err == nil {
		t.Fatal("bogus mode")
	}
	c.Crash(f)
	if _, err := c.Read(f, "x", ReadFollower); !errors.Is(err, ErrNodeDown) {
		t.Fatal(err)
	}
	if r := c.ReadNow(leader, "x", ReadLease, 50); r.Err != "" || r.Found {
		t.Fatalf("lease read of a missing key: %+v", r)
	}
}
