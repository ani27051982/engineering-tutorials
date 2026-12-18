// Failover, fencing and catch-up.
//
// Leadership is a lease in a coordination service (the role etcd, ZooKeeper
// or Consul plays for Patroni, Orchestrator or Stolon). The primary renews
// it every LeaseTTL/3. When renewals stop (the primary crashed, paused or
// was cut off), the lease runs out and the coordinator promotes the
// reachable replica with the most WAL, with a new epoch (term, timeline).
//
// Fencing has two parts, so the old primary cannot cause a split brain:
//
//   - Self-fencing by lease: a primary refuses writes LeaseMargin before
//     its lease ends by its own clock, so it has stopped before anyone else
//     can be granted the lease.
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
	"sort"
	"time"
)

// EpochStart records where an epoch's WAL begins (a timeline history entry).
type EpochStart struct {
	Epoch uint64    `json:"epoch"`
	LSN   uint64    `json:"lsn"` // the new primary's WAL end when it was elected: the fork point
	Node  string    `json:"node"`
	At    time.Time `json:"-"`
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
// newest watch acts, so a promotion never leaves two watches running.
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
		if c.cfg.ManualFailover || !c.elect("lease of "+c.coord.holder+" expired") {
			c.s.After(c.cfg.LeaseTTL/3, check)
		}
	}
	c.s.At(c.coord.expires, check)
}

// elect promotes the best reachable replica. It returns false if none is.
func (c *Cluster) elect(reason string) bool {
	var cands []*Node
	old := c.coord.holder
	for _, id := range c.order {
		n := c.nodes[id]
		if id != old && n.up && n.role == RoleReplica && c.net.reachable(id, coordID) && !c.s.Now().Before(n.pauseTill) {
			cands = append(cands, n)
		}
	}
	if len(cands) == 0 {
		c.tracef(coordID, "%s, but no replica is reachable: no primary", reason)
		return false
	}
	sort.SliceStable(cands, func(i, j int) bool {
		a, b := cands[i], cands[j]
		if a.wal.End() != b.wal.End() {
			return a.wal.End() > b.wal.End() // most WAL first: loses the least
		}
		da, db := a.upstream == old, b.upstream == old
		if da != db {
			return da
		}
		return false
	})
	c.promote(cands[0], reason)
	return true
}

// Promote makes replica id the primary now (a planned switchover, or a
// manual failover with ManualFailover set).
func (c *Cluster) Promote(id string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := c.nodes[id]
	if n == nil {
		return ErrUnknownNode
	}
	if !n.up || n.role != RoleReplica {
		return ErrNodeDown
	}
	c.promote(n, "manual promotion")
	return nil
}

func (c *Cluster) promote(n *Node, reason string) {
	now := c.s.Now()
	old := c.coord.holder
	epoch := c.coord.epoch + 1
	// Stop receiving: anything not yet flushed is not durable here.
	n.gen++
	n.buf = nil
	n.flushing, n.applying, n.applyWait = false, false, false
	n.nextLSN = n.wal.End()
	fork := n.wal.End()
	c.coord.holder, c.coord.epoch = n.id, epoch
	c.coord.history = append(c.coord.history, EpochStart{Epoch: epoch, LSN: fork, Node: n.id, At: now})
	c.st.Failovers++
	n.role, n.upstream, n.connected, n.epoch = RolePromoting, "", false, epoch
	n.senders = map[string]*sender{}
	backlog, _ := n.wal.From(n.eng.Applied(), 0)
	cost := c.cfg.PromoteCost + time.Duration(len(backlog))*n.spec.ApplyCost
	c.coord.expires = now.Add(cost + c.cfg.LeaseTTL)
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
			if o.id != old && o.up {
				o.epoch = epoch
				o.connected = false
			}
		}
	}
	if o := c.nodes[old]; o != nil && o != n {
		o.upstream = n.id
	}
	c.s.After(cost, c.onNode(n, func() {
		rest, _ := n.wal.From(n.eng.Applied(), 0)
		for _, r := range rest {
			n.eng.Apply(r)
		}
		n.role = RolePrimary
		n.leaseTill = c.s.Now().Add(c.cfg.LeaseTTL - c.cfg.LeaseMargin)
		c.coord.expires = c.s.Now().Add(c.cfg.LeaseTTL)
		c.tracef(n.id, "is primary for epoch %d, accepts writes from LSN %d", epoch, n.wal.End())
		c.startRenewals(n)
		c.watchLease()
		for _, id := range c.order {
			if o := c.nodes[id]; o != n && o.up && o.role == RoleReplica && o.upstream == n.id {
				c.reconnect(o)
			}
		}
	}))
}

// stepDown turns a deposed primary into a replica of the current one.
func (c *Cluster) stepDown(p *Node, newer uint64) {
	if p.role == RoleReplica {
		return
	}
	c.st.StepDowns++
	c.tracef(p.id, "steps down: epoch %d is newer than its %d", newer, p.epoch)
	for _, cm := range c.pending {
		if !cm.resolved && cm.Node == p.id {
			c.resolve(cm, ErrDeposed)
		}
	}
	for _, cm := range append(p.flushingC, p.bufCommit...) {
		c.resolve(cm, ErrDeposed)
	}
	p.flushingC = nil
	p.gen++
	p.buf, p.bufCommit = nil, nil
	p.flushing, p.applying, p.applyWait = false, false, false
	p.nextLSN = p.wal.End()
	p.role = RoleReplica
	p.upstream = c.coord.holder
	p.senders = map[string]*sender{}
	if newer > p.epoch {
		p.epoch = newer
	}
	c.reconnect(p)
}

func (c *Cluster) onRejected(p *Node, newer uint64) {
	if p.role == RolePrimary && newer > p.epoch {
		c.stepDown(p, newer)
	}
}

// lastEpoch is the epoch of the newest record a node has.
func (c *Cluster) lastEpoch(n *Node) uint64 {
	if r, ok := n.wal.At(n.wal.End()); ok {
		return r.Epoch
	}
	return n.baseEpoch
}

// epochAt is the epoch in which the byte just before lsn was written.
func (c *Cluster) epochAt(lsn uint64) uint64 {
	e := c.coord.history[0].Epoch
	for _, h := range c.coord.history {
		if h.LSN < lsn {
			e = h.Epoch
		}
	}
	return e
}

// forkPoint reports whether WAL ending at lsn written in epoch last has
// diverged from the timeline, and where to rewind to.
func (c *Cluster) forkPoint(lsn, last uint64) (uint64, bool) {
	for _, h := range c.coord.history {
		if h.Epoch > last {
			return h.LSN, lsn > h.LSN
		}
	}
	return 0, false
}

// reconnect starts the handshake of replica r with its upstream.
func (c *Cluster) reconnect(r *Node) {
	if !r.up || r.role != RoleReplica || r.upstream == "" {
		return
	}
	r.connected = false
	up := c.nodes[r.upstream]
	lsn, last, id := r.nextLSN, c.lastEpoch(r), r.id
	if len(r.buf) == 0 && !r.flushing {
		lsn = r.wal.End()
	}
	c.send(r, up, 64, func() { c.onHello(up, id, lsn, last) })
}

// onHello: the upstream checks the replica's position and either starts
// streaming, asks it to rewind, or sends a snapshot.
func (c *Cluster) onHello(u *Node, rid string, lsn, last uint64) {
	r := c.nodes[rid]
	if u.role == RolePromoting || (u.role == RoleReplica && !u.connected) || r.upstream != u.id {
		c.s.After(20*time.Millisecond, c.onNode(r, func() {
			if !r.connected {
				c.reconnect(r)
			}
		}))
		return
	}
	if fork, diverged := c.forkPoint(lsn, last); diverged {
		c.send(u, r, 64, func() { c.rewind(r, fork) })
		return
	}
	if lsn > u.wal.End() {
		// Ahead of a lagging relay: try again shortly.
		c.s.After(20*time.Millisecond, c.onNode(r, func() {
			if !r.connected {
				c.reconnect(r)
			}
		}))
		return
	}
	if s := u.senders[rid]; s != nil && s.blocked {
		s.blocked = false
	}
	if lsn < u.wal.Start() {
		c.tracef(u.id, "%s asks for WAL from LSN %d but the WAL starts at %d: snapshot", rid, lsn, u.wal.Start())
		c.sendSnapshot(u, r)
		return
	}
	if lsn < u.wal.End() {
		c.st.CatchupsWAL++
		c.st.CatchupWALBytes += u.wal.End() - lsn
		c.tracef(u.id, "%s reconnects at LSN %d: streams %d bytes of WAL to catch up", rid, lsn, u.wal.End()-lsn)
	}
	u.senders[rid] = &sender{sent: lsn, flushAck: lsn, applyAck: lsn}
	c.send(u, r, 64, func() {
		if r.upstream == u.id && r.role == RoleReplica {
			r.connected = true
			if u.epoch > r.epoch {
				r.epoch = u.epoch
			}
		}
	})
	c.ship(u)
}

// rewind undoes r's WAL after fork using the before images, then
// reconnects. Acknowledged writes in the undone tail are lost.
func (c *Cluster) rewind(r *Node, fork uint64) {
	if r.role != RoleReplica {
		return
	}
	r.gen++
	r.buf, r.bufCommit = nil, nil
	r.flushing, r.applying, r.applyWait = false, false, false
	if fork < r.wal.Start() {
		// The before images are gone too: start over from a snapshot.
		c.tracef(r.id, "cannot rewind to LSN %d (WAL starts at %d): needs a snapshot", fork, r.wal.Start())
		r.wal.Reset(0)
		r.nextLSN = 0
		r.baseEpoch = c.coord.history[0].Epoch
		r.eng.Restore(Snapshot{Data: map[string]Version{}})
		c.reconnect(r)
		return
	}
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
	if r.eng.Applied() > fork {
		r.eng.applied = fork
	}
	r.nextLSN = r.wal.End()
	c.st.Rewinds++
	c.st.RewoundRecords += len(cut)
	c.st.RewoundAcked += acked
	c.tracef(r.id, "rewinds %d record(s) after LSN %d (%d had been acknowledged to clients: lost)", len(cut), fork, acked)
	c.reconnect(r)
}

// sendSnapshot ships a copy of u's engine to r (a base backup). The WAL
// after the snapshot's LSN stays pinned on u until r has caught up from it.
func (c *Cluster) sendSnapshot(u, r *Node) {
	snap := u.eng.Snapshot()
	s := u.senders[r.id]
	if s == nil {
		s = &sender{}
		u.senders[r.id] = s
	}
	s.blocked, s.sent, s.flushAck, s.applyAck = true, snap.LSN, snap.LSN, snap.LSN
	size := snap.Bytes + 4096
	base := c.epochAt(snap.LSN)
	from := u.id
	at := c.send(u, r, size, func() {
		if r.role != RoleReplica || r.upstream != from {
			return
		}
		r.gen++
		r.buf, r.bufCommit = nil, nil
		r.flushing, r.applying, r.applyWait = false, false, false
		r.eng.Restore(snap)
		r.wal.Reset(snap.LSN)
		r.nextLSN = snap.LSN
		r.baseEpoch = base
		c.st.CatchupsSnapshot++
		c.st.SnapshotBytes += size
		c.tracef(r.id, "installs a %d-byte snapshot at LSN %d, then streams the WAL after it", size, snap.LSN)
		c.reconnect(r)
	})
	if !at.IsZero() {
		c.tracef(u.id, "sends %s a snapshot at LSN %d (%d bytes), arriving at %.1f ms", r.id, snap.LSN, size, c.ms(at))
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
	n.up = false
	n.gen++
	n.incarnation++ // what it had not finished sending is lost with it
	for _, cm := range append(n.flushingC, n.bufCommit...) {
		c.resolve(cm, ErrConnectionLost)
	}
	n.flushingC = nil
	for _, cm := range c.pending {
		if !cm.resolved && cm.Node == id {
			c.resolve(cm, ErrConnectionLost)
		}
	}
	n.buf, n.bufCommit = nil, nil
	n.flushing, n.applying, n.applyWait = false, false, false
	n.nextLSN = n.wal.End()
	n.senders = map[string]*sender{}
	n.connected = false
	c.tracef(id, "crashes (WAL flushed to LSN %d survives on disk)", n.wal.End())
	c.poke()
	return nil
}

// Restart brings a crashed node back. A primary whose lease is still valid
// carries on; one that lost the lease rejoins as a replica (rewinding if it
// forked); a replica reconnects and catches up.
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
	now := c.s.Now()
	if n.role != RoleReplica {
		if c.coord.holder == n.id && c.coord.epoch == n.epoch && now.Before(c.coord.expires) {
			n.role = RolePrimary
			c.tracef(id, "restarts and still holds the lease: carries on as primary")
			c.startRenewals(n)
			for _, oid := range c.order {
				if o := c.nodes[oid]; o.up && o.upstream == n.id {
					c.reconnect(o)
				}
			}
			return nil
		}
		c.tracef(id, "restarts; epoch %d belongs to %s: rejoins as a replica", c.coord.epoch, c.coord.holder)
		n.role = RoleReplica
		n.upstream = c.coord.holder
		if c.coord.epoch > n.epoch {
			n.epoch = c.coord.epoch
		}
	} else {
		c.tracef(id, "restarts as a replica at LSN %d", n.wal.End())
	}
	c.reconnect(n)
	c.kickApply(n)
	c.poke()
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
