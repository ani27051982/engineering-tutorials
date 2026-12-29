// Unit tests for PreVote (raft.go), membership.go and leadership
// transfer.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"fmt"
	"testing"
)

// rejoin isolates one follower for 300 ticks, heals, and returns the
// leader and term before and after, and the follower's term while away.
func rejoin(t *testing.T, preVote bool) (before, after [2]int, isolatedTerm int) {
	t.Helper()
	cfg := ReplicationConfig()
	cfg.PreVote = preVote
	c, _ := NewCluster(five, cfg, NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	put(t, c, "x", "1")
	l, term := elect(t, c)
	before = [2]int{l, term}
	f := l%5 + 1
	c.Partition([]int{f})
	c.Run(300)
	isolatedTerm = c.Status(f).Term
	c.Heal()
	c.Run(200)
	l2, term2, _ := c.Leader()
	after = [2]int{l2, term2}
	assertElectionSafety(t, c)
	return before, after, isolatedTerm
}

func TestPreVoteRejoiningNodeDoesNotDisrupt(t *testing.T) {
	before, after, isolated := rejoin(t, true)
	if before != after {
		t.Fatalf("leader/term changed from %v to %v", before, after)
	}
	if isolated != before[1] {
		t.Fatalf("the isolated node raised its term to %d (leader's is %d)", isolated, before[1])
	}
}

func TestWithoutPreVoteRejoiningNodeForcesAnElection(t *testing.T) {
	before, after, isolated := rejoin(t, false)
	if isolated <= before[1]+3 {
		t.Fatalf("isolated node's term %d should have run ahead of %d", isolated, before[1])
	}
	if after[1] <= isolated-1 {
		t.Fatalf("rejoin should have forced a new term above %d, got %v", isolated, after)
	}
}

func TestPreVoteStillElectsAfterLeaderCrash(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 5)
	put(t, c, "x", "1")
	l, term := elect(t, c)
	c.Crash(l)
	l2, term2 := elect(t, c)
	if l2 == l || term2 != term+1 {
		t.Fatalf("%d/%d -> %d/%d: PreVote should cost no extra term", l, term, l2, term2)
	}
}

func TestMembershipGrowAndShrinkOneAtATime(t *testing.T) {
	c := newReplCluster(t, []int{1, 2, 3}, true, 0, 1)
	put(t, c, "a", "1")
	for _, id := range []int{4, 5} {
		p, err := c.AddServer(id)
		if err != nil {
			t.Fatal(err)
		}
		if _, err := c.AddServer(id + 10); !errors.Is(err, ErrConfigChangeInProgress) {
			t.Fatalf("second change while one is pending: %v", err)
		}
		if done, err := c.Await(p, 200); !done || err != nil {
			t.Fatalf("add %d: %v", id, err)
		}
		put(t, c, fmt.Sprint("after-", id), "ok")
	}
	converge(t, c)
	for _, id := range five {
		if got := c.Members(id); len(got) != 5 {
			t.Fatalf("node %d members %v", id, got)
		}
	}
	assertSameStateEverywhere(t, c)

	// Remove the leader itself: it steps down once the change commits.
	leader, _ := elect(t, c)
	p, err := c.RemoveServer(leader)
	if err != nil {
		t.Fatal(err)
	}
	c.Await(p, 200)
	c.Crash(leader) // the operator stops the removed node
	l2, _ := elect(t, c)
	if l2 == leader {
		t.Fatal("removed node leads")
	}
	put(t, c, "after-remove", "ok")
	if got := c.Members(l2); len(got) != 4 {
		t.Fatalf("members %v", got)
	}
	stepped := false
	for _, e := range c.Events() {
		stepped = stepped || (e.Node == leader && e.Detail == "removed from the configuration")
	}
	if !stepped {
		t.Fatal("removed leader did not step down")
	}
	assertElectionSafety(t, c)
}

func TestMembershipErrors(t *testing.T) {
	c := newReplCluster(t, []int{1, 2, 3}, true, 0, 1)
	if _, err := c.AddServer(4); err == nil {
		t.Fatal("no leader yet")
	}
	put(t, c, "a", "1")
	if _, err := c.AddServer(2); err == nil {
		t.Fatal("already a member")
	}
	if _, err := c.AddServer(0); err == nil {
		t.Fatal("bad id")
	}
	if _, err := c.RemoveServer(9); err == nil {
		t.Fatal("not a member")
	}
	one, _ := NewCluster([]int{1}, ReplicationConfig(), NetConfig{}, 1)
	elect(t, one)
	if _, err := one.RemoveServer(1); err == nil {
		t.Fatal("removed the last member")
	}
}

// A node removed before it heard about it keeps timing out. With PreVote
// it cannot disrupt the remaining cluster.
func TestRemovedNodeCannotDisruptWithPreVote(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 2)
	put(t, c, "a", "1")
	leader, _ := elect(t, c)
	victim := leader%5 + 1
	c.Partition([]int{victim})
	p, err := c.RemoveServer(victim)
	if err != nil {
		t.Fatal(err)
	}
	c.Await(p, 200)
	_, term := elect(t, c)
	c.Heal()
	c.Run(500)
	l2, term2, _ := c.Leader()
	if l2 != leader || term2 != term {
		t.Fatalf("leader %d/%d became %d/%d", leader, term, l2, term2)
	}
}

func TestTransferLeadership(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "a", "1")
	leader, term := elect(t, c)
	to := leader%5 + 1
	if err := c.TransferLeadership(leader, to); err != nil {
		t.Fatal(err)
	}
	if _, err := c.Propose(leader, Command{Kind: "put", Key: "b"}); !errors.Is(err, ErrTransferring) {
		t.Fatalf("writes during a transfer: %v", err)
	}
	if _, err := c.Read(leader, "a", ReadLease); !errors.Is(err, ErrLeaseExpired) {
		t.Fatalf("lease reads during a transfer: %v", err)
	}
	c.Run(30)
	if l, t2, _ := c.Leader(); l != to || t2 != term+1 {
		t.Fatalf("leader %d term %d, want %d term %d", l, t2, to, term+1)
	}
	if err := c.TransferLeadership(leader, to); err == nil {
		t.Fatal("non-leader transferred")
	}
	if err := c.TransferLeadership(to, 42); err == nil {
		t.Fatal("transfer to a non-member")
	}
	if err := c.TransferLeadership(to, to); err != nil {
		t.Fatal(err)
	}
}

// The chosen node lacks the newest entry when the transfer starts, so the
// leader must wait for its answer before it sends TimeoutNow.
func TestTransferWaitsForTheTargetToCatchUp(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "a", "1")
	leader, term := elect(t, c)
	to := leader%5 + 1
	p, err := c.Propose(leader, Command{Kind: "put", Key: "a", Value: "2"})
	if err != nil {
		t.Fatal(err)
	}
	if err := c.TransferLeadership(leader, to); err != nil {
		t.Fatal(err)
	}
	c.Run(40)
	if l, t2, _ := c.Leader(); l != to || t2 != term+1 {
		t.Fatalf("leader %d term %d, want %d term %d", l, t2, to, term+1)
	}
	if done, err := p.Result(); !done || err != nil || c.StateMachine(to)["a"] != "2" {
		t.Fatalf("the write before the transfer: %v %v, a=%q on the new leader", done, err, c.StateMachine(to)["a"])
	}
}

func TestTransferToADeadNodeIsAbandoned(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "a", "1")
	leader, term := elect(t, c)
	to := leader%5 + 1
	c.Crash(to)
	_ = c.TransferLeadership(leader, to)
	c.Run(100)
	if l, t2, _ := c.Leader(); l != leader || t2 != term {
		t.Fatalf("leader changed to %d/%d", l, t2)
	}
	if _, err := c.Propose(leader, Command{Kind: "put", Key: "b"}); err != nil {
		t.Fatalf("writes after the transfer was abandoned: %v", err)
	}
}

// A leader that crashes before its own removal has spread is the only node
// with an up-to-date log, so no other node can win. It must campaign although
// the configuration in its log no longer has it, or the cluster never elects
// again.
func TestNodeWithItsOwnUncommittedRemovalStillCampaigns(t *testing.T) {
	c := newReplCluster(t, []int{1, 2}, true, 0, 1)
	put(t, c, "a", "1")
	converge(t, c)
	leader, _ := elect(t, c)
	other := 3 - leader
	if _, err := c.RemoveServer(leader); err != nil {
		t.Fatal(err)
	}
	c.Crash(leader)
	c.Restart(leader)
	if !c.RunUntil(2000, func() bool { id, _, _ := c.Leader(); return id == other && c.Ready(id) }) {
		t.Fatalf("no leader: %+v", c.Statuses())
	}
	put(t, c, "b", "2")
	if m := c.Members(other); len(m) != 1 || m[0] != other {
		t.Fatalf("members %v", m)
	}
	assertElectionSafety(t, c)
}
