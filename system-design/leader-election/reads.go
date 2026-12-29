// Four ways to read from a Raft cluster, from safest to cheapest:
// ReadIndex, leader lease, trusting the leader role, and any follower.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"sort"
)

// ReadMode picks how a read is served.
type ReadMode string

const (
	// ReadLinearizable is Raft's ReadIndex (Raft thesis 6.4): the leader
	// notes its commit index, confirms with one heartbeat round that a
	// majority still follows it, waits until it has applied up to that
	// index, then answers. Always linearizable; costs one round trip.
	ReadLinearizable ReadMode = "linearizable"
	// ReadLease answers at once if the leader holds a lease: a majority
	// acknowledged a heartbeat it sent less than ElectionTimeoutMin-1 ticks
	// ago. Safe only if no new leader can be elected within that window.
	// PreVote guarantees that (a voter that has heard from a leader recently
	// refuses the pre-vote and ignores the vote request), as long as clock
	// drift is bounded. Without PreVote it can return a stale value (see the
	// tests). A leader that has asked another node to take over
	// (TransferLeadership) serves no more lease reads in that term.
	ReadLease ReadMode = "lease"
	// ReadLeaderLocal answers from any node that believes it leads,
	// without any check. A deposed leader in a minority (CheckQuorum off)
	// serves stale data this way.
	ReadLeaderLocal ReadMode = "leader-local"
	// ReadFollower answers from the node's own state machine: cheap,
	// scales with replicas, and eventually consistent (it can lag behind
	// the leader by any amount while partitioned).
	ReadFollower ReadMode = "follower"
)

// ErrLeaseExpired: a lease read reached a leader whose lease has run out
// (it has not heard from a majority recently); the client should fall
// back to a linearizable read.
var ErrLeaseExpired = errors.New("election: leader lease expired")

// Read is one read request. Lease, leader-local and follower reads finish
// at once; a linearizable read finishes after a heartbeat round.
type Read struct {
	c      *Cluster
	node   int
	key    string
	mode   ReadMode
	index  int
	at     int
	done   bool
	result ReadResult
}

// ReadResult is what a finished read returned.
type ReadResult struct {
	Node         int      `json:"node"`
	Key          string   `json:"key"`
	Mode         ReadMode `json:"mode"`
	Value        string   `json:"value"`
	Found        bool     `json:"found"`
	AppliedIndex int      `json:"applied_index"`
	Tick         int      `json:"tick"`
	Err          string   `json:"error,omitempty"`
	err          error
}

// Error returns the read's error (nil if it succeeded).
func (r ReadResult) Error() error { return r.err }

// Result returns the read's result and whether it has finished.
func (r *Read) Result() (ReadResult, bool) {
	r.c.mu.Lock()
	defer r.c.mu.Unlock()
	return r.result, r.done
}

func (c *Cluster) finishRead(r *Read, err error) {
	if r.done {
		return
	}
	r.done = true
	r.result = ReadResult{Node: r.node, Key: r.key, Mode: r.mode, Tick: c.now, err: err}
	if err != nil {
		r.result.Err = err.Error()
		return
	}
	n := c.nodes[r.node]
	r.result.Value, r.result.Found = n.kv.Get(r.key)
	r.result.AppliedIndex = n.lastApplied
}

// Read starts a read of key on node id. An error means it was refused at
// once (not the leader, lease expired, node down); otherwise the Read
// finishes now or, for ReadLinearizable, after a heartbeat round.
func (c *Cluster) Read(id int, key string, mode ReadMode) (*Read, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	r := &Read{c: c, node: id, key: key, mode: mode, at: c.now}
	n, ok := c.nodes[id]
	switch {
	case !ok:
		return nil, errors.New("election: no such node")
	case !n.up:
		return nil, ErrNodeDown
	case mode == ReadFollower:
		c.finishRead(r, nil)
		return r, nil
	case n.role != Leader:
		return nil, NotLeaderError{Leader: n.leader}
	case mode == ReadLeaderLocal:
		c.finishRead(r, nil)
		return r, nil
	case !n.committedInTerm():
		return nil, ErrNotReady
	case mode == ReadLease:
		if n.transferTo != 0 || n.handedOver || c.now >= c.leaseEnd(n) {
			return nil, ErrLeaseExpired
		}
		c.finishRead(r, nil)
		return r, nil
	case mode == ReadLinearizable:
		r.index = n.commitIndex
		n.reads = append(n.reads, r)
		n.readWanted = true
		c.serveReads(n) // a one-node cluster needs no round trip
		return r, nil
	}
	return nil, errors.New("election: unknown read mode " + string(mode))
}

// leaseEnd is the tick until which the leader may serve lease reads: the
// time it sent the newest heartbeat a majority has acknowledged, plus
// ElectionTimeoutMin, minus one tick of margin for clock drift. With
// PreVote no voter that acknowledged it grants a pre-vote or a vote before
// that heartbeat's arrival plus ElectionTimeoutMin, so no other leader
// exists before (unless this leader asked for one, see handedOver).
func (c *Cluster) leaseEnd(n *raftNode) int {
	var sent []int
	if n.isMember(n.id) {
		sent = append(sent, c.now)
	}
	for _, p := range n.peers() {
		sent = append(sent, n.ackSent[p])
	}
	maj := n.majority()
	if len(sent) < maj {
		return 0
	}
	sort.Sort(sort.Reverse(sort.IntSlice(sent)))
	if sent[maj-1] == 0 {
		return 0
	}
	return sent[maj-1] + n.cfg.ElectionTimeoutMin - 1
}

// serveReads finishes the linearizable reads whose heartbeat round a
// majority has acknowledged and whose index has been applied.
func (c *Cluster) serveReads(n *raftNode) {
	if len(n.reads) == 0 {
		return
	}
	keep := n.reads[:0]
	for _, r := range n.reads {
		acks := 0
		if n.isMember(n.id) {
			acks = 1
		}
		for _, p := range n.peers() {
			if n.ackSent[p] > r.at {
				acks++
			}
		}
		if acks >= n.majority() && n.lastApplied >= r.index {
			c.finishRead(r, nil)
			continue
		}
		keep = append(keep, r)
	}
	n.reads = keep
}

// ReadNow runs a read to completion in the simulation, ticking at most
// maxTicks (also while a new leader has not committed its first entry),
// and returns its result.
func (c *Cluster) ReadNow(id int, key string, mode ReadMode, maxTicks int) ReadResult {
	r, err := c.Read(id, key, mode)
	for i := 0; errors.Is(err, ErrNotReady) && i < maxTicks; i++ {
		c.Tick() // a new leader commits its no-op within a round trip
		r, err = c.Read(id, key, mode)
	}
	if err != nil {
		return ReadResult{Node: id, Key: key, Mode: mode, Tick: c.Now(), Err: err.Error(), err: err}
	}
	if res, done := r.Result(); done {
		return res
	}
	c.RunUntil(maxTicks, func() bool { _, d := r.Result(); return d })
	res, done := r.Result()
	if !done {
		e := errors.New("election: read timed out")
		return ReadResult{Node: id, Key: key, Mode: mode, Tick: c.Now(), Err: e.Error(), err: e}
	}
	return res
}

// ElectionDeadline returns the tick at which node id's election timer
// fires next. Experiments use it to line up a partition with a timeout.
func (c *Cluster) ElectionDeadline(id int) int {
	c.mu.Lock()
	defer c.mu.Unlock()
	if n, ok := c.nodes[id]; ok {
		return n.electionDeadline
	}
	return 0
}
