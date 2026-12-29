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
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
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
	// ErrEpochRequired: a write without an epoch reached a node in cluster
	// mode. Taking it would skip the primary check, the lease and the
	// replication.
	ErrEpochRequired = errors.New("dcache: a node in cluster mode takes only writes with an epoch")
)

// ReplicationMode says when a primary acknowledges a write.
type ReplicationMode int

const (
	// Async acknowledges after the primary applied the write; replicas get
	// it with the next flush (StartReplicationLoop). Fast, but a primary
	// that crashes before the flush loses the write, and the promoted
	// replica serves the old value.
	Async ReplicationMode = iota
	// Sync acknowledges only after every replica applied the write. No
	// loss on failover, at the cost of a replica round trip on every write
	// and failed writes while a replica is down but not yet removed. What
	// a replica missed is queued and sent again by the next flush, so a
	// short outage does not leave it with an older value.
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

func (r *routing) owns(name, key string) bool {
	for _, o := range r.owners(key) {
		if o == name {
			return true
		}
	}
	return false
}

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
	Key   string
	Entry Entry
}

// wireOp is a ReplOp as JSON. Key and value are []byte, which JSON writes
// as base64: a JSON string must be valid UTF-8, so a compressed or binary
// value sent as one would arrive with its bytes replaced.
type wireOp struct {
	Key       []byte    `json:"key"`
	Value     []byte    `json:"value,omitempty"`
	Version   uint64    `json:"version"`
	ExpiresAt time.Time `json:"expires_at"`
	Deleted   bool      `json:"deleted,omitempty"`
}

// MarshalJSON implements json.Marshaler.
func (op ReplOp) MarshalJSON() ([]byte, error) {
	return json.Marshal(wireOp{[]byte(op.Key), []byte(op.Entry.Value), op.Entry.Version, op.Entry.ExpiresAt, op.Entry.Deleted})
}

// UnmarshalJSON implements json.Unmarshaler.
func (op *ReplOp) UnmarshalJSON(b []byte) error {
	var w wireOp
	if err := json.Unmarshal(b, &w); err != nil {
		return err
	}
	*op = ReplOp{Key: string(w.Key), Entry: Entry{Value: string(w.Value), Version: w.Version, ExpiresAt: w.ExpiresAt, Deleted: w.Deleted}}
	return nil
}

func (op ReplOp) size() int64 { return ItemSize(op.Key, op.Entry.Value) }

// maxBatchBytes is about how much one replication request carries. A long
// queue or a big hand-off goes out as many requests of this size: one huge
// request would run into the receiver's body limit or the sender's timeout,
// and then fail in the same way on every retry.
const maxBatchBytes = 1 << 20

// firstBatch returns how many of ops, at least one, fit in one request.
func firstBatch(ops []ReplOp) int {
	n, bytes := 0, int64(0)
	for n < len(ops) && (n == 0 || bytes+ops[n].size() <= maxBatchBytes) {
		bytes += ops[n].size()
		n++
	}
	return n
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
	// Outbox is how many ops wait to be shipped (replication lag) and
	// OutboxBytes their size; OutboxDropped counts ops dropped because the
	// outbox was full.
	Outbox        int   `json:"outbox"`
	OutboxBytes   int64 `json:"outbox_bytes"`
	OutboxDropped int   `json:"outbox_dropped"`
	// HandedOff counts entries streamed to a joining node.
	HandedOff int `json:"handed_off"`
	// Wiped counts times the node emptied itself after leaving the map.
	Wiped int `json:"wiped"`
}

// OutboxLimit and OutboxBytesLimit bound each peer's queue, like Redis's
// replication backlog. A replica that falls further behind misses the
// oldest writes; Redis would copy the whole data set to it again, here it
// keeps its older values until their TTL ends. The queue's memory comes on
// top of the store's MaxBytes.
const (
	OutboxLimit      = 100_000
	OutboxBytesLimit = 64 << 20
)

// outQueue is one peer's queue. Every entry has a number that is never
// used again on this node: a flush removes what it sent by number, so it
// cannot remove other entries when the queue was emptied, cut or flushed
// by someone else while the request was on its way.
type outQueue struct {
	ops   []ReplOp
	seq   []uint64
	bytes int64
}

// clusterState is a node's view of the cluster. Its zero value means the
// node is not in cluster mode, and cluster writes are refused.
type clusterState struct {
	mu         sync.Mutex
	route      *routing
	leaseUntil time.Time
	noFencing  bool
	peers      map[string]Replicator // registered in process
	httpPeers  map[string]*HTTPNode  // built from ClusterMap.Addrs
	httpClient *http.Client          // for httpPeers
	outbox     map[string]*outQueue
	lastSeq    uint64
	stats      ReplicationStats
}

// ClusterNodeConfig puts a node in cluster mode.
type ClusterNodeConfig struct {
	// Peers reaches the other nodes in process. Over HTTP, leave it empty
	// and put the addresses in the ClusterMap instead.
	Peers map[string]Replicator
	// HTTPClient is used to reach peers over HTTP (default: 2 s timeout).
	// A synchronous write waits this long for a replica that hangs.
	HTTPClient *http.Client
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
	cs.httpClient = cfg.HTTPClient
	cs.noFencing = cfg.DisableFencing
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
	return httpNodeAt(cs.httpPeers, name, cs.route.m.Addrs[name], cs.httpClient)
}

// httpNodeAt returns the client for the member name at addr, and replaces
// the cached one when the member came back on another address.
func httpNodeAt(cache map[string]*HTTPNode, name, addr string, client *http.Client) *HTTPNode {
	h, ok := cache[name]
	if !ok || h.base != baseURL(addr) {
		h = NewHTTPNode(addr, client)
		cache[name] = h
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
//
// A node that stays drops the keys the new map gives to others. It gets no
// more writes for them, so its copies would grow old unseen, and become the
// ones that are served if a later failure made it an owner again.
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
	route := cs.route
	member := route.isMember(n.Name)
	// Removed, or re-added after a removal this node never heard of:
	// whatever it holds may be older than what others served since.
	wipe := newer && (!member || (prevEpoch > 0 && m.Joined[n.Name] > prevEpoch))
	if member {
		cs.leaseUntil = n.store.clock.Now().Add(leaseFor)
	} else {
		cs.leaseUntil = time.Time{}
	}
	if wipe {
		cs.stats.Wiped++
	}
	// Queues of peers that left the map would be sent to nobody for ever.
	for p := range cs.outbox {
		if wipe || !route.isMember(p) {
			cs.dropFirst(p, len(cs.outbox[p].ops))
		}
	}
	cs.mu.Unlock()
	switch {
	case wipe:
		n.store.Wipe()
	case newer:
		n.store.keepOnly(func(key string) bool { return route.owns(n.Name, key) })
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
	if ttl < 0 {
		n.countOp("cluster_write", errorLabel(ErrBadTTL))
		return ErrBadTTL
	}
	e := Entry{Value: value, Version: version}
	if ttl > 0 {
		e.ExpiresAt = n.store.clock.Now().Add(ttl)
	}
	return n.clusterWrite(key, e, epoch)
}

// ClusterDelete writes a tombstone as the primary in cluster mode.
func (n *Node) ClusterDelete(key string, version uint64, epoch uint64) error {
	return n.clusterWrite(key, n.tombstone(version), epoch)
}

func (n *Node) tombstone(version uint64) Entry {
	return Entry{Version: version, Deleted: true, ExpiresAt: n.store.clock.Now().Add(n.tombstoneTTL)}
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
//
// If the store refuses the value (too large, no memory for its size), it
// has replaced its old copy by a tombstone, and the replicas get the same
// tombstone: they must not go on holding the value the write replaced.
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
	var replicas []target
	for _, o := range owners[1:] {
		replicas = append(replicas, target{o, cs.peer(o)})
	}
	cs.stats.ClusterWrites++
	cs.mu.Unlock()

	err := n.apply(key, e)
	switch {
	case errors.Is(err, ErrStaleVersion):
		n.countOp("cluster_write", "stale")
		return nil
	case IsRefusal(err):
		_ = n.replicateTo(replicas, mode, epoch, ReplOp{Key: key, Entry: n.tombstone(e.Version)})
	default:
		err = n.replicateTo(replicas, mode, epoch, ReplOp{Key: key, Entry: e})
	}
	n.countOp("cluster_write", errorLabel(err))
	return err
}

// apply stores e unless its value is over the node's limit.
func (n *Node) apply(key string, e Entry) error {
	if len(e.Value) > MaxValueBytes {
		return n.store.refuse(key, e.Version, fmt.Errorf("%w: value over %d bytes", ErrTooLarge, MaxValueBytes))
	}
	return n.store.Apply(key, e)
}

// target is one replica of the key being written.
type target struct {
	name string
	r    Replicator
}

// replicateTo hands op to the replicas: queued with Async, sent now with
// Sync. A replica that could not be reached gets it with a later flush.
func (n *Node) replicateTo(replicas []target, mode ReplicationMode, epoch uint64, op ReplOp) error {
	cs := &n.cluster
	if mode == Async {
		cs.mu.Lock()
		defer cs.mu.Unlock()
		for _, r := range replicas {
			cs.enqueue(n.Name, r.name, op)
		}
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
			cs.enqueue(n.Name, r.name, op)
			failed = fmt.Errorf("%w: %v", ErrFenced, err)
		default:
			cs.stats.ReplicaUnavailable++
			if !IsRefusal(err) { // a refusal would only be refused again
				cs.enqueue(n.Name, r.name, op)
			}
			if !errors.Is(failed, ErrFenced) {
				failed = fmt.Errorf("%w: %s: %v", ErrReplicaUnavailable, r.name, err)
			}
		}
		cs.mu.Unlock()
	}
	return failed
}

// enqueue adds op to peer's queue and drops the oldest entries over the
// limits. Callers hold the lock. If the map changed since the write began
// and self or peer left it, there is nobody to send the entry to.
func (cs *clusterState) enqueue(self, peer string, op ReplOp) {
	if cs.route == nil || !cs.route.isMember(self) || !cs.route.isMember(peer) {
		return
	}
	if cs.outbox == nil {
		cs.outbox = map[string]*outQueue{}
	}
	q := cs.outbox[peer]
	if q == nil {
		q = &outQueue{}
		cs.outbox[peer] = q
	}
	cs.lastSeq++
	q.ops, q.seq = append(q.ops, op), append(q.seq, cs.lastSeq)
	q.bytes += op.size()
	cs.stats.Outbox++
	cs.stats.OutboxBytes += op.size()
	for len(q.ops) > OutboxLimit || q.bytes > OutboxBytesLimit {
		cs.dropFirst(peer, 1)
		cs.stats.OutboxDropped++
	}
}

// dropFirst takes the first k entries off peer's queue. Callers hold the
// lock.
func (cs *clusterState) dropFirst(peer string, k int) {
	q := cs.outbox[peer]
	for i := 0; i < k; i++ {
		q.bytes -= q.ops[i].size()
		cs.stats.OutboxBytes -= q.ops[i].size()
		q.ops[i] = ReplOp{} // let the value go now, not when the slice grows
	}
	q.ops, q.seq = q.ops[k:], q.seq[k:]
	cs.stats.Outbox -= k
	if len(q.ops) == 0 {
		delete(cs.outbox, peer)
	}
}

// acked removes the entries up to number last from peer's queue and
// returns how many there still were.
func (cs *clusterState) acked(peer string, last uint64) int {
	q := cs.outbox[peer]
	if q == nil {
		return 0
	}
	k := sort.Search(len(q.seq), func(i int) bool { return q.seq[i] > last })
	cs.dropFirst(peer, k)
	return k
}

// FlushReplication ships every queued write to its replica, in batches of
// about 1 MiB, and returns how many ops were delivered. What could not be
// sent stays queued for the next flush (ops are versioned, so sending one
// twice is harmless). A batch refused for a stale epoch means the cluster
// has moved on: the node clears its lease and keeps the queue until the
// coordinator's next map says whether it is still a member (then the queue
// goes out under the new epoch) or was removed (then it is dropped).
//
// Peers are served one after the other, so one that hangs holds back the
// others for as long as its client's timeout, until it is removed.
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
	for p := range cs.outbox {
		names = append(names, p)
	}
	sort.Strings(names)
	upTo := cs.lastSeq // writes queued from now on wait for the next flush
	cs.mu.Unlock()
	shipped := 0
	for _, p := range names {
		n1, err := n.flushPeer(p, upTo)
		shipped += n1
		if errors.Is(err, ErrStaleEpoch) {
			break
		}
	}
	return shipped
}

// flushPeer ships p's queue up to entry number upTo, batch by batch, and
// stops at the first batch that fails.
func (n *Node) flushPeer(p string, upTo uint64) (int, error) {
	cs := &n.cluster
	shipped := 0
	for {
		cs.mu.Lock()
		q, r := cs.outbox[p], cs.peer(p)
		if q == nil || r == nil || q.seq[0] > upTo {
			cs.mu.Unlock()
			return shipped, nil
		}
		k := firstBatch(q.ops)
		batch, last := append([]ReplOp(nil), q.ops[:k]...), q.seq[k-1]
		epoch := cs.route.m.Epoch
		cs.mu.Unlock()
		err := r.Replicate(epoch, batch)
		cs.mu.Lock()
		switch {
		case err == nil || IsRefusal(err):
			// A replica without memory for an item would refuse it every
			// time; it applied the rest of the batch.
			sent := cs.acked(p, last)
			cs.stats.OpsShipped += sent
			shipped += sent
		case errors.Is(err, ErrStaleEpoch):
			cs.stats.Fenced++
			cs.leaseUntil = time.Time{}
			cs.mu.Unlock()
			return shipped, err
		default:
			cs.mu.Unlock()
			return shipped, err
		}
		cs.mu.Unlock()
	}
}

// StartReplicationLoop flushes the outbox every interval on the wall
// clock until the returned stop function is called. With Async nothing
// reaches a replica without it; with Sync it delivers what a replica
// missed while it was out of reach.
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
//
// If the store refuses an item, the rest of the batch is still applied and
// the refusal is returned: the sender must not count that copy.
//
// An entry of a key that the map gives to others is skipped: it was queued
// before the map changed, and nobody would keep the copy up to date.
func (n *Node) Replicate(epoch uint64, ops []ReplOp) error {
	if n.down.Load() {
		return ErrNodeDown
	}
	cs := &n.cluster
	cs.mu.Lock()
	if cs.route != nil && !cs.noFencing && epoch < cs.route.m.Epoch {
		cs.stats.ReplicationRejected++
		have := cs.route.m.Epoch
		cs.mu.Unlock()
		n.countOp("replicate", "stale_epoch")
		return fmt.Errorf("%w: batch epoch %d, node epoch %d", ErrStaleEpoch, epoch, have)
	}
	route := cs.route
	cs.mu.Unlock()
	applied := 0
	var refused error
	for _, op := range ops {
		if route != nil && epoch == route.m.Epoch && !route.owns(n.Name, op.Key) {
			continue
		}
		switch err := n.apply(op.Key, op.Entry); {
		case err == nil:
			applied++
		case IsRefusal(err):
			refused = err
		}
	}
	cs.mu.Lock()
	cs.stats.OpsReceived += applied
	cs.mu.Unlock()
	n.countOp("replicate", errorLabel(refused))
	return refused
}

// HandOff warms a joining node: it streams to node `to` the entries this
// node is the primary of under its current map and that `to` will own
// under next, most recently used first, at most limit of them (0 = no
// limit), in requests of about 1 MiB. It returns how many entries were
// sent, also when a later request failed.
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
		r = NewHTTPNode(next.Addrs[to], cs.httpClient)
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
	sent := 0
	for sent < len(batch) {
		k := firstBatch(batch[sent:])
		if err := r.Replicate(next.Epoch, batch[sent:sent+k]); err != nil && !IsRefusal(err) {
			return sent, err
		}
		sent += k
		cs.mu.Lock()
		cs.stats.HandedOff += k
		cs.mu.Unlock()
	}
	return sent, nil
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
	case errors.Is(err, ErrEpochRequired):
		return "epoch_required"
	case errors.Is(err, ErrBadTTL):
		return "bad_ttl"
	}
	return "error"
}
