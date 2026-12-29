// Tick-driven simulation of Raft: leader election with randomized timeouts,
// PreVote, vote requests, heartbeats, term tracking and network partitions.
// Log replication, reads, snapshots and membership changes build on this
// core in raftlog.go, reads.go, snapshot.go and membership.go.
//
// Author: Animesh Kumar Dubey

package election

import (
	"fmt"
	"math/rand/v2"
	"sort"
	"sync"
	"time"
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
	// PreCandidate: with PreVote on, a node whose timer fired first asks
	// whether it could win, without raising its term. Only a yes from a
	// majority turns it into a real Candidate.
	PreCandidate
)

// String implements fmt.Stringer.
func (r Role) String() string {
	return [...]string{"follower", "candidate", "leader", "pre-candidate"}[r]
}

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
	// PreVote adds a round before every election (Raft thesis 9.6): the
	// node asks "would you vote for me in term T+1?" and raises its term
	// only if a majority says yes. A voter says no while it has heard from
	// a leader within ElectionTimeoutMin, and for the same reason it then
	// ignores the RequestVote that follows. A node coming back from a
	// partition can then no longer depose a healthy leader, and leader
	// lease reads become safe (reads.go).
	PreVote bool `json:"pre_vote,omitempty"`
	// LeaderNoOp makes a new leader append an empty entry of its own term.
	// Raft only counts replicas for entries of the current term, so until
	// one commits the leader cannot commit (or serve reads at) anything
	// left by earlier leaders.
	LeaderNoOp bool `json:"leader_noop,omitempty"`
	// MaxEntriesPerMessage caps how many log entries one AppendEntries
	// carries (0 means 64).
	MaxEntriesPerMessage int `json:"max_entries_per_message,omitempty"`
	// SnapshotEvery makes each node snapshot its state machine and drop
	// its log prefix once this many applied entries have built up since
	// the last snapshot (0 means never). See snapshot.go.
	SnapshotEvery int `json:"snapshot_every,omitempty"`
	// SessionWindow is how many log entries a client session is kept after
	// the client's last write (0 means DefaultSessionWindow). Without a
	// limit every client id ever seen would stay in memory and in every
	// snapshot. See kv.go.
	SessionWindow int `json:"session_window,omitempty"`
}

// DefaultRaftConfig returns 15-30 tick election timeouts, a 5 tick
// heartbeat and CheckQuorum on: the election-only setting of the first
// examples.
func DefaultRaftConfig() RaftConfig {
	return RaftConfig{ElectionTimeoutMin: 15, ElectionTimeoutMax: 30, HeartbeatInterval: 5, CheckQuorum: true}
}

// ReplicationConfig is DefaultRaftConfig plus what a replicated key-value
// store needs: a no-op entry per new leader, PreVote and a snapshot every
// 1,000 entries.
func ReplicationConfig() RaftConfig {
	cfg := DefaultRaftConfig()
	cfg.PreVote = true
	cfg.LeaderNoOp = true
	cfg.SnapshotEvery = 1000
	return cfg
}

// RequestVote is sent by a candidate to ask for a vote in Term. A voter
// refuses a candidate whose log is behind its own (LastLogTerm first, then
// LastLogIndex): that is what guarantees a new leader holds every
// committed entry (Leader Completeness, Raft paper section 5.4).
type RequestVote struct {
	Term, Candidate           int
	LastLogIndex, LastLogTerm int
	// Transfer marks an election the leader itself asked for (TimeoutNow):
	// voters answer it even though they have just heard from that leader.
	Transfer bool
}

// RequestVoteReply answers a RequestVote.
type RequestVoteReply struct {
	Term    int
	Granted bool
	Voter   int
}

// PreVoteRequest asks "would you vote for me in Term?" without changing
// anybody's term.
type PreVoteRequest struct {
	Term, Candidate           int
	LastLogIndex, LastLogTerm int
}

// PreVoteReply answers a PreVoteRequest. Term is the proposed term when
// granted, otherwise the voter's own term.
type PreVoteReply struct {
	Term    int
	Granted bool
	Voter   int
}

// AppendEntries is the leader's heartbeat and replication message. With
// no entries it is a heartbeat. The follower accepts it only if its log
// has an entry at PrevLogIndex with PrevLogTerm (the consistency check).
type AppendEntries struct {
	Term, Leader int
	PrevLogIndex int
	PrevLogTerm  int
	Entries      []Entry
	LeaderCommit int
	// SentAt is the leader's tick when it sent the message; the reply
	// echoes it. It measures round trips and backs ReadIndex and leases.
	SentAt int
}

// AppendEntriesReply answers AppendEntries (and InstallSnapshot). Success
// is false when the sender's term is stale or the consistency check
// failed; then ConflictIndex tells the leader where to back up to.
type AppendEntriesReply struct {
	Term          int
	Success       bool
	From          int
	MatchIndex    int
	ConflictIndex int
	SentAt        int
}

// Event is one notable step in a cluster's history.
type Event struct {
	Tick   int    `json:"tick"`
	Node   int    `json:"node"`
	Kind   string `json:"kind"`
	Term   int    `json:"term"`
	Detail string `json:"detail,omitempty"`
}

// nodeStats are a node's counters and latency histograms, read by
// /metrics (metrics.go). Latencies are kept in ticks.
type nodeStats struct {
	electionsStarted int
	preVotesStarted  int
	becameLeader     int
	leaderChanges    int // times this node began to follow a different leader
	snapshotsTaken   int
	snapshotsSent    int
	entriesTruncated int
	appendRTT        *Histogram // leader: AppendEntries round trip, ticks
	commitLatency    *Histogram // leader: Propose to applied, ticks
}

// TickBuckets are histogram bounds in ticks.
var TickBuckets = []float64{1, 2, 3, 4, 5, 6, 8, 10, 15, 20, 30, 50, 100, 200, 500}

// raftNode is one participant. Its fields are touched only by the Cluster
// that owns it, under the Cluster's lock.
type raftNode struct {
	id  int
	cfg RaftConfig
	rng *rand.Rand
	up  bool

	// Persistent state: Raft writes these to disk before answering any
	// message, so they survive a crash. Forgetting votedFor across a
	// restart would let a node vote twice in one term.
	term     int
	votedFor int // 0 = nobody this term
	log      raftLog
	snapshot Snapshot // the state machine at log.snapIndex

	// Volatile state.
	role             Role
	leader           int // who this node believes leads (0 = unknown)
	votes            map[int]bool
	electionDeadline int
	nextHeartbeat    int
	leaderSince      int
	lastAck          map[int]int // leader only: last tick each peer acked
	lastHeard        int         // last tick a valid leader message arrived
	lastLeader       int         // the last leader this node knew (kept while leader is 0)
	members          []int       // sorted; the latest configuration in the log
	commitIndex      int
	lastApplied      int
	kv               *KV

	// Leader-only replication state.
	nextIndex  map[int]int
	matchIndex map[int]int
	ackSent    map[int]int // highest SentAt each peer acknowledged in this term
	snapSentAt map[int]int // when each peer was last sent a snapshot
	dirty      bool        // entries appended since the last send
	readWanted bool        // a read is waiting for a fresh heartbeat round
	pending    map[int]*Proposal
	// pendingChecked is the term up to which dropLostProposals has run.
	pendingChecked int
	reads          []*Read
	transferTo     int
	transferEnd    int
	timeoutSent    bool
	handedOver     bool // a TimeoutNow went out in this term: no more lease reads

	stats nodeStats
}

func (n *raftNode) isMember(id int) bool {
	i := sort.SearchInts(n.members, id)
	return i < len(n.members) && n.members[i] == id
}

// peers are the other members of the node's current configuration, in ID
// order, so every send happens in a fixed order.
func (n *raftNode) peers() []int {
	out := make([]int, 0, len(n.members))
	for _, p := range n.members {
		if p != n.id {
			out = append(out, p)
		}
	}
	return out
}

func (n *raftNode) majority() int { return len(n.members)/2 + 1 }

// countVotes counts the granted votes that come from current members.
func (n *raftNode) countVotes() int {
	k := 0
	for v := range n.votes {
		if n.isMember(v) {
			k++
		}
	}
	return k
}

func (n *raftNode) resetElectionTimer(now int) {
	n.electionDeadline = now + n.cfg.ElectionTimeoutMin + n.rng.IntN(n.cfg.ElectionTimeoutMax-n.cfg.ElectionTimeoutMin)
}

// logUpToDate reports whether a candidate's log is at least as up to date
// as n's (Raft paper section 5.4.1).
func (n *raftNode) logUpToDate(lastIndex, lastTerm int) bool {
	if lastTerm != n.log.lastTerm() {
		return lastTerm > n.log.lastTerm()
	}
	return lastIndex >= n.log.lastIndex()
}

// Cluster is a set of Raft nodes on a simulated network, advanced one tick
// at a time. It records every election, vote and change of leader.
//
// Safety properties checked by the tests: in every term at most one node
// becomes leader (Election Safety, Raft paper section 5.2), and once an
// entry is committed every later leader has it (Leader Completeness, 5.4).
// The first holds because a node votes at most once per term and a leader
// needs a majority, and any two majorities share a node; the second
// because that shared node refuses candidates whose log is behind.
//
// Cluster is safe for concurrent use: HTTP handlers may read it and
// propose writes while another goroutine ticks it.
type Cluster struct {
	mu      sync.Mutex
	now     int
	cfg     RaftConfig
	ids     []int
	nodes   map[int]*raftNode
	net     *Network
	events  []Event
	trimmed int           // events dropped from the front of events
	leaders map[int][]int // term -> nodes that became leader in it
	seed    uint64
	tickDur time.Duration
	tickCh  chan struct{} // closed at the end of the next Tick, see TickChan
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
	c := &Cluster{cfg: cfg, ids: sorted, nodes: map[int]*raftNode{}, leaders: map[int][]int{}, seed: seed,
		tickDur: 10 * time.Millisecond, net: NewNetwork(netCfg, rand.New(rand.NewPCG(seed, 0)))}
	for _, id := range sorted {
		n := c.newNode(id, sorted)
		n.resetElectionTimer(0)
		c.nodes[id] = n
	}
	return c, nil
}

// newNode builds a node whose initial configuration is members (nil for a
// node that joins later and learns its configuration from the leader).
func (c *Cluster) newNode(id int, members []int) *raftNode {
	// Each node has its own stream so one node's draws never shift
	// another's: removing a node from a test does not reshuffle the rest.
	n := &raftNode{id: id, cfg: c.cfg, up: true, rng: rand.New(rand.NewPCG(c.seed, uint64(id))),
		members: append([]int(nil), members...), kv: NewKV(), pending: map[int]*Proposal{}}
	if c.cfg.SessionWindow > 0 {
		n.kv.window = c.cfg.SessionWindow
	}
	n.snapshot = Snapshot{Members: append([]int(nil), members...), Data: map[string]string{}, Sessions: map[string]Session{}}
	n.stats.appendRTT = NewHistogram("raft_append_rtt_ticks", "", TickBuckets)
	n.stats.commitLatency = NewHistogram("raft_commit_latency_ticks", "", TickBuckets)
	return n
}

// SetTickDuration says how long one tick is in real time. It only changes
// how /metrics converts ticks to seconds (default 10 ms).
func (c *Cluster) SetTickDuration(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.tickDur = d
}

// TickDuration returns the real time one tick stands for.
func (c *Cluster) TickDuration() time.Duration {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.tickDur
}

// IDs returns the node IDs in order.
func (c *Cluster) IDs() []int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]int(nil), c.ids...)
}

// Now returns the current tick.
func (c *Cluster) Now() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

// TickChan returns a channel that is closed when the next Tick ends. A
// goroutine serving HTTP waits on it instead of polling.
func (c *Cluster) TickChan() <-chan struct{} {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.tickCh == nil {
		c.tickCh = make(chan struct{})
	}
	return c.tickCh
}

// WaitUntil blocks until cond returns true or timeout passes, checking
// after every tick; another goroutine must be ticking the cluster. cond
// may call any Cluster method.
func (c *Cluster) WaitUntil(timeout time.Duration, cond func() bool) bool {
	timer := time.NewTimer(timeout)
	defer timer.Stop()
	for {
		ch := c.TickChan()
		if cond() {
			return true
		}
		select {
		case <-ch:
		case <-timer.C:
			return cond()
		}
	}
}

// maxEvents bounds the recorded history: a cluster that runs for days (the
// demo) must not keep every election it ever had. Far more than any scenario
// or test records.
const maxEvents = 100_000

func (c *Cluster) record(node int, kind string, term int, detail string) {
	if len(c.events) >= maxEvents {
		// Drop the older half at once, so the copy is rare.
		c.trimmed += maxEvents / 2
		c.events = append([]Event(nil), c.events[maxEvents/2:]...)
	}
	c.events = append(c.events, Event{c.now, node, kind, term, detail})
}

// Tick advances simulated time by one tick: messages due now are
// delivered (in a fixed order), then each node's timers run in ID order.
func (c *Cluster) Tick() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.now++
	for _, e := range c.net.Deliver(c.now) {
		if n := c.nodes[e.To]; n != nil && n.up {
			c.handle(n, e.From, e.Payload)
		}
	}
	for _, id := range c.ids {
		if n := c.nodes[id]; n.up {
			c.timers(n)
		}
	}
	if c.tickCh != nil {
		close(c.tickCh)
		c.tickCh = nil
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
			heard := 0
			if n.isMember(n.id) {
				heard = 1 // itself
			}
			for _, p := range n.peers() {
				if t, ok := n.lastAck[p]; ok && c.now-t < n.cfg.ElectionTimeoutMin {
					heard++
				}
			}
			if heard < n.majority() {
				c.stepDown(n)
				c.record(n.id, "step-down", n.term, fmt.Sprintf("lost quorum: heard from %d of %d", heard, len(n.members)))
				return
			}
		}
		if n.transferTo != 0 && c.now >= n.transferEnd {
			c.record(n.id, "transfer-aborted", n.term, fmt.Sprintf("to %d", n.transferTo))
			n.transferTo = 0
		}
		if c.now >= n.nextHeartbeat || n.readWanted {
			c.heartbeat(n)
		} else if n.dirty {
			c.replicate(n)
		}
		c.serveReads(n)
		return
	}
	if c.now >= n.electionDeadline {
		if !n.isMember(n.id) && n.configIndex() <= n.commitIndex {
			// Not in the configuration, and that is final: never campaign.
			// While its own removal is not committed yet a node must still
			// campaign (Raft thesis 4.2.2): it can be the only one whose log
			// is up to date, and then nobody else can win.
			n.resetElectionTimer(c.now)
			return
		}
		if n.cfg.PreVote {
			c.startPreVote(n)
		} else {
			c.startElection(n, false)
		}
	}
}

// stepDown turns a leader into a follower and fails its leader-only work.
func (c *Cluster) stepDown(n *raftNode) {
	n.role, n.leader = Follower, 0
	n.resetElectionTimer(c.now)
	c.dropLeaderState(n)
}

func (c *Cluster) startPreVote(n *raftNode) {
	n.role = PreCandidate
	n.leader = 0
	n.votes = map[int]bool{n.id: true}
	n.resetElectionTimer(c.now)
	n.stats.preVotesStarted++
	c.record(n.id, "pre-candidate", n.term, fmt.Sprintf("asks for term %d", n.term+1))
	if n.countVotes() >= n.majority() {
		c.startElection(n, false)
		return
	}
	for _, p := range n.peers() {
		c.send(n.id, p, PreVoteRequest{Term: n.term + 1, Candidate: n.id, LastLogIndex: n.log.lastIndex(), LastLogTerm: n.log.lastTerm()})
	}
}

// startElection raises n's term and asks for votes. transfer is true when
// the leader asked for the election (TimeoutNow).
func (c *Cluster) startElection(n *raftNode, transfer bool) {
	n.term++
	n.role = Candidate
	n.votedFor = n.id
	n.leader = 0
	n.votes = map[int]bool{n.id: true}
	n.resetElectionTimer(c.now)
	n.stats.electionsStarted++
	c.record(n.id, "candidate", n.term, "election timeout")
	if n.countVotes() >= n.majority() { // a one-node cluster
		c.becomeLeader(n)
		return
	}
	for _, p := range n.peers() {
		c.send(n.id, p, RequestVote{Term: n.term, Candidate: n.id, LastLogIndex: n.log.lastIndex(), LastLogTerm: n.log.lastTerm(), Transfer: transfer})
	}
}

func (c *Cluster) becomeLeader(n *raftNode) {
	n.role = Leader
	n.leader = n.id
	n.lastLeader = n.id
	n.leaderSince = c.now
	n.handedOver = false
	n.lastAck = map[int]int{}
	n.ackSent = map[int]int{}
	n.snapSentAt = map[int]int{}
	n.nextIndex = map[int]int{}
	n.matchIndex = map[int]int{}
	for _, p := range n.peers() {
		n.nextIndex[p] = n.log.lastIndex() + 1
	}
	n.stats.becameLeader++
	c.leaders[n.term] = append(c.leaders[n.term], n.id)
	c.record(n.id, "leader", n.term, fmt.Sprintf("%d votes", len(n.votes)))
	if n.cfg.LeaderNoOp {
		c.appendLocal(n, Command{Kind: "noop"})
	}
	c.heartbeat(n) // announce at once, before anyone else times out
}

// heartbeat sends AppendEntries to every peer. It also re-sends whatever a
// peer has not acknowledged yet, which repairs lost messages.
//
// A matchIndex of 0 does not mean "this peer has nothing": a new leader has
// simply not heard from it yet. Going back to entry 1 then would send every
// follower the whole log (or a snapshot) after each election, and nothing
// could commit until that was through. So nextIndex stays where
// becomeLeader put it, and a follower that really is behind says so with
// its ConflictIndex.
func (c *Cluster) heartbeat(n *raftNode) {
	for _, p := range n.peers() {
		if m := n.matchIndex[p] + 1; n.matchIndex[p] > 0 && m < n.nextIndex[p] {
			n.nextIndex[p] = m
		}
		if !c.sendAppend(n, p) {
			// A snapshot is on its way to p and is not repeated yet. Without
			// this empty AppendEntries p would hear nothing for a whole
			// election timeout if the snapshot got lost: p would time out,
			// and a leader that needs p for its quorum would step down.
			c.send(n.id, p, AppendEntries{Term: n.term, Leader: n.id, PrevLogIndex: n.log.snapIndex, PrevLogTerm: n.log.snapTerm,
				LeaderCommit: n.commitIndex, SentAt: c.now})
		}
	}
	n.dirty = false
	n.readWanted = false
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
		c.dropLeaderState(n)
	}
	n.term = term
	n.votedFor = 0
	n.role = Follower
	n.leader = 0
}

// followLeader records a valid message from the leader of n's term.
func (c *Cluster) followLeader(n *raftNode, leader int) {
	if n.role == Candidate || n.role == PreCandidate {
		c.record(n.id, "step-down", n.term, fmt.Sprintf("leader %d won the term", leader))
	}
	if n.lastLeader != leader {
		// Compared with the last leader it knew, not with n.leader: losing
		// the leader for a while and finding the same one is no change.
		n.stats.leaderChanges++
		n.lastLeader = leader
	}
	n.role = Follower
	n.leader = leader
	n.lastHeard = c.now
	n.resetElectionTimer(c.now)
}

// hearsLeader reports whether n leads or has heard from a leader within
// ElectionTimeoutMin. With PreVote on, such a node helps nobody to replace
// that leader: leader leases rely on this window.
func (c *Cluster) hearsLeader(n *raftNode) bool {
	return n.role == Leader || c.now-n.lastHeard < n.cfg.ElectionTimeoutMin
}

func (c *Cluster) handle(n *raftNode, from int, payload any) {
	switch m := payload.(type) {
	case PreVoteRequest:
		// No observeTerm: a pre-vote changes nobody's term. A node that
		// heard from a leader within ElectionTimeoutMin says no, so a node
		// returning from a partition cannot start an election that would
		// depose a healthy leader. (It says no even if that leader has
		// since stepped down: leader leases rely on this window.)
		grant := m.Term > n.term && !c.hearsLeader(n) && n.logUpToDate(m.LastLogIndex, m.LastLogTerm)
		term := n.term
		if grant {
			term = m.Term
		}
		c.send(n.id, from, PreVoteReply{Term: term, Granted: grant, Voter: n.id})
	case PreVoteReply:
		if !m.Granted {
			c.observeTerm(n, m.Term)
			return
		}
		if n.role == PreCandidate && m.Term == n.term+1 {
			n.votes[m.Voter] = true
			if n.countVotes() >= n.majority() {
				c.startElection(n, false)
			}
		}
	case RequestVote:
		if n.cfg.PreVote && !m.Transfer && m.Term >= n.term && c.hearsLeader(n) {
			// The pre-vote alone is not enough: a voter may say yes to it,
			// then hear from the old leader again (and renew its lease)
			// before the RequestVote arrives. Voting now would elect a new
			// leader while the old one still answers lease reads. The
			// request is ignored, term included, as if it had been lost.
			return
		}
		c.observeTerm(n, m.Term)
		grant := m.Term == n.term && (n.votedFor == 0 || n.votedFor == m.Candidate) &&
			n.logUpToDate(m.LastLogIndex, m.LastLogTerm)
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
			if n.countVotes() >= n.majority() {
				c.becomeLeader(n)
			}
		}
	case AppendEntries:
		c.observeTerm(n, m.Term)
		if m.Term < n.term {
			// Tell the stale leader about the newer term so it steps down.
			c.send(n.id, from, AppendEntriesReply{Term: n.term, Success: false, From: n.id, SentAt: m.SentAt})
			return
		}
		if n.role == Leader {
			// Two leaders in one term would break Election Safety; it
			// cannot happen with one vote per term. Recorded, not hidden.
			c.record(n.id, "safety-violation", n.term, fmt.Sprintf("heartbeat from %d in my term", m.Leader))
			return
		}
		c.followLeader(n, m.Leader)
		c.send(n.id, from, c.handleAppend(n, m))
	case AppendEntriesReply:
		c.observeTerm(n, m.Term)
		if n.role == Leader && m.Term == n.term {
			c.handleAppendReply(n, m)
		}
	case InstallSnapshot:
		c.observeTerm(n, m.Term)
		if m.Term < n.term {
			c.send(n.id, from, AppendEntriesReply{Term: n.term, From: n.id, SentAt: m.SentAt})
			return
		}
		if n.role == Leader {
			c.record(n.id, "safety-violation", n.term, fmt.Sprintf("snapshot from %d in my term", m.Leader))
			return
		}
		c.followLeader(n, m.Leader)
		c.send(n.id, from, c.handleInstallSnapshot(n, m))
	case TimeoutNow:
		c.handleTimeoutNow(n, m)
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
		c.dropLeaderState(n)
		c.record(id, "crash", n.term, "")
	}
}

// Restart brings a crashed node back. Its persistent state (term, vote,
// log and snapshot) survives; its volatile state starts over as a
// follower, and the state machine is rebuilt from the snapshot and then
// from the log as the node learns the commit index again.
func (c *Cluster) Restart(id int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	if !ok || n.up {
		return
	}
	n.up = true
	n.role, n.leader, n.votes, n.lastAck = Follower, 0, nil, nil
	// A restarted node has no idea when it last heard from a leader, so it
	// assumes "just now": it grants no pre-vote for a full election
	// timeout, which keeps leader leases safe across restarts.
	n.lastHeard = c.now
	n.commitIndex, n.lastApplied = n.log.snapIndex, n.log.snapIndex
	n.kv = n.snapshot.restore(n.kv.window)
	n.members = n.configAt(n.log.lastIndex())
	n.resetElectionTimer(c.now)
	c.record(id, "restart", n.term, "")
}

// NodeStatus is one node's view of the cluster. The log fields are left
// out of the JSON while they are zero (an election-only cluster).
type NodeStatus struct {
	ID            int    `json:"id"`
	Up            bool   `json:"up"`
	Role          string `json:"role"`
	Term          int    `json:"term"`
	VotedFor      int    `json:"voted_for"`
	Leader        int    `json:"leader"`
	Tick          int    `json:"tick"`
	LastLogIndex  int    `json:"last_log_index,omitempty"`
	CommitIndex   int    `json:"commit_index,omitempty"`
	LastApplied   int    `json:"last_applied,omitempty"`
	SnapshotIndex int    `json:"snapshot_index,omitempty"`
}

// Status returns the view of node id (zero value if unknown).
func (c *Cluster) Status(id int) NodeStatus {
	c.mu.Lock()
	defer c.mu.Unlock()
	n, ok := c.nodes[id]
	if !ok {
		return NodeStatus{}
	}
	return NodeStatus{ID: id, Up: n.up, Role: n.role.String(), Term: n.term, VotedFor: n.votedFor, Leader: n.leader, Tick: c.now,
		LastLogIndex: n.log.lastIndex(), CommitIndex: n.commitIndex, LastApplied: n.lastApplied, SnapshotIndex: n.log.snapIndex}
}

// Statuses returns every node's view, in ID order.
func (c *Cluster) Statuses() []NodeStatus {
	out := []NodeStatus{}
	for _, id := range c.IDs() {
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

// Events returns a copy of the recorded history (its newest part, once
// more than maxEvents events have been recorded).
func (c *Cluster) Events() []Event {
	evs, _ := c.EventsSince(0)
	return evs
}

// EventsSince returns the events recorded after the first seen ones, and
// the value to pass next time. A program that follows the history calls it
// after every tick instead of copying everything with Events.
func (c *Cluster) EventsSince(seen int) (evs []Event, next int) {
	c.mu.Lock()
	defer c.mu.Unlock()
	next = c.trimmed + len(c.events)
	from := min(max(seen-c.trimmed, 0), len(c.events))
	return append([]Event(nil), c.events[from:]...), next
}

// NetStats returns the network's message counters.
func (c *Cluster) NetStats() NetStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.net.Stats()
}
