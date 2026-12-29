// Failover, fencing and catch-up.
//
// Leadership is a lease in a coordination service (the role etcd, ZooKeeper
// or Consul plays for Patroni, Orchestrator or Stolon). The primary renews
// it every LeaseTTL/3. When renewals stop (the primary crashed, paused or
// was cut off), the lease runs out and the coordinator promotes the
// reachable node with the newest WAL (the newest epoch first, then the most
// bytes: the rule Raft votes by), with a new epoch (term, timeline). It
// promotes nobody while so few voting members answer that none of them may
// have a write a quorum acknowledged, unless the last primary itself is one
// of them.
//
// Fencing has two parts, so the old primary cannot cause a split brain:
//
//   - Self-fencing by lease: a primary refuses writes, and acknowledges none
//     it still had in flight, LeaseMargin before its lease ends by its own
//     clock, so it has stopped before anyone else can be granted the lease.
//   - Fencing by epoch: every WAL batch carries the sender's epoch; a
//     replica that has seen a newer epoch refuses it and tells the sender,
//     which steps down.
//
// A node that comes back with WAL the new primary never had (an async
// primary's last writes) has forked: it rewinds to the fork point with the
// before images in its WAL (what pg_rewind does with data blocks), and the
// acknowledged writes in that tail are counted as lost. A replica that fell
// behind further than the WAL is kept gets a snapshot (base backup) and
// then the WAL after it.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"math"
	"sort"
	"time"
)

// EpochStart records where an epoch's WAL begins (a timeline history entry).
type EpochStart struct {
	Epoch  uint64    `json:"epoch"`
	LSN    uint64    `json:"lsn"`    // the new primary's WAL end when it was elected: the fork point
	Parent uint64    `json:"parent"` // the epoch of the last record before LSN (0: the first epoch)
	Node   string    `json:"node"`
	At     time.Time `json:"-"`
}

type coordinator struct {
	holder  string
	epoch   uint64
	expires time.Time
	history []EpochStart
}

const coordID = "coord"

// History returns the epoch history (timeline).
func (c *Cluster) History() []EpochStart {
	c.mu.Lock()
	defer c.mu.Unlock()
	return append([]EpochStart(nil), c.coord.history...)
}

// Epoch returns the current epoch.
func (c *Cluster) Epoch() uint64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.coord.epoch
}

func (c *Cluster) startRenewals(p *Node) {
	var renew func()
	renew = c.onNode(p, func() {
		if p.role != RolePrimary {
			return
		}
		now := c.s.Now()
		if c.net.reachable(p.id, coordID) {
			if c.coord.holder == p.id && c.coord.epoch == p.epoch && !now.After(c.coord.expires) {
				c.coord.expires = now.Add(c.cfg.LeaseTTL)
				p.leaseTill = now.Add(c.cfg.LeaseTTL - c.cfg.LeaseMargin)
			} else if c.coord.epoch > p.epoch || c.coord.holder != p.id {
				c.tracef(p.id, "lease renewal refused: epoch %d belongs to %s", c.coord.epoch, c.coord.holder)
				c.stepDown(p, c.coord.epoch)
				return
			}
		}
		c.s.After(c.cfg.LeaseTTL/3, renew)
	})
	renew()
}

// watchLease starts the coordinator's check of the current lease. Only the
// newest watch acts, so a promotion never leaves two watches running. It
// covers the promotion itself too: a node that dies while it is being
// promoted loses the lease like any other.
func (c *Cluster) watchLease() {
	c.chain++
	my := c.chain
	var check func()
	check = func() {
		if my != c.chain {
			return
		}
		now := c.s.Now()
		if now.Before(c.coord.expires) {
			c.s.At(c.coord.expires, check)
			return
		}
		if !c.elect("lease of " + c.coord.holder + " expired") {
			c.s.After(c.cfg.LeaseTTL/3, check)
		}
	}
	c.s.At(c.coord.expires, check)
}

// answers reports whether the coordinator gets an answer from n now.
func (c *Cluster) answers(n *Node) bool {
	return n.up && c.net.reachable(n.id, coordID) && !c.s.Now().Before(n.pauseTill)
}

// newer reports whether a's WAL is newer than b's: a later epoch wins, then
// more bytes. Bytes alone would let an old primary that wrote a lot on its
// own beat replicas that hold a later primary's quorum writes.
func newer(a, b *Node) bool {
	if ea, eb := a.wal.LastEpoch(), b.wal.LastEpoch(); ea != eb {
		return ea > eb
	}
	return a.wal.End() > b.wal.End()
}

// elect promotes the best reachable node. It returns false if none is, or
// if too few answer to know that a quorum write is among them. The last
// holder is a candidate like any other: when its lease lapsed and nobody
// was elected (it rebooted, or was cut off, while no replica was up), it
// takes a new lease in a new epoch. With ManualFailover it is the only one.
func (c *Cluster) elect(reason string) bool {
	var cands []*Node
	old := c.coord.holder
	votes := 0
	for _, id := range c.order {
		n := c.nodes[id]
		if !c.answers(n) {
			continue
		}
		if c.votes(n) {
			votes++
		}
		if !c.cfg.ManualFailover || id == old {
			cands = append(cands, n)
		}
	}
	if len(cands) == 0 {
		c.tracef(coordID, "%s, but no replica is reachable: no primary", reason)
		return false
	}
	// A quorum write is on a majority of the members, so one of any m - m/2
	// members has it (2 of 3, 2 of 4). The last primary has every one: it was
	// the only node that could acknowledge writes since its election.
	m := c.members()
	if need := m - m/2; votes < need && !c.answers(c.nodes[old]) {
		c.tracef(coordID, "%s, but only %d of %d voting members answer (%d needed): no primary", reason, votes, m, need)
		return false
	}
	sort.SliceStable(cands, func(i, j int) bool {
		a, b := cands[i], cands[j]
		if newer(a, b) || newer(b, a) {
			return newer(a, b) // the newest WAL first: loses the least
		}
		if (a.id == old) != (b.id == old) {
			return a.id == old
		}
		return a.upstream == old && b.upstream != old
	})
	c.promote(cands[0], reason)
	return true
}

// Promote makes replica id the primary now: a planned switchover while the
// primary is up (it steps down in the same instant), or a manual failover
// once the lease of a primary that is gone has run out. It refuses to
// promote while a primary it cannot reach may still be writing
// (ErrLeaseHeld), and to promote a replica that lacks WAL another reachable
// node has (ErrBehind). Unlike an election it does not ask for a quorum of
// members: that is the operator's way out when most nodes are gone for
// good, and it can lose writes that only those nodes had.
func (c *Cluster) Promote(id string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[id]
	if n == nil {
		return ErrUnknownNode
	}
	if !c.answers(n) || n.role != RoleReplica {
		return ErrNodeDown
	}
	old := c.nodes[c.coord.holder]
	switch {
	case c.answers(old):
		if !c.coversAcked(n, old) {
			return ErrBehind
		}
	case !c.s.Now().After(c.coord.expires):
		return ErrLeaseHeld
	default:
		for _, o := range c.nodes {
			if c.answers(o) && newer(o, n) {
				return ErrBehind
			}
		}
	}
	c.promote(n, "manual promotion")
	if old != n && c.answers(old) {
		c.stepDown(old, c.coord.epoch)
	}
	return nil
}

// coversAcked reports whether n has every record of the primary p that a
// client may have been told is committed. Only a record p wrote itself and
// has not acknowledged yet may be missing.
func (c *Cluster) coversAcked(n, p *Node) bool {
	if _, forked := c.forkPoint(n.wal.End(), n.wal.LastEpoch()); forked {
		return false
	}
	missing, err := p.wal.From(n.wal.End(), 0)
	if err != nil {
		return false
	}
	for _, r := range missing {
		if r.Acked || r.Epoch != p.epoch {
			return false
		}
	}
	return true
}

func (c *Cluster) promote(n *Node, reason string) {
	now := c.s.Now()
	old := c.coord.holder
	epoch := c.coord.epoch + 1
	// A holder that is elected again starts over: what it had in flight
	// belongs to its old epoch.
	open := c.openCommits(n)
	// Stop receiving: anything not yet flushed is not durable here.
	if u := c.nodes[n.upstream]; u != nil && u.role == RoleReplica {
		delete(u.senders, n.id) // its relay need not keep WAL for it any longer
	}
	n.gen++
	n.buf, n.bufCommit, n.flushingC = nil, nil, nil
	n.flushing, n.applying, n.applyWait, n.degraded = false, false, false, false
	n.nextLSN = n.wal.End()
	fork := n.wal.End()
	c.coord.holder, c.coord.epoch = n.id, epoch
	c.coord.history = append(c.coord.history, EpochStart{Epoch: epoch, LSN: fork, Parent: n.wal.LastEpoch(), Node: n.id, At: now})
	c.st.Failovers++
	n.role, n.upstream, n.connected, n.epoch = RolePromoting, "", false, epoch
	n.senders = map[string]*sender{}
	backlog, _ := n.wal.From(n.eng.Applied(), 0)
	cost := c.promoteCost(n)
	c.coord.expires = now.Add(cost + c.cfg.LeaseTTL)
	n.leaseTill = c.coord.expires.Add(-c.cfg.LeaseMargin)
	c.watchLease()
	c.tracef(coordID, "%s: promotes %s (WAL to LSN %d, %d records to replay), epoch %d", reason, n.id, fork,
		len(backlog), epoch)
	// Everyone that streamed from the old primary now follows the new one.
	for _, id := range c.order {
		o := c.nodes[id]
		if o == n {
			continue
		}
		if o.upstream == old || o.id == old || o.upstream == n.id {
			o.upstream = n.id
			if o.role == RoleReplica && o.up {
				o.epoch = epoch
				o.connected = false
			}
		}
	}
	c.finishPromotion(n, cost)
	for _, cm := range open {
		c.resolve(cm, ErrDeposed)
	}
}

// promoteCost is the fixed cost of a promotion plus the replay of n's backlog.
func (c *Cluster) promoteCost(n *Node) time.Duration {
	backlog, _ := n.wal.From(n.eng.Applied(), 0)
	return c.cfg.PromoteCost + time.Duration(len(backlog))*n.spec.ApplyCost
}

// finishPromotion makes the elected node n the primary once it has replayed
// its backlog, if it still holds the lease by then.
func (c *Cluster) finishPromotion(n *Node, cost time.Duration) {
	epoch := n.epoch
	c.s.After(cost, c.onNode(n, func() {
		rest, _ := n.wal.From(n.eng.Applied(), 0)
		for _, r := range rest {
			n.eng.Apply(r)
		}
		if c.coord.epoch != epoch || c.pastLease(n) {
			// It was paused or down for so long that its turn is over.
			c.tracef(n.id, "is too late to become the primary of epoch %d", epoch)
			n.role = RoleReplica
			c.follow(n)
			return
		}
		n.role = RolePrimary
		c.tracef(n.id, "is primary for epoch %d, accepts writes from LSN %d", epoch, n.wal.End())
		c.startRenewals(n)
		c.reconnectChildren(n)
	}))
}

// openCommits lists the commits of node n that have no outcome yet.
func (c *Cluster) openCommits(n *Node) []*Commit {
	var out []*Commit
	for _, cm := range c.pending {
		if !cm.resolved && cm.Node == n.id {
			out = append(out, cm)
		}
	}
	return append(append(out, n.flushingC...), n.bufCommit...)
}

// follow points a node that is not the primary at the current one.
func (c *Cluster) follow(n *Node) {
	n.upstream = c.coord.holder
	if n.upstream == n.id {
		n.upstream = "" // its own lease lapsed and nobody was elected yet
	}
	if c.coord.epoch > n.epoch {
		n.epoch = c.coord.epoch
	}
	c.reconnect(n)
}

// reconnectChildren makes every node that streams from n shake hands again.
func (c *Cluster) reconnectChildren(n *Node) {
	for _, id := range c.order {
		if o := c.nodes[id]; o.upstream == n.id {
			c.reconnect(o)
		}
	}
}

// stepDown turns a deposed primary into a replica of the current one.
func (c *Cluster) stepDown(p *Node, newer uint64) {
	if p.role == RoleReplica {
		return
	}
	c.st.StepDowns++
	c.tracef(p.id, "steps down: epoch %d is newer than its %d", newer, p.epoch)
	open := c.openCommits(p)
	p.gen++
	p.buf, p.bufCommit, p.flushingC = nil, nil, nil
	p.flushing, p.applying, p.applyWait = false, false, false
	p.nextLSN = p.wal.End()
	p.role = RoleReplica
	p.senders = map[string]*sender{}
	c.follow(p)
	c.kickApply(p)
	for _, cm := range open {
		c.resolve(cm, ErrDeposed)
	}
}

func (c *Cluster) onRejected(p *Node, newer uint64) {
	if p.role == RolePrimary && newer > p.epoch {
		c.stepDown(p, newer)
	}
}

// span is a stretch of a timeline: epoch's records end after from, at to at
// the latest.
type span struct{ epoch, from, to uint64 }

// timeline lists the spans that lead to a record of epoch last ending at
// lsn, newest first. An epoch continues the WAL its first primary had when
// it was elected, so the history is a tree and this is the path to its root
// (a PostgreSQL timeline history file holds the same).
func (c *Cluster) timeline(lsn, last uint64) []span {
	var out []span
	for to := lsn; last > 0; {
		h := c.coord.history[last-1]
		out = append(out, span{epoch: h.Epoch, from: h.LSN, to: to})
		to, last = h.LSN, h.Parent
	}
	return out
}

// forkPoint compares WAL that ends at lsn with a record of epoch last with
// the current primary's timeline. It returns how far the two agree, and
// whether the WAL goes on after that point: then it has forked.
func (c *Cluster) forkPoint(lsn, last uint64) (uint64, bool) {
	if last == c.coord.epoch {
		return lsn, false
	}
	now := c.timeline(math.MaxUint64, c.coord.epoch)
	for _, mine := range c.timeline(lsn, last) {
		for _, s := range now {
			if s.epoch == mine.epoch {
				agree := min(mine.to, s.to)
				return agree, agree < lsn
			}
		}
	}
	return 0, lsn > 0
}

// epochAt is the epoch of the record that ends at lsn in n's WAL, also when
// the record itself is already gone.
func (c *Cluster) epochAt(n *Node, lsn uint64) uint64 {
	line := c.timeline(n.wal.End(), n.wal.LastEpoch())
	for _, s := range line {
		if s.from < lsn {
			return s.epoch
		}
	}
	return line[len(line)-1].epoch
}

// position is what a replica tells its upstream in the handshake.
type position struct {
	lsn, epoch       uint64 // the newest record it has received, and that record's epoch
	flushed, applied uint64
	start            uint64 // the oldest LSN it can rewind to
}

func (r *Node) position() position {
	p := position{lsn: r.wal.End(), epoch: r.wal.LastEpoch(), flushed: r.wal.End(), applied: r.eng.Applied(), start: r.wal.Start()}
	tail := r.buf
	if len(tail) == 0 && r.flushing {
		tail = r.flushingR
	}
	if len(tail) > 0 {
		p.lsn, p.epoch = tail[len(tail)-1].LSN, tail[len(tail)-1].Epoch
	}
	return p
}

// reconnect starts the handshake of replica r with its upstream.
func (c *Cluster) reconnect(r *Node) {
	if !r.up || r.role != RoleReplica || r.upstream == "" {
		return
	}
	r.connected = false
	r.hellos++
	up, pos, hello := c.nodes[r.upstream], r.position(), r.hellos
	c.send(r, up, 64, func() { c.onHello(up, r, pos, hello) })
}

// onHello: the upstream checks the replica's position and either starts
// streaming, asks it to rewind, or sends a snapshot.
func (c *Cluster) onHello(u, r *Node, pos position, hello uint64) {
	retry := func() {
		c.s.After(20*time.Millisecond, c.onNode(r, func() {
			if !r.connected && r.hellos == hello {
				c.reconnect(r)
			}
		}))
	}
	if u.role == RolePromoting || (u.role == RoleReplica && !u.connected) || r.upstream != u.id {
		retry()
		return
	}
	if _, forked := c.forkPoint(u.wal.End(), u.wal.LastEpoch()); forked {
		retry() // a relay that must rewind first
		return
	}
	if fork, forked := c.forkPoint(pos.lsn, pos.epoch); forked {
		if fork < pos.start {
			// The before images are gone too. It keeps what it has until
			// the snapshot is there.
			c.tracef(u.id, "%s must go back to LSN %d but its WAL starts at %d: snapshot", r.id, fork, pos.start)
			c.sendSnapshot(u, r)
			return
		}
		c.send(u, r, 64, func() { c.rewind(r, u) })
		return
	}
	if pos.lsn > u.wal.End() {
		retry() // ahead of a lagging relay
		return
	}
	if pos.lsn < u.wal.Start() {
		c.tracef(u.id, "%s asks for WAL from LSN %d but the WAL starts at %d: snapshot", r.id, pos.lsn, u.wal.Start())
		c.sendSnapshot(u, r)
		return
	}
	if pos.lsn < u.wal.End() {
		c.st.CatchupsWAL++
		c.st.CatchupWALBytes += u.wal.End() - pos.lsn
		c.tracef(u.id, "%s reconnects at LSN %d: streams %d bytes of WAL to catch up", r.id, pos.lsn, u.wal.End()-pos.lsn)
	}
	u.senders[r.id] = &sender{sent: pos.lsn}
	c.send(u, r, 64, func() {
		if r.upstream == u.id && r.role == RoleReplica && r.hellos == hello {
			r.connected = true
			if u.epoch > r.epoch {
				r.epoch = u.epoch
			}
		}
	})
	c.ship(u)
	c.onAck(u, r.id, pos.flushed, pos.applied) // only what is on its disk counts, not what it has received
}

// rewind undoes r's WAL after the fork using the before images, then
// reconnects. Acknowledged writes in the undone tail are lost.
func (c *Cluster) rewind(r, from *Node) {
	if r.role != RoleReplica || r.upstream != from.id {
		return
	}
	// Look again: the message may be old, and undoing records that are on
	// the timeline could take a quorum write off a node that acknowledged it.
	pos := r.position()
	fork, forked := c.forkPoint(pos.lsn, pos.epoch)
	if !forked || fork < pos.start {
		c.reconnect(r)
		return
	}
	r.gen++
	r.buf, r.bufCommit = nil, nil
	r.flushing, r.applying, r.applyWait = false, false, false
	cut := r.wal.TruncateAfter(fork)
	acked := 0
	for i := len(cut) - 1; i >= 0; i-- {
		if cut[i].LSN <= r.eng.Applied() {
			r.eng.Undo(cut[i])
		}
		if cut[i].Acked {
			acked++
		}
	}
	r.nextLSN = r.wal.End()
	c.st.Rewinds++
	c.st.RewoundRecords += len(cut)
	c.st.RewoundAcked += acked
	c.tracef(r.id, "rewinds %d record(s) after LSN %d (%d had been acknowledged to clients: lost)", len(cut), fork, acked)
	r.senders = map[string]*sender{}
	c.reconnect(r)
	c.reconnectChildren(r) // they may have the same forked records
	c.kickApply(r)
}

// sendSnapshot ships a copy of u's engine to r (a base backup). The WAL
// after the snapshot's LSN stays pinned on u until r has caught up from it,
// crashes or is cut off.
func (c *Cluster) sendSnapshot(u, r *Node) {
	snap := u.eng.Snapshot()
	u.senders[r.id] = &sender{blocked: true, sent: snap.LSN} // no ack yet: r has none of it until it is installed
	size := snap.Bytes + 4096
	base := c.epochAt(u, snap.LSN)
	from := u.id
	at := c.send(u, r, size, func() {
		if r.role != RoleReplica || r.upstream != from {
			return
		}
		pos := r.position()
		_, forked := c.forkPoint(pos.lsn, pos.epoch)
		if _, old := c.forkPoint(snap.LSN, base); old || (!forked && snap.LSN <= pos.flushed) {
			c.reconnect(r) // it took too long: r has newer data, or the snapshot itself has forked
			return
		}
		r.gen++
		r.buf, r.bufCommit = nil, nil
		r.flushing, r.applying, r.applyWait = false, false, false
		r.eng.Restore(snap)
		r.wal.Reset(snap.LSN)
		r.wal.before = base
		r.nextLSN = snap.LSN
		c.st.CatchupsSnapshot++
		c.st.SnapshotBytes += size
		c.tracef(r.id, "installs a %d-byte snapshot at LSN %d, then streams the WAL after it", size, snap.LSN)
		r.senders = map[string]*sender{}
		c.reconnect(r)
		c.reconnectChildren(r)
	})
	if !at.IsZero() {
		c.tracef(u.id, "sends %s a snapshot at LSN %d (%d bytes), arriving at %.1f ms", r.id, snap.LSN, size, c.ms(at))
	}
}

// dropSnapshots ends every snapshot on its way to or from id: the
// connection is gone, so nobody may keep WAL for it any longer.
func (c *Cluster) dropSnapshots(id string) {
	for _, n := range c.nodes {
		for to, s := range n.senders {
			if s.blocked && (to == id || n.id == id) {
				delete(n.senders, to)
			}
		}
	}
}

// ---------------------------------------------------------------------------
// Failure injection.

// Crash stops node id: its WAL and data on disk survive, anything not yet
// flushed is lost, and commits waiting on it get an unknown outcome.
func (c *Cluster) Crash(id string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[id]
	if n == nil {
		return ErrUnknownNode
	}
	if !n.up {
		return nil
	}
	open := c.openCommits(n)
	n.up = false
	n.gen++
	n.incarnation++ // what it had not finished sending is lost with it
	n.buf, n.bufCommit, n.flushingC = nil, nil, nil
	n.flushing, n.applying, n.applyWait, n.degraded = false, false, false, false
	n.nextLSN = n.wal.End()
	n.senders = map[string]*sender{}
	n.connected = false
	c.dropSnapshots(id)
	c.tracef(id, "crashes (WAL flushed to LSN %d survives on disk)", n.wal.End())
	for _, cm := range open {
		c.resolve(cm, ErrConnectionLost)
	}
	c.poke()
	return nil
}

// Restart brings a crashed node back. A primary whose lease is still valid
// carries on (one that was still being promoted replays its backlog first);
// one that lost the lease rejoins as a replica (rewinding if it forked); a
// replica reconnects and catches up. The nodes that streamed from it shake
// hands with it again.
func (c *Cluster) Restart(id string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[id]
	if n == nil {
		return ErrUnknownNode
	}
	if n.up {
		return nil
	}
	n.up = true
	n.gen++
	defer c.poke()
	if n.role != RoleReplica && c.coord.holder == n.id && c.coord.epoch == n.epoch && c.s.Now().Before(c.coord.expires) {
		if n.role == RolePromoting {
			c.tracef(id, "restarts in the middle of its promotion: replays its backlog first")
			c.finishPromotion(n, c.promoteCost(n))
			return nil
		}
		c.tracef(id, "restarts and still holds the lease: carries on as primary")
		c.startRenewals(n)
		c.reconnectChildren(n)
		return nil
	}
	if n.role != RoleReplica {
		c.tracef(id, "restarts; epoch %d belongs to %s: rejoins as a replica", c.coord.epoch, c.coord.holder)
		n.role = RoleReplica
		c.follow(n)
	} else {
		c.tracef(id, "restarts as a replica at LSN %d", n.wal.End())
		c.reconnect(n)
	}
	c.reconnectChildren(n)
	c.kickApply(n)
	return nil
}

// Pause freezes node id for d (a long GC pause or a stalled VM): it
// processes nothing, and messages to it wait.
func (c *Cluster) Pause(id string, d time.Duration) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[id]
	if n == nil {
		return ErrUnknownNode
	}
	n.pauseTill = c.s.Now().Add(d)
	c.tracef(id, "pauses for %v", d)
	return nil
}

// Partition cuts node id off from every other node and the coordinator
// (clients can still reach it, which is how a split brain starts).
func (c *Cluster) Partition(id string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.nodes[id] == nil {
		return ErrUnknownNode
	}
	others := []string{coordID}
	for _, o := range c.order {
		if o != id {
			others = append(others, o)
		}
	}
	c.net.partition(id, others)
	c.dropSnapshots(id)
	c.tracef(id, "is cut off from the other nodes and the coordinator")
	return nil
}

// Heal removes every partition; replicas reconnect, and a deposed primary
// learns about the new epoch at its next lease renewal.
func (c *Cluster) Heal() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.net.heal()
	c.tracef(coordID, "network healed")
	for _, id := range c.order {
		if n := c.nodes[id]; n.up && n.role == RoleReplica {
			c.reconnect(n)
		}
	}
	c.poke()
}
