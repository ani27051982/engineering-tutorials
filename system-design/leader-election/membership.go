// Membership changes one node at a time, and leadership transfer
// (TimeoutNow) for planned maintenance and leader balancing.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"fmt"
	"sort"
)

// ErrConfigChangeInProgress: a membership change is already in the log and
// not yet committed. Changing one node at a time is what makes single-
// server changes safe: the old and new majorities always overlap, but two
// uncommitted changes in a row could produce two disjoint majorities.
var ErrConfigChangeInProgress = errors.New("election: a membership change is still uncommitted")

// TimeoutNow tells a caught-up follower to start an election at once
// (leadership transfer, Raft thesis 3.10). It skips PreVote: the leader
// asked for it.
type TimeoutNow struct{ Term, Leader int }

// AddServer adds node id to the cluster: it starts the node (empty log, no
// configuration, so it never campaigns on its own) and has the current
// leader append a configuration with it. The new node catches up through
// AppendEntries or a snapshot. Real systems first add it as a non-voting
// learner until it has caught up, so that a slow new node does not stall
// commits; this lesson adds it as a voter directly.
func (c *Cluster) AddServer(id int) (*Proposal, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if id <= 0 {
		return nil, fmt.Errorf("election: node IDs must be positive, got %d", id)
	}
	n, err := c.configLeader()
	if err != nil {
		return nil, err
	}
	if n.isMember(id) {
		return nil, fmt.Errorf("election: node %d is already a member", id)
	}
	if _, ok := c.nodes[id]; !ok {
		nn := c.newNode(id, nil)
		nn.lastHeard = c.now
		nn.resetElectionTimer(c.now)
		c.nodes[id] = nn
		c.ids = append(c.ids, id)
		sort.Ints(c.ids)
	}
	members := append(append([]int(nil), n.members...), id)
	sort.Ints(members)
	c.record(n.id, "config", n.term, fmt.Sprintf("add %d: %v", id, members))
	return c.appendLocal(n, Command{Kind: "config", Members: members}), nil
}

// RemoveServer has the leader append a configuration without node id. If
// id is the leader itself, it keeps leading until the change commits and
// then steps down. The removed node is not told; an operator stops it.
func (c *Cluster) RemoveServer(id int) (*Proposal, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, err := c.configLeader()
	if err != nil {
		return nil, err
	}
	if !n.isMember(id) {
		return nil, fmt.Errorf("election: node %d is not a member", id)
	}
	if len(n.members) == 1 {
		return nil, errors.New("election: cannot remove the last member")
	}
	var members []int
	for _, m := range n.members {
		if m != id {
			members = append(members, m)
		}
	}
	c.record(n.id, "config", n.term, fmt.Sprintf("remove %d: %v", id, members))
	return c.appendLocal(n, Command{Kind: "config", Members: members}), nil
}

// configLeader returns the current leader if it may start a membership
// change: it has committed an entry in its term (so it knows which
// configuration is committed) and no other change is pending.
func (c *Cluster) configLeader() (*raftNode, error) {
	var n *raftNode
	for _, id := range c.ids {
		if m := c.nodes[id]; m.up && m.role == Leader && (n == nil || m.term > n.term) {
			n = m
		}
	}
	switch {
	case n == nil:
		return nil, NotLeaderError{}
	case n.transferTo != 0:
		return nil, ErrTransferring
	case !n.committedInTerm():
		return nil, ErrNotReady
	case n.configIndex() > n.commitIndex:
		return nil, ErrConfigChangeInProgress
	}
	return n, nil
}

// TransferLeadership asks leader from to hand over to node to. The leader
// stops accepting writes, brings to's log up to date, then sends it
// TimeoutNow; to wins the next term because its log is as up to date as
// anyone's. If that has not happened within ElectionTimeoutMax ticks, the
// transfer is abandoned and from keeps leading.
func (c *Cluster) TransferLeadership(from, to int) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, err := c.leaderNode(from)
	if err != nil {
		return err
	}
	if from == to {
		return nil
	}
	if !n.isMember(to) {
		return fmt.Errorf("election: node %d is not a member", to)
	}
	n.transferTo, n.transferEnd, n.timeoutSent = to, c.now+n.cfg.ElectionTimeoutMax, false
	c.record(n.id, "transfer", n.term, fmt.Sprintf("to %d", to))
	if n.matchIndex[to] == n.log.lastIndex() {
		c.maybeSendTimeoutNow(n, to)
	} else {
		c.sendAppend(n, to)
	}
	return nil
}

func (c *Cluster) maybeSendTimeoutNow(n *raftNode, peer int) {
	if n.transferTo == peer && !n.timeoutSent && n.matchIndex[peer] == n.log.lastIndex() {
		n.timeoutSent = true
		// From here on another leader may be elected at any moment, however
		// late this message arrives and even if the transfer is abandoned.
		// The voters' promise that lease reads rest on is gone for this term.
		n.handedOver = true
		c.send(n.id, peer, TimeoutNow{Term: n.term, Leader: n.id})
	}
}

func (c *Cluster) handleTimeoutNow(n *raftNode, m TimeoutNow) {
	if m.Term != n.term || n.role == Leader || !n.isMember(n.id) {
		return
	}
	c.record(n.id, "timeout-now", n.term, fmt.Sprintf("from leader %d", m.Leader))
	c.startElection(n, true)
}
