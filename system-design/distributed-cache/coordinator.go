// The coordinator (control plane): it owns the cluster map, bumps its epoch
// on every membership change, removes members the failure detector
// declares dead (which promotes their replicas, since the next owner on the
// ring becomes the primary), renews the leases of the members it can reach,
// and adds joining nodes cold or warm.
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

// Member is how the coordinator reaches one node. *Node implements it in
// process and *HTTPNode over HTTP.
type Member interface {
	ApplyMap(m ClusterMap, leaseFor time.Duration) error
	HandOff(to string, next ClusterMap, limit int) (int, error)
}

// CoordinatorConfig configures a Coordinator.
type CoordinatorConfig struct {
	Replication int
	VNodes      int
	Mode        ReplicationMode
	// Lease is how long a node may act as primary after the coordinator
	// last reached it (default 1.5 s). Keep it shorter than the failure
	// detector's DeadAfter: then a crashed primary's lease has normally
	// ended when it is declared dead, and its replacement can be promoted
	// at once. If it has not, the coordinator waits for it.
	Lease time.Duration
	// Addrs is copied into every map (base URLs for an HTTP cluster).
	Addrs map[string]string
	Clock Clock
}

// MapEvent records one map change.
type MapEvent struct {
	AtMs    int64    `json:"at_ms"`
	Epoch   uint64   `json:"epoch"`
	Change  string   `json:"change"`
	Node    string   `json:"node"`
	Members []string `json:"members"`
}

// Coordinator publishes cluster maps. It is a single decision maker, like
// Redis Sentinel's elected leader or a Kubernetes operator backed by a
// consensus store; that is what makes the epoch a total order. It is not
// safe for concurrent use.
//
// Two nodes must never hold a lease for the same key, so the coordinator
// keeps track of the leases it handed out and changes who is primary only
// when no lease under the older map can still be running.
//
// Its state is only in memory. A real one stores the map: a coordinator
// that starts again at epoch 1 is refused by nodes that know a later one.
type Coordinator struct {
	cfg     CoordinatorConfig
	members map[string]Member
	m       ClusterMap
	start   time.Time
	Events  []MapEvent

	leaseEnd  map[string]time.Time // when each node's lease has ended for sure
	confirmed map[string]uint64    // the epoch each member last acknowledged
	expiring  map[string]bool      // declared dead; its lease is not renewed
	waiting   map[string]bool      // joined; gets no lease yet
}

// NewCoordinator creates the map (epoch 1) over the given members.
func NewCoordinator(cfg CoordinatorConfig, members map[string]Member) *Coordinator {
	if cfg.Lease <= 0 {
		cfg.Lease = 1500 * time.Millisecond
	}
	if cfg.Replication < 1 {
		cfg.Replication = 2
	}
	if cfg.VNodes < 1 {
		cfg.VNodes = 160
	}
	if cfg.Clock == nil {
		cfg.Clock = SystemClock{}
	}
	c := &Coordinator{cfg: cfg, members: map[string]Member{}, start: cfg.Clock.Now(),
		leaseEnd: map[string]time.Time{}, confirmed: map[string]uint64{}, expiring: map[string]bool{}, waiting: map[string]bool{}}
	names := make([]string, 0, len(members))
	for name, m := range members {
		c.members[name] = m
		names = append(names, name)
	}
	sort.Strings(names)
	joined := map[string]uint64{}
	for _, n := range names {
		joined[n] = 1
	}
	c.m = ClusterMap{Epoch: 1, Members: names, Replication: cfg.Replication, VNodes: cfg.VNodes, Mode: cfg.Mode,
		Addrs: cfg.Addrs, Joined: joined}
	c.record("create", "")
	return c
}

func (c *Coordinator) record(change, node string) {
	c.Events = append(c.Events, MapEvent{AtMs: c.cfg.Clock.Now().Sub(c.start).Milliseconds(), Epoch: c.m.Epoch,
		Change: change, Node: node, Members: append([]string(nil), c.m.Members...)})
}

// Map returns the current map. Clients refresh their routing from it.
func (c *Coordinator) Map() ClusterMap { return c.m }

// Publish sends the current map to every member and renews the lease of
// each one it reaches. It returns the members it could not reach, whose
// leases therefore run out.
//
// Members are called at the same time: one that hangs must not keep the
// others from getting their leases renewed. A node that just joined comes
// last, and without a lease while a member that missed the new map may
// still be acting as primary of the keys that moved.
func (c *Coordinator) Publish() []string {
	var renew, joined, missed []string
	for _, name := range c.m.Members {
		switch {
		case c.expiring[name]:
			missed = append(missed, name)
		case c.waiting[name]:
			joined = append(joined, name)
		default:
			renew = append(renew, name)
		}
	}
	missed = append(missed, c.publishTo(renew, c.cfg.Lease)...)
	if c.oldLeaseRuns() {
		missed = append(missed, c.publishTo(joined, 0)...)
	} else {
		missed = append(missed, c.publishTo(joined, c.cfg.Lease)...)
		clear(c.waiting)
	}
	sort.Strings(missed)
	return missed
}

func (c *Coordinator) publishTo(names []string, lease time.Duration) []string {
	errs := make([]error, len(names))
	ends := make([]time.Time, len(names))
	var wg sync.WaitGroup
	for i, name := range names {
		wg.Add(1)
		go func(i int, m Member) {
			defer wg.Done()
			errs[i] = m.ApplyMap(c.m, lease)
			// The node's lease began when the map reached it, so before
			// now: this is the latest moment it can end.
			ends[i] = c.cfg.Clock.Now().Add(lease)
		}(i, c.members[name])
	}
	wg.Wait()
	var missed []string
	for i, name := range names {
		switch err := errs[i]; {
		case err == nil:
			c.leaseEnd[name], c.confirmed[name] = ends[i], c.m.Epoch
			continue
		case errors.Is(err, errNoAnswer) && ends[i].After(c.leaseEnd[name]):
			c.leaseEnd[name] = ends[i] // it may have the lease all the same
		}
		missed = append(missed, name)
	}
	return missed
}

// oldLeaseRuns reports whether a node that has not acknowledged the
// current map may still hold a lease under an older one.
func (c *Coordinator) oldLeaseRuns() bool {
	now := c.cfg.Clock.Now()
	for name, end := range c.leaseEnd {
		if c.confirmed[name] != c.m.Epoch && now.Before(end) {
			return true
		}
	}
	return false
}

// Tick is one control-plane round: remove every member whose failure
// detector verdict is Dead (one epoch per removal), then publish. A member
// is never removed if that would leave none.
//
// A dead member whose lease may still be running (the coordinator reached
// it shortly before the verdict, for example because only its peers cannot)
// is not removed yet, because removing it promotes its replicas. It is
// asked to give the lease back; if it does not answer, the lease is no
// longer renewed and the member goes in a later round, when it has ended.
func (c *Coordinator) Tick(verdict func(name string) MemberState) []string {
	for _, name := range append([]string(nil), c.m.Members...) {
		switch {
		case len(c.m.Members) == 1 || verdict(name) != Dead:
			delete(c.expiring, name)
		case c.leaseOver(name):
			c.remove(name)
		default:
			c.expiring[name] = true
		}
	}
	return c.Publish()
}

func (c *Coordinator) leaseOver(name string) bool {
	return !c.cfg.Clock.Now().Before(c.leaseEnd[name]) || c.members[name].ApplyMap(c.m, 0) == nil
}

func (c *Coordinator) remove(name string) {
	kept := c.m.Members[:0:0]
	for _, m := range c.m.Members {
		if m != name {
			kept = append(kept, m)
		}
	}
	c.m.Members = kept
	c.m.Epoch++
	joined := map[string]uint64{}
	for k, v := range c.m.Joined {
		if k != name {
			joined[k] = v
		}
	}
	c.m.Joined = joined
	delete(c.expiring, name)
	delete(c.waiting, name)
	delete(c.leaseEnd, name)
	delete(c.confirmed, name)
	c.record("remove", name)
	// The removed node is told too, if it can be reached: it then steps
	// down and empties itself instead of waiting for its lease to run out.
	if m, ok := c.members[name]; ok {
		_ = m.ApplyMap(c.m, 0)
	}
}

// JoinOptions says how a new node enters the cluster.
type JoinOptions struct {
	// Warm copies the entries the new node will own from their current
	// primaries before the new map is published, so its first reads hit.
	// Cold publishes at once, and the new node's share of the reads all
	// miss and go to the database until it fills.
	Warm bool
	// WarmLimit caps the entries each existing node sends, most recently
	// used first (0 = no cap): the hot head of the LRU is what matters.
	WarmLimit int
	// Addr is the new node's base URL for an HTTP cluster.
	Addr string
}

// Join adds a node and returns how many entries were handed off to it.
//
// The hand-offs run one after the other, and the leases are renewed in
// between. During one of them nothing is renewed, so WarmLimit should keep
// each well under the lease; over HTTP the coordinator also stops waiting
// for it at its client's timeout.
func (c *Coordinator) Join(name string, node Member, opt JoinOptions) (int, error) {
	for _, m := range c.m.Members {
		if m == name {
			return 0, fmt.Errorf("dcache: %s is already a member", name)
		}
	}
	c.members[name] = node
	next := c.m
	next.Members = append(append([]string(nil), c.m.Members...), name)
	sort.Strings(next.Members)
	next.Epoch++
	if opt.Addr != "" {
		next.Addrs = map[string]string{}
		for k, v := range c.m.Addrs {
			next.Addrs[k] = v
		}
		next.Addrs[name] = opt.Addr
	}
	joined := map[string]uint64{}
	for k, v := range c.m.Joined {
		joined[k] = v
	}
	joined[name] = next.Epoch
	next.Joined = joined
	sent := 0
	var errs []error
	if opt.Warm {
		// The new node must accept batches stamped with the next epoch
		// before the old members know it.
		if err := node.ApplyMap(next, 0); err != nil {
			return 0, err
		}
		for _, m := range c.m.Members {
			n, err := c.members[m].HandOff(name, next, opt.WarmLimit)
			sent += n
			if err != nil {
				// That node's ranges stay cold; the join still goes ahead.
				errs = append(errs, fmt.Errorf("hand-off from %s: %w", m, err))
			}
			c.Publish()
		}
	}
	c.m = next
	c.waiting[name] = true
	c.record(map[bool]string{true: "join-warm", false: "join-cold"}[opt.Warm], name)
	c.Publish()
	return sent, errors.Join(errs...)
}
