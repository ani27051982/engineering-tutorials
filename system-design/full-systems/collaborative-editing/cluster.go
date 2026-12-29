// The cluster: document servers, the shared op log and lease table, the
// placement that routes a document id to its owner, and the viewer relay.
//
// Routing is sticky by document id. Owner(doc) answers, in order:
//
//  1. a node holds an unexpired lease and has the document open: that node;
//  2. a lease is held but its node is dead (or lost the document): nobody,
//     until the lease expires (ErrUnavailable with Retry-After). Taking the
//     document earlier could create two owners;
//  3. no live lease: the placement's choice acquires a new lease (epoch + 1)
//     and loads snapshot + log tail. If the previous lease belonged to
//     another node, that is a failover.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
	"sort"
	"sync"
	"time"
)

// ErrUnavailable means the document's owner is gone and its lease has not
// expired yet; retry after RetryAfter.
type ErrUnavailable struct {
	Doc        string
	RetryAfter time.Duration
}

func (e *ErrUnavailable) Error() string {
	return fmt.Sprintf("owner of %s unavailable, retry in %s", e.Doc, e.RetryAfter.Round(time.Millisecond))
}

// ErrNoNode means there is no document server with that name.
var ErrNoNode = errors.New("no node")

// ClusterConfig configures a cluster of document servers.
type ClusterConfig struct {
	Nodes            int
	Clock            Clock
	LeaseTTL         time.Duration
	AckBeforeLog     bool
	Unfenced         bool
	SnapshotEvery    int
	KeepLog          int
	PresenceInterval time.Duration
	RoleCacheTTL     time.Duration
	Metrics          *Metrics
}

// Cluster is the set of document servers behind one router.
type Cluster struct {
	Store     *Store
	Leases    *LeaseTable
	Placement *Placement
	Relay     *Relay
	Metrics   *Metrics

	clock Clock
	mu    sync.Mutex
	nodes map[string]*Node
	order []string
	cfg   ClusterConfig
}

// NewCluster creates nodes n1..nN.
func NewCluster(cfg ClusterConfig) *Cluster {
	if cfg.Nodes <= 0 {
		cfg.Nodes = 3
	}
	if cfg.LeaseTTL <= 0 {
		cfg.LeaseTTL = 2 * time.Second
	}
	clock := clockOrReal(cfg.Clock)
	c := &Cluster{Store: NewStore(cfg.Unfenced), Leases: NewLeaseTable(clock, cfg.LeaseTTL), Placement: NewPlacement(),
		Relay: NewRelay(), Metrics: cfg.Metrics, clock: clock, nodes: map[string]*Node{}, cfg: cfg}
	for i := 1; i <= cfg.Nodes; i++ {
		c.AddNode(fmt.Sprintf("n%d", i))
	}
	return c
}

// AddNode starts one more document server.
func (c *Cluster) AddNode(id string) *Node {
	n := NewNode(NodeConfig{ID: id, Store: c.Store, Leases: c.Leases, Clock: c.clock, AckBeforeLog: c.cfg.AckBeforeLog,
		SnapshotEvery: c.cfg.SnapshotEvery, KeepLog: c.cfg.KeepLog, PresenceInterval: c.cfg.PresenceInterval,
		RoleCacheTTL: c.cfg.RoleCacheTTL, Publish: c.Relay.Publish, Metrics: c.cfg.Metrics})
	c.mu.Lock()
	c.nodes[id] = n
	c.order = append(c.order, id)
	c.mu.Unlock()
	c.Placement.AddNode(id)
	return n
}

// Node returns a node by id.
func (c *Cluster) Node(id string) *Node {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.nodes[id]
}

// Nodes returns every node in creation order.
func (c *Cluster) Nodes() []*Node {
	c.mu.Lock()
	defer c.mu.Unlock()
	out := make([]*Node, len(c.order))
	for i, id := range c.order {
		out[i] = c.nodes[id]
	}
	return out
}

// Create stores a new document owned by user.
func (c *Cluster) Create(doc, user, text string) error {
	if err := c.Store.Create(doc, user, text, c.clock.Now()); err != nil {
		return err
	}
	c.Relay.Publish(doc, 0, text, c.clock.Now())
	return nil
}

// Owner returns the node that owns doc, opening it there if needed.
func (c *Cluster) Owner(doc string) (*Node, error) {
	if !c.Store.Exists(doc) {
		return nil, ErrNotFound
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.owner(doc)
}

func (c *Cluster) owner(doc string) (*Node, error) {
	if l, ok := c.Leases.Holder(doc); ok {
		n := c.nodes[l.Node]
		if n != nil && n.Has(doc) {
			return n, nil
		}
		if n != nil && n.Alive() {
			// The node holds the lease but not the document (it was dropped
			// after a fencing error, say): let it reopen under its lease.
			if _, err := n.Open(doc, l); err == nil {
				return n, nil
			}
		}
		return nil, &ErrUnavailable{Doc: doc, RetryAfter: l.Expires.Sub(c.clock.Now())}
	}
	target := c.Placement.Owner(doc)
	n := c.nodes[target]
	if n == nil {
		return nil, fmt.Errorf("%w: no live document server", ErrNodeDown)
	}
	prev, hadPrev := c.Leases.Last(doc)
	l, err := c.Leases.Acquire(doc, target)
	if err != nil {
		return nil, err
	}
	if _, err := n.Open(doc, l); err != nil {
		c.Leases.Release(doc, target, l.Epoch)
		return nil, err
	}
	if hadPrev && prev.Node != target {
		if pn := c.nodes[prev.Node]; pn != nil && !pn.Alive() {
			c.Metrics.inc(func(m *Metrics) *CounterVec { return m.Failovers }, 1, target)
		}
	}
	return n, nil
}

// Crash kills a node (memory lost, leases left to expire) and returns the
// acknowledged operations it never logged.
func (c *Cluster) Crash(id string) ([]Entry, error) {
	n := c.Node(id)
	if n == nil {
		return nil, fmt.Errorf("%w %q", ErrNoNode, id)
	}
	c.Placement.SetDown(id, true)
	return n.Crash(), nil
}

// Restart brings a crashed node back (empty).
func (c *Cluster) Restart(id string) error {
	n := c.Node(id)
	if n == nil {
		return fmt.Errorf("%w %q", ErrNoNode, id)
	}
	n.Restart()
	c.Placement.SetDown(id, false)
	return nil
}

// Move hands doc to node to on purpose (rebalancing a hot document's
// neighbours, draining a node): the old owner flushes, snapshots and
// releases the lease; the new owner loads snapshot + tail.
//
// The router's lock is held from the release to the new owner's lease.
// Otherwise a request in between would open the document again where the hash
// puts it, and the move would report a success that did not happen. For the
// same reason a node that is down is refused before anything is touched.
func (c *Cluster) Move(doc, to string) error {
	if !c.Store.Exists(doc) {
		return ErrNotFound
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	target := c.nodes[to]
	if target == nil {
		return fmt.Errorf("%w %q", ErrNoNode, to)
	}
	if !target.Alive() {
		return fmt.Errorf("%w: %s cannot take %s", ErrNodeDown, to, doc)
	}
	if l, ok := c.Leases.Holder(doc); ok && l.Node != to {
		if err := c.nodes[l.Node].Close(doc); err != nil {
			return err
		}
	}
	c.Placement.Pin(doc, to)
	n, err := c.owner(doc)
	if err != nil {
		return err
	}
	if n != target { // it crashed in the meantime
		return fmt.Errorf("%w: %s went to %s, not to %s", ErrNodeDown, doc, n.ID, to)
	}
	return nil
}

// InvalidateRoles tells every document server that doc's sharing changed.
// Every one, not only the owner: the document may be moving right now.
func (c *Cluster) InvalidateRoles(doc string) {
	for _, n := range c.Nodes() {
		n.InvalidateRoles(doc)
	}
}

// Tick runs every node's periodic work (flush, lease renewal, relay
// publish, presence batches).
func (c *Cluster) Tick() {
	for _, n := range c.Nodes() {
		n.Tick()
	}
}

// PlacementView is one document's routing state.
type PlacementView struct {
	Doc       string `json:"doc"`
	Node      string `json:"node"`
	Epoch     uint64 `json:"epoch"`
	Pinned    bool   `json:"pinned"`
	LeaseLive bool   `json:"lease_live"`
}

// Placements lists where every document is.
func (c *Cluster) Placements() []PlacementView {
	pins := c.Placement.Pins()
	var out []PlacementView
	for _, d := range c.Store.Docs() {
		v := PlacementView{Doc: d, Node: c.Placement.Owner(d)}
		if l, ok := c.Leases.Last(d); ok {
			v.Node, v.Epoch = l.Node, l.Epoch
			_, v.LeaseLive = c.Leases.Holder(d)
		}
		_, v.Pinned = pins[d]
		out = append(out, v)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Doc < out[j].Doc })
	return out
}

// Relay is the viewer tier: a read-only cache of each document's latest
// published text. Viewers read here, never from the owner, so 10,000
// viewers cost the owner one publish per tick instead of 10,000 messages,
// and viewers keep seeing the last text while the owner fails over.
type Relay struct {
	mu    sync.Mutex
	views map[string]*View
}

// View is what a viewer sees.
type View struct {
	Rev     int       `json:"rev"`
	Text    string    `json:"text"`
	At      time.Time `json:"-"`
	changed chan struct{}
}

// NewRelay creates an empty relay.
func NewRelay() *Relay { return &Relay{views: map[string]*View{}} }

func (r *Relay) view(doc string) *View {
	v, ok := r.views[doc]
	if !ok {
		v = &View{Rev: -1, changed: make(chan struct{})}
		r.views[doc] = v
	}
	return v
}

// Publish stores a newer text and wakes waiting viewers.
func (r *Relay) Publish(doc string, rev int, text string, at time.Time) {
	r.mu.Lock()
	defer r.mu.Unlock()
	v := r.view(doc)
	if rev <= v.Rev {
		return
	}
	v.Rev, v.Text, v.At = rev, text, at
	close(v.changed)
	v.changed = make(chan struct{})
}

// Get returns the cached view and a channel closed on the next publish.
func (r *Relay) Get(doc string) (View, <-chan struct{}) {
	r.mu.Lock()
	defer r.mu.Unlock()
	v := r.view(doc)
	return View{Rev: v.Rev, Text: v.Text, At: v.At}, v.changed
}
