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
	// last reached it (default 1.5 s). It must be shorter than the failure
	// detector's DeadAfter: then a primary cut off from the coordinator
	// has stopped accepting writes before its replacement is promoted.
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
type Coordinator struct {
	cfg     CoordinatorConfig
	members map[string]Member
	m       ClusterMap
	start   time.Time
	Events  []MapEvent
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
	c := &Coordinator{cfg: cfg, members: map[string]Member{}, start: cfg.Clock.Now()}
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
func (c *Coordinator) Publish() []string {
	var missed []string
	for _, name := range c.m.Members {
		if err := c.members[name].ApplyMap(c.m, c.cfg.Lease); err != nil {
			missed = append(missed, name)
		}
	}
	return missed
}

// Tick is one control-plane round: remove every member whose failure
// detector verdict is Dead (one epoch per removal), then publish. A member
// is never removed if that would leave none.
func (c *Coordinator) Tick(verdict func(name string) MemberState) []string {
	for _, name := range append([]string(nil), c.m.Members...) {
		if len(c.m.Members) > 1 && verdict(name) == Dead {
			c.remove(name)
		}
	}
	return c.Publish()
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
		}
	}
	c.m = next
	c.record(map[bool]string{true: "join-warm", false: "join-cold"}[opt.Warm], name)
	c.Publish()
	return sent, errors.Join(errs...)
}
