// Unit tests for reads.go: which read paths can return stale data, and
// when.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"fmt"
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

// The moment at which PreVote alone is not enough:
// a follower has a majority of pre-votes, but the other voters hear from
// the old leader once more (which renews its lease) before the RequestVote
// reaches them.
func TestVotersThatHearTheLeaderIgnoreARequestVote(t *testing.T) {
	cfg := ReplicationConfig()
	cfg.CheckQuorum = false
	c, _ := NewCluster([]int{1, 2, 3}, cfg, NetConfig{MinDelay: 1, MaxDelay: 1}, 1)
	put(t, c, "x", "1")
	converge(t, c)
	old, term := elect(t, c)
	c.Partition([]int{old})
	var cand int
	if !c.RunUntil(100, func() bool {
		for _, s := range c.Statuses() {
			if s.Role == "candidate" {
				cand = s.ID
			}
		}
		return cand != 0
	}) {
		t.Fatal("no candidate")
	}
	voter := 6 - old - cand
	c.mu.Lock()
	// The old leader's heartbeat arrives first and is acknowledged.
	hb := AppendEntries{Term: term, Leader: old, PrevLogIndex: 2, PrevLogTerm: term, LeaderCommit: 2, SentAt: c.now}
	c.handle(c.nodes[voter], old, hb)
	last := c.nodes[cand].log
	c.handle(c.nodes[voter], cand, RequestVote{Term: term + 1, Candidate: cand, LastLogIndex: last.lastIndex(), LastLogTerm: last.lastTerm()})
	voted, now := c.nodes[voter].votedFor, c.nodes[voter].term
	c.mu.Unlock()
	if now != term || voted != old {
		t.Fatalf("the voter renewed node %d's lease and then voted for %d in term %d", old, voted, now)
	}
	// A leader that asked to be replaced is no reason to refuse.
	c.mu.Lock()
	c.handle(c.nodes[voter], cand, RequestVote{Term: term + 1, Candidate: cand, LastLogIndex: last.lastIndex(), LastLogTerm: last.lastTerm(), Transfer: true})
	voted = c.nodes[voter].votedFor
	c.mu.Unlock()
	if voted != cand {
		t.Fatalf("a transfer was refused: voted for %d", voted)
	}
}

// The leader keeps dropping off for about one election timeout and coming
// back for a moment. No lease read may return less than what was already
// acknowledged. Without the rule above this fails now and then.
func TestLeaseReadsWithAFlappingLeaderAreNeverStale(t *testing.T) {
	for seed := uint64(1); seed <= 60; seed++ {
		cfg := ReplicationConfig()
		cfg.CheckQuorum = false // the old leader keeps answering as long as its lease lets it
		c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, seed)
		rng := newTestRand(seed)
		written, acked := 0, 0
		var open []*Proposal
		run := func(ticks int) {
			for ; ticks > 0; ticks-- {
				c.Tick()
				keep := open[:0]
				for _, p := range open {
					if done, err := p.Result(); !done {
						keep = append(keep, p)
					} else if err == nil {
						acked = max(acked, p.Index)
					}
				}
				open = keep
				for id := range c.Leaders() {
					if r, err := c.Read(id, "x", ReadLease); err == nil {
						if res, _ := r.Result(); res.AppliedIndex < acked {
							t.Fatalf("seed %d tick %d: node %d answered from index %d, %d was acknowledged", seed, c.Now(), id, res.AppliedIndex, acked)
						}
					}
				}
				if id, _, ok := c.Leader(); ok {
					written++
					if p, err := c.Propose(id, Command{Kind: "put", Key: "x", Value: fmt.Sprint(written)}); err == nil {
						open = append(open, p)
					}
				}
			}
		}
		for round := 0; round < 12; round++ {
			run(30 + rng.IntN(20))
			if l, _, ok := c.Leader(); ok {
				c.Partition([]int{l})
				run(13 + rng.IntN(7))
				c.Heal()
				run(1 + rng.IntN(4))
				c.Partition([]int{l})
				run(20)
				c.Heal()
			}
		}
	}
}

// A TimeoutNow that arrives after the transfer was given up still starts an
// election that voters answer at once. The leader that sent it can no longer
// count on their promise, so it serves no lease reads.
func TestNoLeaseReadsAfterAskingAnotherNodeToTakeOver(t *testing.T) {
	cfg := ReplicationConfig()
	c, _ := NewCluster([]int{1, 2, 3}, cfg, NetConfig{MinDelay: 1, MaxDelay: 1}, 1)
	put(t, c, "x", "1")
	converge(t, c)
	old, term := elect(t, c)
	to := old%3 + 1
	if err := c.TransferLeadership(old, to); err != nil {
		t.Fatal(err)
	}
	c.mu.Lock()
	for i := range c.net.inflight { // the network holds this one message back
		if _, ok := c.net.inflight[i].Payload.(TimeoutNow); ok {
			c.net.inflight[i].DeliverAt = c.now + 2*cfg.ElectionTimeoutMax
		}
	}
	c.mu.Unlock()
	stale := false
	c.RunUntil(3*cfg.ElectionTimeoutMax, func() bool {
		if id, now, ok := c.Leader(); ok && now > term && c.Ready(id) {
			if p, err := c.Propose(id, Command{Kind: "put", Key: "x", Value: "2"}); err == nil {
				// The old leader is cut off just before it would hear of this.
				c.Partition([]int{old})
				c.Await(p, 20)
			}
			return true
		}
		if s := c.Status(old); s.Role == "leader" && c.Now() > 0 {
			if _, err := c.Read(old, "x", ReadLease); err == nil {
				stale = true
			}
		}
		return false
	})
	if stale {
		t.Fatal("lease read answered after a TimeoutNow went out")
	}
	if id, now, _ := c.Leader(); id != to || now <= term {
		t.Fatalf("the late TimeoutNow should still elect node %d: leader %d, term %d", to, id, now)
	}
	if _, err := c.Read(to, "x", ReadLease); err != nil {
		t.Fatalf("the new leader serves lease reads: %v", err)
	}
}
