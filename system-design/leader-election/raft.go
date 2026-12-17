// Tick-driven simulation of Raft leader election with randomized timeouts, vote
// requests, heartbeats, term tracking and network partitions.
//
// Author: Animesh Kumar Dubey

package election

import (
	"fmt"
	"math/rand/v2"
	"sort"
	"sync"
)

// Role is a Raft node's role.
type Role int

const (
	// Follower: answers leaders and candidates, starts an election if it
	// hears nothing for an election timeout.
	Follower Role = iota
	// Candidate: has voted for itself in a new term and asked for votes.
	Candidate
	// Leader: won a majority of votes in its term; sends heartbeats.
	Leader
)

// String implements fmt.Stringer.
func (r Role) String() string { return [...]string{"follower", "candidate", "leader"}[r] }

// RaftConfig holds the timing of a Raft cluster, in ticks. With one tick
// read as 10 ms, the defaults are the Raft paper's 150-300 ms election
// timeout and a 50 ms heartbeat.
type RaftConfig struct {
	// ElectionTimeoutMin and ElectionTimeoutMax bound the randomized
	// election timeout: each time a node resets its timer it draws a new
	// value in [Min, Max). Randomness is what breaks split votes: the node
	// whose timer fires first usually collects every vote before anyone
	// else becomes a candidate.
	ElectionTimeoutMin int `json:"election_timeout_min"`
	ElectionTimeoutMax int `json:"election_timeout_max"`
	// HeartbeatInterval is how often a leader sends AppendEntries. It must
	// be well below ElectionTimeoutMin or followers time out on a healthy
	// leader.
	HeartbeatInterval int `json:"heartbeat_interval"`
	// CheckQuorum makes a leader step down when it has not heard from a
	// majority within ElectionTimeoutMin (an extension used by etcd). Off,
	// a leader cut off in a minority keeps believing it leads.
	CheckQuorum bool `json:"check_quorum"`
}

// DefaultRaftConfig returns 15-30 tick election timeouts, a 5 tick
// heartbeat and CheckQuorum on.
func DefaultRaftConfig() RaftConfig {
	return RaftConfig{ElectionTimeoutMin: 15, ElectionTimeoutMax: 30, HeartbeatInterval: 5, CheckQuorum: true}
}

// RequestVote is sent by a candidate to ask for a vote in Term.
//
// Full Raft also sends the index and term of the candidate's last log
// entry, and a voter refuses a candidate whose log is behind its own. This
// lesson replicates no log, so every candidate is equally up to date and
// that check is left out; the election rules are otherwise the paper's.
type RequestVote struct{ Term, Candidate int }

// RequestVoteReply answers a RequestVote.
type RequestVoteReply struct {
	Term    int
	Granted bool
	Voter   int
}

// AppendEntries is the leader's heartbeat (this lesson replicates no log,
// so the entries are always empty).
type AppendEntries struct{ Term, Leader int }

// AppendEntriesReply answers a heartbeat; Success is false when the
// sender's term is stale.
type AppendEntriesReply struct {
	Term    int
	Success bool
	From    int
}

// Event is one notable step in a cluster's history.
type Event struct {
	Tick   int    `json:"tick"`
	Node   int    `json:"node"`
	Kind   string `json:"kind"`
	Term   int    `json:"term"`
	Detail string `json:"detail,omitempty"`
}

// raftNode is one participant. Its fields are touched only by the Cluster
// that owns it, under the Cluster's lock.
type raftNode struct {
	id    int
	peers []int
	cfg   RaftConfig
	rng   *rand.Rand
	up    bool

	// Persistent state: Raft writes these to disk before answering any
	// message, so they survive a crash. Forgetting votedFor across a
	// restart would let a node vote twice in one term.
	term     int
	votedFor int // 0 = nobody this term

	// Volatile state.
	role             Role
	leader           int // who this node believes leads (0 = unknown)
	votes            map[int]bool
	electionDeadline int
	nextHeartbeat    int
	leaderSince      int
	lastAck          map[int]int // leader only: last tick each peer acked
}

func (n *raftNode) majority() int { return (len(n.peers)+1)/2 + 1 }

func (n *raftNode) resetElectionTimer(now int) {
	n.electionDeadline = now + n.cfg.ElectionTimeoutMin + n.rng.IntN(n.cfg.ElectionTimeoutMax-n.cfg.ElectionTimeoutMin)
}

// Cluster is a set of Raft nodes on a simulated network, advanced one tick
// at a time. It records every election, vote and change of leader.
//
// Safety property checked by the tests: in every term at most one node
// becomes leader (Election Safety, Raft paper section 5.2). It holds
// because a node votes at most once per term and a leader needs a
// majority, and any two majorities share a node.
//
// Cluster is safe for concurrent use: HTTP status handlers may read it
// while another goroutine ticks it.
type Cluster struct {
	mu      sync.Mutex
	now     int
	cfg     RaftConfig
	ids     []int
	nodes   map[int]*raftNode
	net     *Network
	events  []Event
	leaders map[int][]int // term -> nodes that became leader in it
}

// NewCluster creates nodes with the given IDs (positive, distinct), a
// network, and one random source per node, all derived from seed.
func NewCluster(ids []int, cfg RaftConfig, netCfg NetConfig, seed uint64) (*Cluster, error) {
	if cfg.ElectionTimeoutMin < 1 || cfg.ElectionTimeoutMax <= cfg.ElectionTimeoutMin || cfg.HeartbeatInterval < 1 {
		return nil, fmt.Errorf("election: need 1 <= ElectionTimeoutMin < ElectionTimeoutMax and HeartbeatInterval >= 1, got %+v", cfg)
	}
	if cfg.HeartbeatInterval >= cfg.ElectionTimeoutMin {
		return nil, fmt.Errorf("election: HeartbeatInterval %d must be below ElectionTimeoutMin %d", cfg.HeartbeatInterval, cfg.ElectionTimeoutMin)
	}
	sorted := append([]int(nil), ids...)
	sort.Ints(sorted)
	for i, id := range sorted {
		if id <= 0 || (i > 0 && sorted[i-1] == id) {
			return nil, fmt.Errorf("election: node IDs must be positive and distinct, got %v", ids)
		}
	}
	if len(sorted) == 0 {
		return nil, fmt.Errorf("election: a cluster needs at least one node")
	}
	c := &Cluster{cfg: cfg, ids: sorted, nodes: map[int]*raftNode{}, leaders: map[int][]int{},
		net: NewNetwork(netCfg, rand.New(rand.NewPCG(seed, 0)))}
	for _, id := range sorted {
		var peers []int
		for _, p := range sorted {
			if p != id {
				peers = append(peers, p)
			}
		}
		// Each node has its own stream so one node's draws never shift
		// another's: removing a node from a test does not reshuffle the rest.
		n := &raftNode{id: id, peers: peers, cfg: cfg, up: true, rng: rand.New(rand.NewPCG(seed, uint64(id)))}
		n.resetElectionTimer(0)
		c.nodes[id] = n
	}
	return c, nil
}

// IDs returns the node IDs in order.
func (c *Cluster) IDs() []int { return append([]int(nil), c.ids...) }

// Now returns the current tick.
func (c *Cluster) Now() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

func (c *Cluster) record(node int, kind string, term int, detail string) {
	c.events = append(c.events, Event{c.now, node, kind, term, detail})
}

// Tick advances simulated time by one tick: messages due now are
// delivered (in a fixed order), then each node's timers run in ID order.
func (c *Cluster) Tick() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.now++
	for _, e := range c.net.Deliver(c.now) {
		if n := c.nodes[e.To]; n.up {
			c.handle(n, e.From, e.Payload)
		}
	}
	for _, id := range c.ids {
		if n := c.nodes[id]; n.up {
			c.timers(n)
		}
	}
}

// Run advances ticks times.
func (c *Cluster) Run(ticks int) {
	for i := 0; i < ticks; i++ {
		c.Tick()
	}
}

// RunUntil ticks until cond returns true or maxTicks have passed, and
// reports whether cond became true. cond may call any Cluster method.
func (c *Cluster) RunUntil(maxTicks int, cond func() bool) bool {
	for i := 0; i < maxTicks; i++ {
		c.Tick()
		if cond() {
			return true
		}
	}
	return false
}

func (c *Cluster) send(from, to int, payload any) { c.net.Send(from, to, payload, c.now) }

func (c *Cluster) timers(n *raftNode) {
	if n.role == Leader {
		if n.cfg.CheckQuorum && c.now-n.leaderSince >= n.cfg.ElectionTimeoutMin {
			heard := 1 // itself
			for _, p := range n.peers {
				if t, ok := n.lastAck[p]; ok && c.now-t < n.cfg.ElectionTimeoutMin {
					heard++
				}
			}
			if heard < n.majority() {
				n.role, n.leader = Follower, 0
				n.resetElectionTimer(c.now)
				c.record(n.id, "step-down", n.term, fmt.Sprintf("lost quorum: heard from %d of %d", heard, len(n.peers)+1))
				return
			}
		}
		if c.now >= n.nextHeartbeat {
			c.heartbeat(n)
		}
		return
	}
	if c.now >= n.electionDeadline {
		c.startElection(n)
	}
}

func (c *Cluster) startElection(n *raftNode) {
	n.term++
	n.role = Candidate
	n.votedFor = n.id
	n.leader = 0
	n.votes = map[int]bool{n.id: true}
	n.resetElectionTimer(c.now)
	c.record(n.id, "candidate", n.term, "election timeout")
	if len(n.votes) >= n.majority() { // a one-node cluster
		c.becomeLeader(n)
		return
	}
	for _, p := range n.peers {
		c.send(n.id, p, RequestVote{Term: n.term, Candidate: n.id})
	}
}

func (c *Cluster) becomeLeader(n *raftNode) {
	n.role = Leader
	n.leader = n.id
	n.leaderSince = c.now
	n.lastAck = map[int]int{}
	c.leaders[n.term] = append(c.leaders[n.term], n.id)
	c.record(n.id, "leader", n.term, fmt.Sprintf("%d votes", len(n.votes)))
	c.heartbeat(n) // announce at once, before anyone else times out
}

func (c *Cluster) heartbeat(n *raftNode) {
	for _, p := range n.peers {
		c.send(n.id, p, AppendEntries{Term: n.term, Leader: n.id})
	}
	n.nextHeartbeat = c.now + n.cfg.HeartbeatInterval
}

// observeTerm applies Raft's first rule: any message carrying a higher
// term makes the receiver adopt it and become a follower. This is what
// ends a stale leader's reign the moment it hears from the new world.
func (c *Cluster) observeTerm(n *raftNode, term int) {
	if term <= n.term {
		return
	}
	if n.role != Follower {
		c.record(n.id, "step-down", term, fmt.Sprintf("saw term %d > %d", term, n.term))
	}
	if n.role == Leader {
		// A leader never looks at its election deadline, so the one it
		// holds is long past. Without a fresh timer a deposed leader
		// would start an election in the very tick it stepped down and
		// fight the node that just deposed it.
		n.resetElectionTimer(c.now)
	}
	n.term = term
	n.votedFor = 0
	n.role = Follower
	n.leader = 0
}

func (c *Cluster) handle(n *raftNode, from int, payload any) {
	switch m := payload.(type) {
	case RequestVote:
		c.observeTerm(n, m.Term)
		grant := m.Term == n.term && (n.votedFor == 0 || n.votedFor == m.Candidate)
		if grant {
			n.votedFor = m.Candidate
			// Granting a vote resets the timer, so a follower that just
			// voted does not immediately compete with its candidate.
			n.resetElectionTimer(c.now)
			c.record(n.id, "vote", n.term, fmt.Sprintf("for %d", m.Candidate))
		}
		c.send(n.id, from, RequestVoteReply{Term: n.term, Granted: grant, Voter: n.id})
	case RequestVoteReply:
		c.observeTerm(n, m.Term)
		if n.role == Candidate && m.Term == n.term && m.Granted {
			n.votes[m.Voter] = true
			if len(n.votes) >= n.majority() {
				c.becomeLeader(n)
			}
		}
	case AppendEntries:
		c.observeTerm(n, m.Term)
		if m.Term < n.term {
			// Tell the stale leader about the newer term so it steps down.
			c.send(n.id, from, AppendEntriesReply{Term: n.term, Success: false, From: n.id})
			return
		}
		if n.role == Leader {
			// Two leaders in one term would break Election Safety; it
			// cannot happen with one vote per term. Recorded, not hidden.
			c.record(n.id, "safety-violation", n.term, fmt.Sprintf("heartbeat from %d in my term", m.Leader))
			return
		}
		if n.role == Candidate {
			c.record(n.id, "step-down", n.term, fmt.Sprintf("leader %d won the term", m.Leader))
		}
		n.role = Follower
		n.leader = m.Leader
		n.resetElectionTimer(c.now)
		c.send(n.id, from, AppendEntriesReply{Term: n.term, Success: true, From: n.id})
	case AppendEntriesReply:
		c.observeTerm(n, m.Term)
		if n.role == Leader && m.Term == n.term && m.Success {
			n.lastAck[m.From] = c.now
		}
	}
}

// Partition splits the network (see Network.Partition).
func (c *Cluster) Partition(groups ...[]int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.net.Partition(groups...)
	c.record(0, "partition", 0, fmt.Sprint(groups))
}

// Heal removes every partition.
func (c *Cluster) Heal() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.net.Heal()
	c.record(0, "heal", 0, "")
}

// SetDropPermille changes the network's random loss rate.
func (c *Cluster) SetDropPermille(p int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.net.SetDropPermille(p)
}

// Crash stops a node: it neither ticks nor receives messages.
func (c *Cluster) Crash(id int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if n, ok := c.nodes[id]; ok && n.up {
		n.up = false
		c.record(id, "crash", n.term, "")
	}
}

// Restart brings a crashed node back. Its persistent state (term and
// vote) survives; its volatile state starts over as a follower.
func (c *Cluster) Restart(id int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	if !ok || n.up {
		return
	}
	n.up = true
	n.role, n.leader, n.votes, n.lastAck = Follower, 0, nil, nil
	n.resetElectionTimer(c.now)
	c.record(id, "restart", n.term, "")
}

// NodeStatus is one node's view of the cluster.
type NodeStatus struct {
	ID       int    `json:"id"`
	Up       bool   `json:"up"`
	Role     string `json:"role"`
	Term     int    `json:"term"`
	VotedFor int    `json:"voted_for"`
	Leader   int    `json:"leader"`
	Tick     int    `json:"tick"`
}

// Status returns the view of node id (zero value if unknown).
func (c *Cluster) Status(id int) NodeStatus {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	if !ok {
		return NodeStatus{}
	}
	return NodeStatus{ID: id, Up: n.up, Role: n.role.String(), Term: n.term, VotedFor: n.votedFor, Leader: n.leader, Tick: c.now}
}

// Statuses returns every node's view, in ID order.
func (c *Cluster) Statuses() []NodeStatus {
	out := make([]NodeStatus, 0, len(c.ids))
	for _, id := range c.ids {
		out = append(out, c.Status(id))
	}
	return out
}

// Leader returns the live node in the leader role with the highest term.
// During a partition a stale leader may also still be in the leader role
// at a lower term (see Leaders).
func (c *Cluster) Leader() (id, term int, ok bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	for _, nid := range c.ids {
		n := c.nodes[nid]
		if n.up && n.role == Leader && (!ok || n.term > term) {
			id, term, ok = nid, n.term, true
		}
	}
	return id, term, ok
}

// Leaders returns every live node that currently believes it leads,
// mapped to its term.
func (c *Cluster) Leaders() map[int]int {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := map[int]int{}
	for _, nid := range c.ids {
		if n := c.nodes[nid]; n.up && n.role == Leader {
			out[nid] = n.term
		}
	}
	return out
}

// LeadersByTerm returns, for each term in which someone won, the nodes
// that became leader in it. Election Safety means every list has one entry.
func (c *Cluster) LeadersByTerm() map[int][]int {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := map[int][]int{}
	for t, ls := range c.leaders {
		out[t] = append([]int(nil), ls...)
	}
	return out
}

// Events returns a copy of the recorded history.
func (c *Cluster) Events() []Event {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]Event(nil), c.events...)
}

// NetStats returns the network's message counters.
func (c *Cluster) NetStats() NetStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.net.Stats()
}
