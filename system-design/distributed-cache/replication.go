// Server-side replication for the cluster mode: a cluster map with an
// epoch, primary-only writes replicated synchronously or asynchronously to
// the other owners of a key, leases and epoch fencing so a deposed primary
// cannot accept writes, and the hand-off that warms a joining node.
//
// The first examples of this lesson replicate on the client (it writes
// every replica itself, like memcached client libraries). The cluster mode
// replicates on the server, like Redis: the client writes to the primary
// only, and the primary forwards the write to its replicas.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"fmt"
	"sort"
	"sync"
	"time"
)

// Errors of the cluster mode. The client reacts to each differently: the
// first three mean "my routing is out of date, refresh the map and retry".
var (
	// ErrStaleEpoch: the request (or a replication batch) carries an older
	// cluster epoch than the node knows.
	ErrStaleEpoch = errors.New("dcache: stale cluster epoch")
	// ErrNotPrimary: the node is not the primary of the key in its map.
	ErrNotPrimary = errors.New("dcache: not the primary for this key")
	// ErrLeaseExpired: the node is the primary but its lease from the
	// coordinator ran out, so it may already have been replaced.
	ErrLeaseExpired = errors.New("dcache: primary lease expired")
	// ErrFenced: a replica rejected this primary's write because it has
	// seen a newer epoch; the primary has stepped down.
	ErrFenced = errors.New("dcache: fenced by a newer epoch")
	// ErrReplicaUnavailable: synchronous replication could not reach a
	// replica, so the write is not on every owner. The primary applied it.
	ErrReplicaUnavailable = errors.New("dcache: replica unavailable for a synchronous write")
)

// ReplicationMode says when a primary acknowledges a write.
type ReplicationMode int

const (
	// Async acknowledges after the primary applied the write; replicas get
	// it with the next flush. Fast, but a primary that crashes before the
	// flush loses the write, and the promoted replica serves the old value.
	Async ReplicationMode = iota
	// Sync acknowledges only after every replica applied the write. No
	// loss on failover, at the cost of a replica round trip on every write
	// and failed writes while a replica is down but not yet removed.
	Sync
)

// String implements fmt.Stringer.
func (m ReplicationMode) String() string {
	if m == Sync {
		return "sync"
	}
	return "async"
}

// ClusterMap is the configuration a Coordinator publishes: who owns keys,
// with which replication factor, under which epoch. Every change makes a
// new map with a higher Epoch; a node or client holding an older map knows
// it is out of date the moment it meets a newer epoch.
type ClusterMap struct {
	Epoch       uint64          `json:"epoch"`
	Members     []string        `json:"members"`
	Replication int             `json:"replication"`
	VNodes      int             `json:"vnodes"`
	Mode        ReplicationMode `json:"mode"`
	// Addrs maps member names to base URLs when the cluster runs over
	// HTTP; nodes and clients use it to reach members they were not
	// given in process.
	Addrs map[string]string `json:"addrs,omitempty"`
	// Joined is the epoch at which each member last joined. A node that
	// sees it was (re)added after the last map it knew must have been
	// removed in between, so it empties itself before serving again.
	Joined map[string]uint64 `json:"joined,omitempty"`
}

// routing is a ClusterMap with its ring built once.
type routing struct {
	m    ClusterMap
	ring *ring
}

func newRouting(m ClusterMap) *routing {
	if m.Replication < 1 {
		m.Replication = 1
	}
	if m.VNodes < 1 {
		m.VNodes = 160
	}
	members := append([]string(nil), m.Members...)
	sort.Strings(members)
	m.Members = members
	return &routing{m: m, ring: newRing(m.VNodes, members)}
}

func (r *routing) owners(key string) []string { return r.ring.replicas(key, r.m.Replication) }

func (r *routing) isMember(name string) bool {
	for _, m := range r.m.Members {
		if m == name {
			return true
		}
	}
	return false
}

// Owners returns the owners of key under this map, primary first.
func (m ClusterMap) Owners(key string) []string { return newRouting(m).owners(key) }

// ReplOp is one replicated write: the entry exactly as the primary stored
// it (value or tombstone, version, absolute expiry).
type ReplOp struct {
	Key   string `json:"key"`
	Entry Entry  `json:"entry"`
}

// Replicator receives replicated writes. *Node implements it in process
// and *HTTPNode over HTTP (POST /cluster/replicate).
type Replicator interface {
	Replicate(epoch uint64, ops []ReplOp) error
}

// ReplicationStats counts what a node did in the cluster mode.
type ReplicationStats struct {
	Epoch uint64 `json:"epoch"`
	// ClusterWrites counts primary writes accepted (sets and deletes).
	ClusterWrites int `json:"cluster_writes"`
	// Rejected writes, by reason.
	StaleEpoch   int `json:"stale_epoch"`
	NotPrimary   int `json:"not_primary"`
	LeaseExpired int `json:"lease_expired"`
	Fenced       int `json:"fenced"`
	// ReplicaUnavailable counts synchronous writes a replica missed.
	ReplicaUnavailable int `json:"replica_unavailable"`
	// OpsShipped and OpsReceived count replicated entries sent and applied.
	OpsShipped  int `json:"ops_shipped"`
	OpsReceived int `json:"ops_received"`
	// ReplicationRejected counts incoming batches refused for a stale epoch.
	ReplicationRejected int `json:"replication_rejected"`
	// Outbox is how many async ops wait to be shipped (replication lag);
	// OutboxDropped counts ops dropped because the outbox was full.
	Outbox        int `json:"outbox"`
	OutboxDropped int `json:"outbox_dropped"`
	// HandedOff counts entries streamed to a joining node.
	HandedOff int `json:"handed_off"`
	// Wiped counts times the node emptied itself after leaving the map.
	Wiped int `json:"wiped"`
}

// OutboxLimit bounds each peer's async queue, like Redis's replication
// backlog: a replica that falls further behind must be resynchronised.
const OutboxLimit = 100_000

// clusterState is a node's view of the cluster. Its zero value means the
// node is not in cluster mode, and cluster writes are refused.
type clusterState struct {
	mu         sync.Mutex
	route      *routing
	leaseUntil time.Time
	noFencing  bool
	peers      map[string]Replicator // registered in process
	httpPeers  map[string]*HTTPNode  // built from ClusterMap.Addrs
	outbox     map[string][]ReplOp
	stats      ReplicationStats
}

// ClusterNodeConfig puts a node in cluster mode.
type ClusterNodeConfig struct {
	// Peers reaches the other nodes in process. Over HTTP, leave it empty
	// and put the addresses in the ClusterMap instead.
	Peers map[string]Replicator
	// DisableFencing turns off the lease and epoch checks on writes. Only
	// for demonstrating the split brain they prevent.
	DisableFencing bool
}

// ConfigureCluster puts the node in cluster mode. It accepts cluster
// writes only after the coordinator has sent it a map (ApplyMap).
func (n *Node) ConfigureCluster(cfg ClusterNodeConfig) {
	cs := &n.cluster
	cs.mu.Lock()
	defer cs.mu.Unlock()
	cs.peers = map[string]Replicator{}
	for k, v := range cfg.Peers {
		cs.peers[k] = v
	}
	cs.noFencing = cfg.DisableFencing
	if cs.outbox == nil {
		cs.outbox = map[string][]ReplOp{}
	}
}

// AddPeer registers how to reach another node in process.
func (n *Node) AddPeer(name string, r Replicator) {
	cs := &n.cluster
	cs.mu.Lock()
	defer cs.mu.Unlock()
	if cs.peers == nil {
		cs.peers = map[string]Replicator{}
	}
	cs.peers[name] = r
}

func (cs *clusterState) peer(name string) Replicator {
	if p, ok := cs.peers[name]; ok {
		return p
	}
	if cs.route == nil || cs.route.m.Addrs[name] == "" {
		return nil
	}
	if cs.httpPeers == nil {
		cs.httpPeers = map[string]*HTTPNode{}
	}
	h, ok := cs.httpPeers[name]
	if !ok {
		h = NewHTTPNode(cs.route.m.Addrs[name], nil)
		cs.httpPeers[name] = h
	}
	return h
}

// ApplyMap installs a cluster map from the coordinator and renews the
// node's lease for leaseFor (measured on the node's own clock, so clock
// offsets between machines do not matter; only drift during the lease
// does). An older map is refused with ErrStaleEpoch.
//
// A node that is not a member of the new map steps down and empties its
// store: it was removed (for example declared dead during a partition) and
// its data may be older than what the promoted replica has served since.
func (n *Node) ApplyMap(m ClusterMap, leaseFor time.Duration) error {
	if n.down.Load() {
		return ErrNodeDown
	}
	cs := &n.cluster
	cs.mu.Lock()
	if cs.route != nil && m.Epoch < cs.route.m.Epoch {
		cs.mu.Unlock()
		return fmt.Errorf("%w: map %d older than %d", ErrStaleEpoch, m.Epoch, cs.route.m.Epoch)
	}
	newer := cs.route == nil || m.Epoch > cs.route.m.Epoch
	prevEpoch := uint64(0)
	if cs.route != nil {
		prevEpoch = cs.route.m.Epoch
	}
	if newer {
		cs.route = newRouting(m)
		cs.stats.Epoch = m.Epoch
	}
	member := cs.route.isMember(n.Name)
	// Removed, or re-added after a removal this node never heard of:
	// whatever it holds may be older than what others served since.
	wipe := newer && (!member || (prevEpoch > 0 && m.Joined[n.Name] > prevEpoch))
	if member {
		cs.leaseUntil = n.store.clock.Now().Add(leaseFor)
	} else {
		cs.leaseUntil = time.Time{}
	}
	if wipe {
		cs.outbox = map[string][]ReplOp{}
		cs.stats.Outbox = 0
		cs.stats.Wiped++
	}
	cs.mu.Unlock()
	if wipe {
		n.store.Wipe()
	}
	return nil
}

// Map returns the node's current cluster map (zero Epoch if it has none).
func (n *Node) Map() ClusterMap {
	cs := &n.cluster
	cs.mu.Lock()
	defer cs.mu.Unlock()
	if cs.route == nil {
		return ClusterMap{}
	}
	return cs.route.m
}

// ReplStats returns a snapshot of the cluster-mode counters.
func (n *Node) ReplStats() ReplicationStats {
	cs := &n.cluster
	cs.mu.Lock()
	defer cs.mu.Unlock()
	return cs.stats
}

// ClusterSet writes key as the primary in cluster mode; see clusterWrite.
func (n *Node) ClusterSet(key, value string, version uint64, ttl time.Duration, epoch uint64) error {
	e := Entry{Value: value, Version: version}
	if ttl > 0 {
		e.ExpiresAt = n.store.clock.Now().Add(ttl)
	}
	return n.clusterWrite(key, e, epoch)
}

// ClusterDelete writes a tombstone as the primary in cluster mode.
func (n *Node) ClusterDelete(key string, version uint64, epoch uint64) error {
	e := Entry{Version: version, Deleted: true, ExpiresAt: n.store.clock.Now().Add(n.tombstoneTTL)}
	return n.clusterWrite(key, e, epoch)
}

// clusterWrite is the primary's write path:
//
//  1. the request's epoch must equal the node's (older: the client must
//     refresh; newer: this node missed a map change and may have been
//     replaced, so it refuses until the coordinator reaches it);
//  2. the node must hold a valid lease (fencing: a primary cut off from
//     the coordinator stops accepting writes before the coordinator's
//     failure detector can declare it dead and promote a replica);
//  3. the node must be the key's primary in its map;
//  4. apply locally, then replicate: Sync waits for every replica, Async
//     queues the write for the next FlushReplication.
//
// A stale version (an older write arriving late) is not an error: the
// node already holds something newer, so the write is simply dropped.
func (n *Node) clusterWrite(key string, e Entry, epoch uint64) error {
	if n.down.Load() {
		return ErrNodeDown
	}
	cs := &n.cluster
	cs.mu.Lock()
	reject := func(counter *int, err error) error {
		*counter++
		cs.mu.Unlock()
		n.countOp("cluster_write", errorLabel(err))
		return err
	}
	switch {
	case cs.route == nil:
		return reject(&cs.stats.NotPrimary, fmt.Errorf("%w: node has no cluster map", ErrNotPrimary))
	case epoch < cs.route.m.Epoch:
		return reject(&cs.stats.StaleEpoch, fmt.Errorf("%w: request epoch %d, node epoch %d", ErrStaleEpoch, epoch, cs.route.m.Epoch))
	case epoch > cs.route.m.Epoch:
		return reject(&cs.stats.NotPrimary, fmt.Errorf("%w: node epoch %d is behind request epoch %d", ErrNotPrimary, cs.route.m.Epoch, epoch))
	case !cs.noFencing && !n.store.clock.Now().Before(cs.leaseUntil):
		return reject(&cs.stats.LeaseExpired, ErrLeaseExpired)
	}
	owners := cs.route.owners(key)
	if len(owners) == 0 || owners[0] != n.Name {
		return reject(&cs.stats.NotPrimary, ErrNotPrimary)
	}
	mode := cs.route.m.Mode
	type target struct {
		name string
		r    Replicator
	}
	var replicas []target
	for _, o := range owners[1:] {
		replicas = append(replicas, target{o, cs.peer(o)})
	}
	cs.stats.ClusterWrites++
	cs.mu.Unlock()

	if err := n.store.Apply(key, e); err != nil {
		if errors.Is(err, ErrStaleVersion) {
			n.countOp("cluster_write", "stale")
			return nil
		}
		n.countOp("cluster_write", errorLabel(err))
		return err
	}
	op := ReplOp{Key: key, Entry: e}
	if mode == Async {
		cs.mu.Lock()
		for _, r := range replicas {
			cs.enqueue(r.name, op)
		}
		cs.mu.Unlock()
		n.countOp("cluster_write", "ok")
		return nil
	}
	var failed error
	for _, r := range replicas {
		var err error
		if r.r == nil {
			err = fmt.Errorf("%w: no route to %s", ErrNodeDown, r.name)
		} else {
			err = r.r.Replicate(epoch, []ReplOp{op})
		}
		cs.mu.Lock()
		switch {
		case err == nil:
			cs.stats.OpsShipped++
		case errors.Is(err, ErrStaleEpoch):
			// A replica knows a newer map: this node has been replaced.
			// Stop acting as primary until the coordinator reaches it.
			cs.stats.Fenced++
			cs.leaseUntil = time.Time{}
			cs.mu.Unlock()
			n.countOp("cluster_write", "fenced")
			return fmt.Errorf("%w: %v", ErrFenced, err)
		default:
			cs.stats.ReplicaUnavailable++
			failed = fmt.Errorf("%w: %s: %v", ErrReplicaUnavailable, r.name, err)
		}
		cs.mu.Unlock()
	}
	if failed != nil {
		n.countOp("cluster_write", "replica_unavailable")
		return failed
	}
	n.countOp("cluster_write", "ok")
	return nil
}

func (cs *clusterState) enqueue(peer string, op ReplOp) {
	if cs.outbox == nil {
		cs.outbox = map[string][]ReplOp{}
	}
	q := cs.outbox[peer]
	if len(q) >= OutboxLimit {
		q = q[1:]
		cs.stats.OutboxDropped++
		cs.stats.Outbox--
	}
	cs.outbox[peer] = append(q, op)
	cs.stats.Outbox++
}

// FlushReplication ships every queued async write to its replica, one
// batch per peer, and returns how many ops were delivered. A batch that
// fails stays queued for the next flush (ops are versioned, so sending one
// twice is harmless). A batch refused for a stale epoch means this node
// was replaced: the queue is dropped and the lease cleared.
//
// A real node flushes continuously from a background loop
// (StartReplicationLoop); the simulation and the tests call it on a
// virtual clock to control exactly what a crash loses.
func (n *Node) FlushReplication() int {
	if n.down.Load() {
		return 0
	}
	cs := &n.cluster
	cs.mu.Lock()
	names := make([]string, 0, len(cs.outbox))
	for p, q := range cs.outbox {
		if len(q) > 0 {
			names = append(names, p)
		}
	}
	sort.Strings(names)
	epoch := uint64(0)
	if cs.route != nil {
		epoch = cs.route.m.Epoch
	}
	cs.mu.Unlock()
	shipped := 0
	for _, p := range names {
		cs.mu.Lock()
		batch := cs.outbox[p]
		r := cs.peer(p)
		cs.mu.Unlock()
		if r == nil || len(batch) == 0 {
			continue
		}
		err := r.Replicate(epoch, batch)
		cs.mu.Lock()
		switch {
		case err == nil:
			// Remove what was sent; writes queued meanwhile stay.
			cs.outbox[p] = cs.outbox[p][len(batch):]
			cs.stats.Outbox -= len(batch)
			cs.stats.OpsShipped += len(batch)
			shipped += len(batch)
		case errors.Is(err, ErrStaleEpoch):
			cs.stats.Fenced++
			cs.leaseUntil = time.Time{}
			for _, q := range cs.outbox {
				cs.stats.Outbox -= len(q)
			}
			cs.outbox = map[string][]ReplOp{}
		}
		cs.mu.Unlock()
	}
	return shipped
}

// StartReplicationLoop flushes the async outbox every interval on the
// wall clock until the returned stop function is called.
func (n *Node) StartReplicationLoop(interval time.Duration) (stop func()) {
	done := make(chan struct{})
	var once sync.Once
	go func() {
		t := time.NewTicker(interval)
		defer t.Stop()
		for {
			select {
			case <-done:
				return
			case <-t.C:
				n.FlushReplication()
			}
		}
	}()
	return func() { once.Do(func() { close(done) }) }
}

// Replicate implements Replicator: it applies replicated entries. A batch
// from an older epoch is refused (ErrStaleEpoch): that is the fence that
// stops a deposed primary from overwriting the promoted one. Entries carry
// versions, so duplicated or reordered batches are harmless.
func (n *Node) Replicate(epoch uint64, ops []ReplOp) error {
	if n.down.Load() {
		return ErrNodeDown
	}
	cs := &n.cluster
	cs.mu.Lock()
	if cs.route != nil && !cs.noFencing && epoch < cs.route.m.Epoch {
		cs.stats.ReplicationRejected++
		cs.mu.Unlock()
		n.countOp("replicate", "stale_epoch")
		return fmt.Errorf("%w: batch epoch %d, node epoch %d", ErrStaleEpoch, epoch, cs.route.m.Epoch)
	}
	cs.mu.Unlock()
	applied := 0
	for _, op := range ops {
		if err := n.store.Apply(op.Key, op.Entry); err == nil {
			applied++
		}
	}
	cs.mu.Lock()
	cs.stats.OpsReceived += applied
	cs.mu.Unlock()
	n.countOp("replicate", "ok")
	return nil
}

// HandOff warms a joining node: it streams to node `to` the entries this
// node is the primary of under its current map and that `to` will own
// under next, most recently used first, at most limit of them (0 = no
// limit). It returns how many entries were sent.
//
// Writes that arrive while the copy runs are not forwarded here; a
// production system marks the moving ranges (Redis Cluster's MIGRATING and
// IMPORTING slot states) and forwards or redirects them. The simulation
// copies at one virtual instant, so nothing can interleave.
func (n *Node) HandOff(to string, next ClusterMap, limit int) (int, error) {
	if n.down.Load() {
		return 0, ErrNodeDown
	}
	cs := &n.cluster
	cs.mu.Lock()
	cur := cs.route
	r := cs.peer(to)
	if r == nil && next.Addrs[to] != "" {
		r = NewHTTPNode(next.Addrs[to], nil)
	}
	cs.mu.Unlock()
	if cur == nil || r == nil {
		return 0, fmt.Errorf("%w: cannot hand off to %s", ErrNodeDown, to)
	}
	nextRoute := newRouting(next)
	var batch []ReplOp
	for _, ke := range n.store.Snapshot(0) {
		if limit > 0 && len(batch) >= limit {
			break
		}
		if o := cur.owners(ke.Key); len(o) == 0 || o[0] != n.Name {
			continue
		}
		for _, o := range nextRoute.owners(ke.Key) {
			if o == to {
				batch = append(batch, ReplOp{Key: ke.Key, Entry: ke.Entry})
				break
			}
		}
	}
	if len(batch) == 0 {
		return 0, nil
	}
	if err := r.Replicate(next.Epoch, batch); err != nil {
		return 0, err
	}
	cs.mu.Lock()
	cs.stats.HandedOff += len(batch)
	cs.mu.Unlock()
	return len(batch), nil
}

// errorLabel turns a cluster-mode error into a short metric label.
func errorLabel(err error) string {
	switch {
	case err == nil:
		return "ok"
	case errors.Is(err, ErrStaleEpoch):
		return "stale_epoch"
	case errors.Is(err, ErrNotPrimary):
		return "not_primary"
	case errors.Is(err, ErrLeaseExpired):
		return "lease_expired"
	case errors.Is(err, ErrFenced):
		return "fenced"
	case errors.Is(err, ErrReplicaUnavailable):
		return "replica_unavailable"
	case errors.Is(err, ErrTooLarge):
		return "too_large"
	case errors.Is(err, ErrOutOfMemory):
		return "out_of_memory"
	case errors.Is(err, ErrStaleVersion):
		return "stale"
	case errors.Is(err, ErrNodeDown):
		return "down"
	}
	return "error"
}
