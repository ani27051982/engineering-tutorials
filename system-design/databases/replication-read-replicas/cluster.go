// The replicated database: one primary and N replicas, each node with its
// own WAL and engine, connected by the simulated network.
//
// The write path, on the primary:
//
//  1. Write appends a record to the WAL buffer (LSN = byte offset).
//  2. A group commit flushes the buffer (FlushCost, one fsync for every
//     record that arrived meanwhile), applies it to the engine and ships
//     the new WAL to every downstream replica in one message.
//  3. The commit is acknowledged to the client according to its mode:
//     async at once; semi-synchronous when one replica has flushed it;
//     quorum when a majority of the cluster (the primary plus
//     floor((replicas+1)/2) replicas) has.
//
// On a replica: a batch arrives, is flushed to its own WAL (group commit,
// ReplicaFlushCost), acknowledged to its upstream, forwarded to its own
// downstream replicas (cascading), and replayed into its engine by a single
// apply thread (ApplyCost per record, plus an optional ApplyDelay). Reads on
// a replica see only what it has applied, which is where replication lag
// comes from.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"errors"
	"fmt"
	"math/rand/v2"
	"sort"
	"sync"
	"time"
)

// Mode is how long a commit waits for replicas.
type Mode int

// Commit modes.
const (
	Async    Mode = iota // acknowledge after the primary's own WAL flush
	SemiSync             // wait for one replica to flush (falls back to async after AckTimeout)
	Quorum               // wait for a majority of the cluster to flush (fails after AckTimeout)
)

// Modes lists every mode in order.
var Modes = []Mode{Async, SemiSync, Quorum}

func (m Mode) String() string {
	switch m {
	case Async:
		return "async"
	case SemiSync:
		return "semisync"
	case Quorum:
		return "quorum"
	}
	return fmt.Sprintf("mode(%d)", int(m))
}

// ParseMode reads "async", "semisync" or "quorum" ("sync" is accepted for
// quorum).
func ParseMode(s string) (Mode, error) {
	switch s {
	case "async":
		return Async, nil
	case "semisync", "semi-sync":
		return SemiSync, nil
	case "quorum", "sync":
		return Quorum, nil
	}
	return 0, fmt.Errorf("repl: unknown commit mode %q (async, semisync, quorum)", s)
}

// Role is what a node does now.
type Role int

// Roles.
const (
	RoleReplica   Role = iota
	RolePrimary        // accepts writes
	RolePromoting      // elected, replaying its backlog before accepting writes
)

func (r Role) String() string {
	switch r {
	case RolePrimary:
		return "primary"
	case RolePromoting:
		return "promoting"
	}
	return "replica"
}

// Errors returned to writers and readers.
var (
	ErrNodeDown       = errors.New("repl: node is down")
	ErrNotPrimary     = errors.New("repl: node is not the primary (read-only)")
	ErrLeaseExpired   = errors.New("repl: the primary's lease has expired, it refuses writes (fenced)")
	ErrCommitTimeout  = errors.New("repl: not enough replicas acknowledged in time; durable on the primary only, outcome unknown")
	ErrConnectionLost = errors.New("repl: the primary went away before acknowledging; outcome unknown")
	ErrDeposed        = errors.New("repl: the primary was deposed by a newer epoch before acknowledging; outcome unknown")
	ErrLeaseLost      = errors.New("repl: the primary's lease ended before it could acknowledge; outcome unknown")
	ErrUnknownNode    = errors.New("repl: unknown node")
	ErrLeaseHeld      = errors.New("repl: the old primary cannot be reached and its lease is still running: it may be taking writes")
	ErrBehind         = errors.New("repl: another node has WAL this replica lacks: promoting it would lose writes")
)

// NodeSpec places one node.
type NodeSpec struct {
	ID         string
	Zone       string        // e.g. "us-east-1a"
	Region     string        // e.g. "us-east-1"
	Upstream   string        // replicas: the node it streams from ("" = the primary)
	ApplyCost  time.Duration // replay cost per record (Config.ApplyCost if 0)
	ApplyDelay time.Duration // apply a record no earlier than this after its commit (a delayed replica)
}

// Config describes a cluster. Zero values get the defaults in brackets.
type Config struct {
	Primary          NodeSpec
	Replicas         []NodeSpec
	Mode             Mode          // default commit mode (async)
	FlushCost        time.Duration // primary WAL fsync per group commit [500 µs]
	ReplicaFlushCost time.Duration // replica WAL fsync per received batch [200 µs]
	ApplyCost        time.Duration // replay cost per record on a replica [20 µs]
	AckTimeout       time.Duration // semisync falls back to async, quorum fails, after this [100 ms]
	WALRetainBytes   uint64        // WAL kept on each node for lagging replicas [0 = unlimited]
	ReplicationSlots bool          // keep WAL until every connected replica has it (unbounded disk)
	MaxBatchRecords  int           // records per WAL message [2048]
	LeaseTTL         time.Duration // the primary's leadership lease [2 s]
	LeaseMargin      time.Duration // the primary stops writing this long before its lease ends [LeaseTTL/10]
	PromoteCost      time.Duration // fixed cost of a promotion, on top of replaying the backlog [50 ms]
	ManualFailover   bool          // do not promote a replica when the lease runs out
	NoFencing        bool          // BUG switch: ignore the lease and epochs (split brain possible)
	Net              NetConfig
	Seed             uint64    // jitter random source [1]
	Start            time.Time // virtual start time [Epoch]
	Trace            bool      // keep a readable event log (worked examples)
}

func (c Config) withDefaults() Config {
	if c.Primary.ID == "" {
		c.Primary = NodeSpec{ID: "primary", Zone: "us-east-1a", Region: "us-east-1"}
	}
	if c.FlushCost == 0 {
		c.FlushCost = 500 * time.Microsecond
	}
	if c.ReplicaFlushCost == 0 {
		c.ReplicaFlushCost = 200 * time.Microsecond
	}
	if c.ApplyCost == 0 {
		c.ApplyCost = 20 * time.Microsecond
	}
	if c.AckTimeout == 0 {
		c.AckTimeout = 100 * time.Millisecond
	}
	if c.MaxBatchRecords == 0 {
		c.MaxBatchRecords = 2048
	}
	if c.LeaseTTL == 0 {
		c.LeaseTTL = 2 * time.Second
	}
	if c.LeaseMargin == 0 {
		c.LeaseMargin = c.LeaseTTL / 10
	}
	if c.PromoteCost == 0 {
		c.PromoteCost = 50 * time.Millisecond
	}
	if c.Seed == 0 {
		c.Seed = 1
	}
	if c.Start.IsZero() {
		c.Start = Epoch
	}
	return c
}

// StandardReplicas returns n replica specs in the primary's region, round
// robin over its three zones: us-east-1a (the primary's own, so replica-1
// and replica-4 are there), us-east-1b and us-east-1c.
func StandardReplicas(n int) []NodeSpec {
	zones := []string{"us-east-1a", "us-east-1b", "us-east-1c"}
	out := make([]NodeSpec, n)
	for i := range out {
		out[i] = NodeSpec{ID: fmt.Sprintf("replica-%d", i+1), Zone: zones[i%3], Region: "us-east-1"}
	}
	return out
}

type sender struct {
	sent     uint64 // shipped up to (may still be on the wire)
	flushAck uint64 // the replica has flushed up to
	applyAck uint64 // the replica has applied up to
	blocked  bool   // a snapshot is on its way; WAL after sent is pinned
}

// Node is one database server.
type Node struct {
	id          string
	spec        NodeSpec
	role        Role
	up          bool
	epoch       uint64 // highest epoch this node knows of
	wal         *WAL
	eng         *Engine
	nextLSN     uint64 // LSN after everything received or written (flushed or buffered)
	buf         []Record
	bufCommit   []*Commit
	flushingC   []*Commit // commits in the group commit that is running
	flushingR   []Record  // its records (valid while flushing)
	flushing    bool
	applying    bool
	applyWait   bool   // the apply thread is waiting for ApplyDelay to pass
	applyGen    uint64 // cancels an apply wait when the delay changes
	upstream    string
	connected   bool
	hellos      uint64    // number of the newest handshake: answers to older ones are ignored
	degraded    bool      // primary: semisync gave up waiting and runs as async
	gen         uint64    // bumped on crash, restart, rewind: cancels scheduled work
	incarnation uint64    // bumped on crash: messages it was still sending are lost
	pauseTill   time.Time // a stop-the-world pause: events wait until then
	leaseTill   time.Time // primary: write only before this (its own view of its lease)
	senders     map[string]*sender
}

// Commit is one write: its handle resolves when it is acknowledged or fails.
type Commit struct {
	ID       uint64
	Key      string
	Value    string
	Node     string
	Mode     Mode
	LSN      uint64
	Epoch    uint64
	Start    time.Time
	Done     time.Time
	Acks     int  // replica acknowledgements at the time it resolved
	Degraded bool // semisync gave up waiting and committed as async
	Err      error

	need     int
	resolved bool
	done     chan struct{}
	cb       func(*Commit)
}

// Wait returns a channel closed when the commit resolved.
func (cm *Commit) Wait() <-chan struct{} { return cm.done }

// Latency is how long the writer waited.
func (cm *Commit) Latency() time.Duration { return cm.Done.Sub(cm.Start) }

// Resolved reports whether the commit has an outcome.
func (cm *Commit) Resolved() bool { return cm.resolved }

// TraceEvent is one line of the readable event log.
type TraceEvent struct {
	AtMs float64 `json:"at_ms"`
	Node string  `json:"node"`
	What string  `json:"what"`
}

// Stats are the cluster's counters. Read them with Cluster.Stats.
type Stats struct {
	Commits            map[string]int `json:"commits"` // mode/result
	SemiSyncFallbacks  int            `json:"semisync_fallbacks"`
	SemiSyncRecoveries int            `json:"semisync_recoveries"`
	FencedWrites       int            `json:"fenced_writes"`  // refused by a primary past its lease
	FencedBatches      int            `json:"fenced_batches"` // WAL from an old epoch refused by a replica
	StepDowns          int            `json:"step_downs"`
	Failovers          int            `json:"failovers"`
	Rewinds            int            `json:"rewinds"`
	RewoundRecords     int            `json:"rewound_records"`
	RewoundAcked       int            `json:"rewound_acked_writes"` // acknowledged writes undone: lost
	CatchupsWAL        int            `json:"catchups_wal"`
	CatchupWALBytes    uint64         `json:"catchup_wal_bytes"`
	CatchupsSnapshot   int            `json:"catchups_snapshot"`
	SnapshotBytes      uint64         `json:"snapshot_bytes"`
	WALBytesShipped    uint64         `json:"wal_bytes_shipped"`
	WALMessages        int            `json:"wal_messages"`
	Gaps               int            `json:"gaps"`
	DroppedMessages    int            `json:"dropped_messages"`
}

// Cluster is the replicated database. All methods are safe for concurrent
// use; events run under one lock.
type Cluster struct {
	mu      sync.Mutex
	cfg     Config
	s       *Sched
	rng     *rand.Rand
	net     *network
	nodes   map[string]*Node
	order   []string
	coord   coordinator
	chain   uint64 // the current lease watch
	pending []*Commit
	st      Stats
	ids     uint64
	trace   []TraceEvent
	wake    chan struct{}
}

// New builds a cluster at cfg.Start. Every node starts empty at LSN 0 in
// epoch 1; the primary holds the lease.
func New(cfg Config) *Cluster {
	cfg = cfg.withDefaults()
	c := &Cluster{cfg: cfg, s: NewSched(cfg.Start), rng: rand.New(rand.NewPCG(cfg.Seed, 0x5eed)),
		nodes: map[string]*Node{}, st: Stats{Commits: map[string]int{}}, wake: make(chan struct{}, 1)}
	c.net = newNetwork(cfg.Net, c.s, c.rng)
	add := func(sp NodeSpec, role Role) {
		if sp.ApplyCost == 0 {
			sp.ApplyCost = cfg.ApplyCost
		}
		n := &Node{id: sp.ID, spec: sp, role: role, up: true, epoch: 1, wal: NewWAL(cfg.WALRetainBytes),
			eng: NewEngine(), senders: map[string]*sender{}}
		n.wal.before = 1
		c.nodes[sp.ID] = n
		c.order = append(c.order, sp.ID)
		c.net.places[sp.ID] = place{zone: sp.Zone, region: sp.Region}
	}
	add(cfg.Primary, RolePrimary)
	for _, r := range cfg.Replicas {
		if r.Upstream == "" {
			r.Upstream = cfg.Primary.ID
		}
		add(r, RoleReplica)
	}
	c.net.places["coord"] = place{zone: cfg.Primary.Zone, region: cfg.Primary.Region}
	p := c.nodes[cfg.Primary.ID]
	c.coord = coordinator{holder: p.id, epoch: 1, expires: cfg.Start.Add(cfg.LeaseTTL),
		history: []EpochStart{{Epoch: 1, LSN: 0, Node: p.id, At: cfg.Start}}}
	p.leaseTill = cfg.Start.Add(cfg.LeaseTTL - cfg.LeaseMargin)
	for _, id := range c.order[1:] {
		n := c.nodes[id]
		n.upstream = n.spec.Upstream
		up := c.nodes[n.upstream]
		up.senders[id] = &sender{}
		n.connected = true
	}
	c.startRenewals(p)
	c.watchLease()
	return c
}

// Load puts the same initial rows on every node (LSN 0, no WAL).
func (c *Cluster) Load(rows map[string]string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	keys := make([]string, 0, len(rows))
	for k := range rows {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, id := range c.order {
		for _, k := range keys {
			c.nodes[id].eng.Load(k, rows[k])
		}
	}
}

// Config returns the configuration with defaults filled in.
func (c *Cluster) Config() Config { return c.cfg }

// Now returns the cluster's current time.
func (c *Cluster) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.s.Now()
}

// RunUntil processes every event up to t (virtual or wall time).
func (c *Cluster) RunUntil(t time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.s.RunUntil(t)
}

// RunFor advances the cluster by d.
func (c *Cluster) RunFor(d time.Duration) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.s.RunUntil(c.s.Now().Add(d))
}

// Do runs fn under the cluster lock (the simulation uses it to schedule
// its own events on the same queue).
func (c *Cluster) Do(fn func(s *Sched)) {
	c.mu.Lock()
	defer c.mu.Unlock()
	fn(c.s)
}

// Stats returns a copy of the counters.
func (c *Cluster) Stats() Stats {
	c.mu.Lock()
	defer c.mu.Unlock()
	st := c.st
	st.Commits = map[string]int{}
	for k, v := range c.st.Commits {
		st.Commits[k] = v
	}
	st.DroppedMessages = c.net.dropped
	return st
}

// RegionBytes returns WAL and snapshot bytes sent between regions.
func (c *Cluster) RegionBytes() []RegionBytes {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.net.regionBytes()
}

// Egress returns the bytes node id has sent (WAL, acks, snapshots).
func (c *Cluster) Egress(id string) uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.net.egress[id]
}

// Trace returns the event log (Config.Trace).
func (c *Cluster) Trace() []TraceEvent {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]TraceEvent(nil), c.trace...)
}

func (c *Cluster) tracef(node, format string, args ...any) {
	if !c.cfg.Trace {
		return
	}
	ms := float64(c.s.Now().Sub(c.cfg.Start).Microseconds()) / 1000
	c.trace = append(c.trace, TraceEvent{AtMs: ms, Node: node, What: fmt.Sprintf(format, args...)})
}

// onNode wraps a scheduled action of node n: it is dropped if the node
// crashed or restarted since (its generation changed) or is down, and
// waits if the node is paused.
func (c *Cluster) onNode(n *Node, fn func()) func() {
	g := n.gen
	var run func()
	run = func() {
		if n.gen != g || !n.up {
			return
		}
		if c.s.Now().Before(n.pauseTill) {
			c.s.At(n.pauseTill, run)
			return
		}
		fn()
	}
	return run
}

// deliver wraps a message handler at node n: dropped if n is down, delayed
// while n is paused (the bytes wait in its socket buffer).
func (c *Cluster) deliver(n *Node, fn func()) func() {
	var run func()
	run = func() {
		if !n.up {
			return
		}
		if c.s.Now().Before(n.pauseTill) {
			c.s.At(n.pauseTill, run)
			return
		}
		fn()
	}
	return run
}

// send sends a message from node a to node b. It is lost if the link is
// cut, if b is down when it arrives, or if a crashed before it arrived (the
// host went away with its socket buffers: the conservative model of a crash).
func (c *Cluster) send(a, b *Node, size uint64, fn func()) time.Time {
	inc := a.incarnation
	return c.net.send(a.id, b.id, size, c.deliver(b, func() {
		if a.incarnation != inc {
			c.net.dropped++
			return
		}
		fn()
	}))
}

func (c *Cluster) poke() {
	select {
	case c.wake <- struct{}{}:
	default:
	}
}

// ---------------------------------------------------------------------------
// The write path.

// Write sends a write to the current primary in the cluster's default mode.
func (c *Cluster) Write(key, value string) *Commit {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.writeLocked(c.coord.holder, key, value, c.cfg.Mode, nil)
}

// WriteTo sends a write to node id in mode m. cb (optional) runs under the
// cluster lock when the commit resolves; the returned handle can also be
// waited on.
func (c *Cluster) WriteTo(id, key, value string, m Mode, cb func(*Commit)) *Commit {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.writeLocked(id, key, value, m, cb)
}

// WriteLocked is WriteTo for code already running under the cluster lock
// (inside Do or a commit callback).
func (c *Cluster) WriteLocked(id, key, value string, m Mode, cb func(*Commit)) *Commit {
	return c.writeLocked(id, key, value, m, cb)
}

func (c *Cluster) writeLocked(id, key, value string, m Mode, cb func(*Commit)) *Commit {
	c.ids++
	cm := &Commit{ID: c.ids, Key: key, Value: value, Node: id, Mode: m, Start: c.s.Now(), done: make(chan struct{}), cb: cb}
	n := c.nodes[id]
	switch {
	case n == nil:
		c.resolve(cm, ErrUnknownNode)
		return cm
	case !n.up:
		c.resolve(cm, ErrNodeDown)
		return cm
	case n.role != RolePrimary:
		c.resolve(cm, ErrNotPrimary)
		return cm
	case c.pastLease(n):
		c.st.FencedWrites++
		c.tracef(id, "refuses a write to %s: its lease ended at %.1f ms (self-fencing)", key, c.ms(n.leaseTill))
		c.resolve(cm, ErrLeaseExpired)
		return cm
	}
	rec := Record{Start: n.nextLSN, Epoch: n.epoch, Key: key, Value: value}
	rec.LSN = rec.Start + rec.Size()
	n.nextLSN = rec.LSN
	n.buf = append(n.buf, rec)
	n.bufCommit = append(n.bufCommit, cm)
	cm.LSN, cm.Epoch = rec.LSN, rec.Epoch
	c.kickFlush(n)
	c.poke()
	return cm
}

// pastLease reports whether n, by its own clock, may no longer act as the
// primary: somebody else can hold the lease soon, or already does.
func (c *Cluster) pastLease(n *Node) bool { return !c.cfg.NoFencing && c.s.Now().After(n.leaseTill) }

func (c *Cluster) ms(t time.Time) float64 {
	return float64(t.Sub(c.cfg.Start).Microseconds()) / 1000
}

// kickFlush starts a group commit of everything buffered, if none is running.
func (c *Cluster) kickFlush(n *Node) {
	if n.flushing || len(n.buf) == 0 {
		return
	}
	batch, commits := n.buf, n.bufCommit
	n.buf, n.bufCommit = nil, nil
	n.flushing, n.flushingC, n.flushingR = true, commits, batch
	cost := c.cfg.ReplicaFlushCost
	if n.role == RolePrimary {
		cost = c.cfg.FlushCost
	}
	c.s.After(cost, c.onNode(n, func() {
		n.flushing, n.flushingC, n.flushingR = false, nil, nil
		if n.role == RolePrimary {
			c.primaryFlushed(n, batch, commits)
		} else {
			c.replicaFlushed(n, batch)
		}
		c.kickFlush(n)
	}))
}

func (c *Cluster) primaryFlushed(n *Node, batch []Record, commits []*Commit) {
	now := c.s.Now()
	for i := range batch {
		r := &batch[i]
		r.Committed = now
		if prev, ok := n.eng.Get(r.Key); ok {
			r.PrevValue, r.PrevLSN, r.PrevEpoch, r.PrevFound = prev.Value, prev.LSN, prev.Epoch, true
		}
		n.wal.Append(*r)
		n.eng.Apply(*r)
	}
	c.tracef(n.id, "flushes %d record(s) to its WAL, LSN %d (group commit)", len(batch), n.wal.End())
	for _, cm := range commits {
		cm.need = c.needAcks(n, cm.Mode)
		if cm.need == 0 {
			if cm.Mode == SemiSync && n.degraded {
				cm.Degraded = true
			}
			c.resolve(cm, nil)
			continue
		}
		c.pending = append(c.pending, cm)
		cmc := cm
		c.s.At(cm.Start.Add(c.cfg.AckTimeout), c.onNode(n, func() { c.ackTimeout(cmc) }))
	}
	c.resolvePending(n)
	c.ship(n)
	c.trim(n)
}

// votes reports whether n is a voting member: every node but the cascaded
// replicas (configured to stream from a relay). Membership comes from the
// configuration, not from who is connected right now, or a primary that has
// lost every replica would find that zero acks make a majority.
func (c *Cluster) votes(n *Node) bool {
	return n.spec.Upstream == "" || n.spec.Upstream == c.cfg.Primary.ID
}

// members counts the voting members, up or not.
func (c *Cluster) members() int {
	k := 0
	for _, n := range c.nodes {
		if c.votes(n) {
			k++
		}
	}
	return k
}

// voters lists the members whose acknowledgement counts for primary p:
// every voting member but p itself.
func (c *Cluster) voters(p *Node) []string {
	var out []string
	for _, id := range c.order {
		if id != p.id && c.votes(c.nodes[id]) {
			out = append(out, id)
		}
	}
	return out
}

// QuorumAcks is how many replica acknowledgements a quorum commit needs
// with d direct replicas: a majority of the d+1 nodes, the primary included.
func QuorumAcks(d int) int { return (d + 1) / 2 }

func (c *Cluster) needAcks(p *Node, m Mode) int {
	d := len(c.voters(p))
	switch m {
	case SemiSync:
		if p.degraded || d == 0 {
			return 0
		}
		return 1
	case Quorum:
		if !c.votes(p) {
			return d/2 + 1 // a promoted cascaded replica has no vote: the members alone must make the majority
		}
		return QuorumAcks(d)
	}
	return 0
}

func (c *Cluster) acksFor(p *Node, lsn uint64) int {
	k := 0
	for _, id := range c.voters(p) {
		if s := p.senders[id]; s != nil && s.flushAck >= lsn {
			k++
		}
	}
	return k
}

func (c *Cluster) resolvePending(p *Node) {
	if len(c.pending) == 0 {
		return
	}
	kept := c.pending[:0]
	for _, cm := range c.pending {
		if cm.resolved {
			continue
		}
		if cm.Node == p.id {
			if a := c.acksFor(p, cm.LSN); a >= cm.need {
				cm.Acks = a
				c.resolve(cm, nil)
				continue
			}
		}
		kept = append(kept, cm)
	}
	c.pending = kept
}

func (c *Cluster) ackTimeout(cm *Commit) {
	if cm.resolved {
		return
	}
	p := c.nodes[cm.Node]
	switch cm.Mode {
	case SemiSync:
		// MySQL's rpl_semi_sync_source_timeout: stop waiting, carry on as
		// async until a replica catches up. Available, but no longer durable.
		p.degraded = true
		c.st.SemiSyncFallbacks++
		c.tracef(cm.Node, "no replica acknowledged LSN %d within %v: semisync falls back to async", cm.LSN, c.cfg.AckTimeout)
		for _, o := range c.pending {
			if !o.resolved && o.Mode == SemiSync && o.Node == p.id {
				o.Degraded = true
				o.Acks = c.acksFor(p, o.LSN)
				c.resolve(o, nil)
			}
		}
	case Quorum:
		cm.Acks = c.acksFor(p, cm.LSN)
		c.tracef(cm.Node, "quorum commit LSN %d has %d of %d acks after %v: fails (durable locally, outcome unknown)",
			cm.LSN, cm.Acks, cm.need, c.cfg.AckTimeout)
		c.resolve(cm, ErrCommitTimeout)
	}
	c.resolvePending(p)
}

func (c *Cluster) resolve(cm *Commit, err error) {
	if cm.resolved {
		return
	}
	if n := c.nodes[cm.Node]; err == nil && c.pastLease(n) {
		// It was paused or cut off while the write was on its way: a new
		// primary may exist that never saw it. Do not promise anything.
		err = ErrLeaseLost
	}
	cm.resolved = true
	cm.Err = err
	cm.Done = c.s.Now()
	result := "committed"
	if err == nil {
		c.tracef(cm.Node, "tells the client LSN %d committed (%v, %d replica ack(s))", cm.LSN, cm.Mode, cm.Acks)
	}
	switch {
	case err == nil && cm.Degraded:
		result = "committed_degraded"
	case errors.Is(err, ErrCommitTimeout):
		result = "timeout"
	case errors.Is(err, ErrLeaseExpired):
		result = "fenced"
	case errors.Is(err, ErrNotPrimary), errors.Is(err, ErrNodeDown), errors.Is(err, ErrUnknownNode):
		result = "rejected"
	case err != nil:
		result = "unknown_outcome"
	}
	c.st.Commits[cm.Mode.String()+"/"+result]++
	if err == nil {
		c.nodes[cm.Node].wal.MarkAcked(cm.LSN)
	}
	close(cm.done)
	if cm.cb != nil {
		cm.cb(cm)
	}
}

// ---------------------------------------------------------------------------
// Shipping, receiving, applying.

// ship sends new WAL to every connected downstream of n.
func (c *Cluster) ship(n *Node) {
	ids := make([]string, 0, len(n.senders))
	for id := range n.senders {
		ids = append(ids, id)
	}
	sort.Strings(ids)
	for _, id := range ids {
		s := n.senders[id]
		for !s.blocked && s.sent < n.wal.End() {
			recs, err := n.wal.From(s.sent, c.cfg.MaxBatchRecords)
			if err != nil {
				// The replica fell further behind than the WAL is kept:
				// it needs a snapshot first.
				c.tracef(n.id, "WAL for %s from LSN %d was recycled: sending a snapshot", id, s.sent)
				c.sendSnapshot(n, c.nodes[id])
				break
			}
			if len(recs) == 0 {
				break
			}
			batch := append([]Record(nil), recs...)
			size := uint64(64)
			for _, r := range batch {
				size += r.Size()
			}
			s.sent = batch[len(batch)-1].LSN
			c.st.WALBytesShipped += size
			c.st.WALMessages++
			epoch, from, to := n.epoch, n.id, c.nodes[id]
			c.send(n, to, size, func() { c.onBatch(to, from, epoch, batch) })
		}
	}
}

func (c *Cluster) onBatch(r *Node, from string, epoch uint64, batch []Record) {
	if !c.cfg.NoFencing && epoch < r.epoch {
		// Fencing by epoch: a deposed primary (paused, partitioned) is
		// still sending. Refuse its WAL and tell it it is out of date.
		c.st.FencedBatches++
		c.tracef(r.id, "refuses WAL from %s: epoch %d < %d (fenced)", from, epoch, r.epoch)
		newer := r.epoch
		if f := c.nodes[from]; f != nil {
			c.send(r, f, 64, func() { c.onRejected(f, newer) })
		}
		return
	}
	if r.role != RoleReplica || r.upstream != from || !r.connected {
		return
	}
	if epoch > r.epoch {
		r.epoch = epoch
	}
	added := 0
	for _, rec := range batch {
		if rec.LSN <= r.nextLSN {
			continue // already have it (resent after a reconnect)
		}
		if rec.Start != r.nextLSN {
			c.st.Gaps++
			c.tracef(r.id, "gap in WAL from %s at LSN %d: reconnects", from, r.nextLSN)
			c.reconnect(r)
			return
		}
		r.buf = append(r.buf, rec)
		r.nextLSN = rec.LSN
		added++
	}
	if added > 0 {
		c.kickFlush(r)
	}
}

func (c *Cluster) replicaFlushed(r *Node, batch []Record) {
	for _, rec := range batch {
		if rec.Start != r.wal.End() {
			// A rewind or a snapshot happened while this flush ran.
			return
		}
		r.wal.Append(rec)
	}
	c.tracef(r.id, "flushes WAL to LSN %d, acknowledges to %s", r.wal.End(), r.upstream)
	c.sendAck(r)
	c.kickApply(r)
	c.ship(r) // cascading: forward what is now durable here
	c.trim(r)
}

func (c *Cluster) sendAck(r *Node) {
	up := c.nodes[r.upstream]
	if up == nil {
		return
	}
	flushed, applied, from := r.wal.End(), r.eng.Applied(), r.id
	c.send(r, up, 64, func() { c.onAck(up, from, flushed, applied) })
}

func (c *Cluster) onAck(u *Node, from string, flushed, applied uint64) {
	s := u.senders[from]
	if s == nil || s.blocked {
		// While a snapshot is on its way to it, the replica still flushes
		// and applies its old WAL. That may be a dead branch: the same LSNs,
		// but other records. It says hello again once it has the snapshot.
		return
	}
	if flushed > s.flushAck {
		s.flushAck = flushed
	}
	if applied > s.applyAck {
		s.applyAck = applied
	}
	if u.role != RolePrimary {
		c.trim(u)
		return
	}
	c.resolvePending(u)
	if u.degraded && flushed >= u.wal.End() && c.votes(c.nodes[from]) {
		u.degraded = false
		c.st.SemiSyncRecoveries++
		c.tracef(u.id, "%s caught up to LSN %d: semisync is back on", from, flushed)
	}
	c.trim(u)
}

// kickApply replays flushed records into the engine, one chunk at a time,
// on the node's single apply thread.
func (c *Cluster) kickApply(r *Node) {
	if !r.up || r.applying || r.eng.Applied() >= r.wal.End() || r.role == RolePrimary {
		return
	}
	recs, err := r.wal.From(r.eng.Applied(), 32)
	if err != nil || len(recs) == 0 {
		return
	}
	now := c.s.Now()
	if d := r.spec.ApplyDelay; d > 0 {
		if ready := recs[0].Committed.Add(d); ready.After(now) {
			r.applying, r.applyWait = true, true
			ag := r.applyGen
			c.s.At(ready, c.onNode(r, func() {
				if r.applyGen != ag {
					return
				}
				r.applying, r.applyWait = false, false
				c.kickApply(r)
			}))
			return
		}
		k := 0
		for k < len(recs) && !recs[k].Committed.Add(d).After(now) {
			k++
		}
		recs = recs[:k]
	}
	chunk := append([]Record(nil), recs...)
	r.applying = true
	c.s.After(time.Duration(len(chunk))*r.spec.ApplyCost, c.onNode(r, func() {
		r.applying = false
		for _, rec := range chunk {
			if rec.Start != r.eng.Applied() {
				break
			}
			r.eng.Apply(rec)
		}
		c.sendAck(r)
		c.trim(r)
		c.kickApply(r)
	}))
}

// trim applies the WAL retention limit on node n. A node never drops what
// it has not applied itself, a snapshot in flight pins what the receiver
// will need next, and with replication slots every connected replica pins
// what it has not flushed yet.
func (c *Cluster) trim(n *Node) {
	keep := n.eng.Applied()
	for _, s := range n.senders {
		if s.blocked && s.sent < keep {
			keep = s.sent
		}
		if c.cfg.ReplicationSlots && !s.blocked && s.flushAck < keep {
			keep = s.flushAck
		}
	}
	n.wal.Trim(keep)
}

// ---------------------------------------------------------------------------
// Reads.

// ReadResult is what a node answered.
type ReadResult struct {
	Key     string `json:"key"`
	Value   string `json:"value"`
	Found   bool   `json:"found"`
	Version uint64 `json:"version_lsn"` // LSN of the record that wrote the value (0: initial data)
	Node    string `json:"node"`
	Role    string `json:"role"`
	Applied uint64 `json:"node_applied_lsn"` // everything up to here is visible on that node
}

// ReadFrom reads key on node id, as of what that node has applied.
func (c *Cluster) ReadFrom(id, key string) (ReadResult, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.ReadLocked(id, key)
}

// ReadLocked is ReadFrom for callers already under the cluster lock.
func (c *Cluster) ReadLocked(id, key string) (ReadResult, error) {
	n := c.nodes[id]
	if n == nil {
		return ReadResult{}, ErrUnknownNode
	}
	if !n.up || c.s.Now().Before(n.pauseTill) {
		return ReadResult{}, ErrNodeDown
	}
	v, ok := n.eng.Get(key)
	return ReadResult{Key: key, Value: v.Value, Found: ok, Version: v.LSN, Node: id, Role: n.role.String(),
		Applied: n.eng.Applied()}, nil
}

// NodeStatus is one row of GET /replicas.
type NodeStatus struct {
	ID         string  `json:"id"`
	Role       string  `json:"role"`
	Up         bool    `json:"up"`
	Zone       string  `json:"zone"`
	Region     string  `json:"region"`
	Upstream   string  `json:"upstream,omitempty"`
	Epoch      uint64  `json:"epoch"`
	Flushed    uint64  `json:"flushed_lsn"`
	Applied    uint64  `json:"applied_lsn"`
	LagBytes   uint64  `json:"lag_bytes"`
	LagSeconds float64 `json:"lag_seconds"`
	WALStart   uint64  `json:"wal_start_lsn"`
	Rows       int     `json:"rows"`
	Writable   bool    `json:"accepts_writes"`   // the primary, inside its lease
	Forked     bool    `json:"forked,omitempty"` // has applied writes that are not on the timeline: reads avoid it
}

// Status returns every node with its replication lag against the primary.
func (c *Cluster) Status() []NodeStatus {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.StatusLocked()
}

// Primary returns the node that holds the lease (the one writers should use).
func (c *Cluster) Primary() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.coord.holder
}

// PrimaryLocked is Primary under the lock.
func (c *Cluster) PrimaryLocked() string { return c.coord.holder }

// StatusLocked is Status under the lock.
func (c *Cluster) StatusLocked() []NodeStatus {
	now := c.s.Now()
	p := c.nodes[c.coord.holder]
	tip := p.wal.End()
	out := make([]NodeStatus, 0, len(c.order))
	for _, id := range c.order {
		n := c.nodes[id]
		st := NodeStatus{ID: id, Role: n.role.String(), Up: n.up && !now.Before(n.pauseTill),
			Zone: n.spec.Zone, Region: n.spec.Region, Upstream: n.upstream, Epoch: n.epoch,
			Flushed: n.wal.End(), Applied: n.eng.Applied(), WALStart: n.wal.Start(), Rows: n.eng.Rows()}
		st.Writable = st.Up && n.role == RolePrimary && !c.pastLease(n)
		good := st.Applied // how far it agrees with the timeline
		if fork, forked := c.forkPoint(n.wal.End(), n.wal.LastEpoch()); forked && fork < st.Applied {
			good, st.Forked = fork, true
			st.LagBytes = st.Applied - fork // to undo, on top of what it has to fetch
		}
		if good < tip {
			st.LagBytes += tip - good
			if t, ok := p.wal.CommitTimeAfter(good); ok {
				st.LagSeconds = now.Sub(t).Seconds()
			}
		}
		out = append(out, st)
	}
	return out
}

// Nodes returns the node ids, primary first as configured.
func (c *Cluster) Nodes() []string { return append([]string(nil), c.order...) }

// PendingCommits returns how many commits wait for replica acks.
func (c *Cluster) PendingCommits() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := 0
	for _, cm := range c.pending {
		if !cm.resolved {
			n++
		}
	}
	return n
}

// settled reports whether every write so far is applied on every node.
func (c *Cluster) settled() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	p := c.nodes[c.coord.holder]
	for _, n := range c.nodes {
		if n.flushing || len(n.buf) > 0 || n.eng.Applied() != p.wal.End() {
			return false
		}
	}
	return true
}

// Degraded reports whether semisync has fallen back to async on the primary.
func (c *Cluster) Degraded() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.nodes[c.coord.holder].degraded
}

// Value returns key's current version on node id (tests and checks).
func (c *Cluster) Value(id, key string) (Version, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.nodes[id].eng.Get(key)
}

// SetApplyDelay changes a replica's apply delay at run time (a slow or
// deliberately delayed replica).
func (c *Cluster) SetApplyDelay(id string, d time.Duration) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[id]
	if n == nil {
		return ErrUnknownNode
	}
	n.spec.ApplyDelay = d
	if n.applyWait {
		// Restart the wait with the new delay.
		n.applyGen++
		n.applying, n.applyWait = false, false
	}
	c.kickApply(n)
	return nil
}

// ValueLocked is Value under the cluster lock.
func (c *Cluster) ValueLocked(id, key string) (Version, bool) {
	n := c.nodes[id]
	if n == nil {
		return Version{}, false
	}
	return n.eng.Get(key)
}

// HistoryLocked is History under the cluster lock.
func (c *Cluster) HistoryLocked() []EpochStart { return append([]EpochStart(nil), c.coord.history...) }

// IsLost reports whether an acknowledged commit is no longer part of the
// timeline: a newer epoch forked before it (it was rewound, will be, or
// never reached the new primary).
func (c *Cluster) IsLost(cm *Commit) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.IsLostLocked(cm)
}

// IsLostLocked is IsLost under the cluster lock.
func (c *Cluster) IsLostLocked(cm *Commit) bool {
	if cm.Err != nil {
		return false
	}
	_, forked := c.forkPoint(cm.LSN, cm.Epoch)
	return forked
}

// Pump runs the cluster's events at wall-clock time until stop is closed:
// the HTTP service's driver. Writes wake it at once (a new group commit),
// otherwise it sleeps until the next event, at most 5 ms.
func (c *Cluster) Pump(stop <-chan struct{}, clock Clock) {
	clock = clockOrReal(clock)
	for {
		c.RunUntil(clock.Now())
		wait := 5 * time.Millisecond
		c.mu.Lock()
		if next, ok := c.s.Next(); ok {
			if d := next.Sub(clock.Now()); d < wait {
				wait = d
			}
		}
		c.mu.Unlock()
		if wait <= 0 {
			continue
		}
		t := time.NewTimer(wait)
		select {
		case <-stop:
			t.Stop()
			return
		case <-c.wake:
			t.Stop()
		case <-t.C:
		}
	}
}
