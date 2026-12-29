// Partitioning: replication scales reads, not writes. Every write still goes
// to one primary, so past one machine's write rate (or disk) the data is
// split into shards by key, each shard its own replication group (one
// primary plus its replicas). Keys map to shards with a consistent-hash ring
// with virtual nodes, so adding a shard moves about 1/N of the keys; the
// moved rows are copied to the new shard's primary (a backfill, shipped to
// its replicas like any write) before the ring flips.
//
// A hot key is the limit of both: its reads spread over its shard's
// replicas, but all its writes land on one primary, whatever the number of
// shards or replicas.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"fmt"
	"hash/fnv"
	"sort"
	"time"
)

// Ring maps keys to shard names. It is not safe for concurrent mutation;
// Sharded guards it with its own lock.
type Ring struct {
	vnodes int
	points []ringPoint // sorted by hash
	nodes  []string    // in the order they were added
}

type ringPoint struct {
	hash uint64
	node string
}

// NewRing builds a ring with vnodes points per node.
func NewRing(vnodes int, nodes ...string) *Ring {
	if vnodes < 1 {
		vnodes = 1
	}
	r := &Ring{vnodes: vnodes}
	for _, n := range nodes {
		r.Add(n)
	}
	return r
}

// HashKey is 64-bit FNV-1a, stable across runs and machines.
func HashKey(s string) uint64 {
	h := fnv.New64a()
	_, _ = h.Write([]byte(s))
	// FNV alone clusters similar strings ("item-1", "item-2"); a final
	// mix (from SplitMix64) spreads them over the whole ring.
	x := h.Sum64()
	x ^= x >> 30
	x *= 0xbf58476d1ce4e5b9
	x ^= x >> 27
	x *= 0x94d049bb133111eb
	x ^= x >> 31
	return x
}

// Add puts a node on the ring (a no-op if it is already there).
func (r *Ring) Add(node string) {
	for _, n := range r.nodes {
		if n == node {
			return
		}
	}
	r.nodes = append(r.nodes, node)
	for i := 0; i < r.vnodes; i++ {
		r.points = append(r.points, ringPoint{HashKey(fmt.Sprintf("%s#%d", node, i)), node})
	}
	sort.Slice(r.points, func(i, j int) bool {
		if r.points[i].hash != r.points[j].hash {
			return r.points[i].hash < r.points[j].hash
		}
		return r.points[i].node < r.points[j].node
	})
}

// Remove takes a node off the ring.
func (r *Ring) Remove(node string) {
	kept := r.points[:0]
	for _, p := range r.points {
		if p.node != node {
			kept = append(kept, p)
		}
	}
	r.points = kept
	nodes := r.nodes[:0]
	for _, n := range r.nodes {
		if n != node {
			nodes = append(nodes, n)
		}
	}
	r.nodes = nodes
}

// Nodes returns the node names in the order they were added.
func (r *Ring) Nodes() []string { return append([]string(nil), r.nodes...) }

// Owner returns the node that owns key: the first point clockwise from the
// key's hash.
func (r *Ring) Owner(key string) string {
	if len(r.points) == 0 {
		return ""
	}
	h := HashKey(key)
	i := sort.Search(len(r.points), func(i int) bool { return r.points[i].hash >= h })
	if i == len(r.points) {
		i = 0
	}
	return r.points[i].node
}

// Sharded is a set of replication groups behind one ring.
type Sharded struct {
	ring   *Ring
	groups map[string]*Cluster
	names  []string
	build  func(name string) *Cluster
	Moved  int    // keys moved by AddShard
	Bytes  uint64 // bytes of rows copied by AddShard
}

// NewSharded builds n shards named shard-0..shard-(n-1), each made by build.
func NewSharded(n, vnodes int, build func(name string) *Cluster) *Sharded {
	s := &Sharded{ring: NewRing(vnodes), groups: map[string]*Cluster{}, build: build}
	for i := 0; i < n; i++ {
		s.addGroup(fmt.Sprintf("shard-%d", i))
		s.ring.Add(fmt.Sprintf("shard-%d", i))
	}
	return s
}

func (s *Sharded) addGroup(name string) {
	s.groups[name] = s.build(name)
	s.names = append(s.names, name)
}

// Load puts each row on the shard that owns it (initial data, LSN 0).
func (s *Sharded) Load(rows map[string]string) {
	per := map[string]map[string]string{}
	for k, v := range rows {
		sh := s.ring.Owner(k)
		if per[sh] == nil {
			per[sh] = map[string]string{}
		}
		per[sh][k] = v
	}
	for sh, r := range per {
		s.groups[sh].Load(r)
	}
}

// Shards returns the shard names in order.
func (s *Sharded) Shards() []string { return append([]string(nil), s.names...) }

// Group returns one shard's cluster.
func (s *Sharded) Group(name string) *Cluster { return s.groups[name] }

// Owner returns the shard of key.
func (s *Sharded) Owner(key string) string { return s.ring.Owner(key) }

// Write routes a write to its shard's primary.
func (s *Sharded) Write(key, value string) (string, *Commit) {
	sh := s.ring.Owner(key)
	return sh, s.groups[sh].Write(key, value)
}

// RunFor advances every shard by d.
func (s *Sharded) RunFor(d time.Duration) {
	for _, n := range s.names {
		s.groups[n].RunFor(d)
	}
}

// AddShard creates a new shard, copies every key that moves to it from its
// old shard's primary (a backfill through the new shard's write path), waits
// until every node of the new shard has applied the copies, and then flips
// the ring. keys is the key space. It changes nothing (0, 0) if the shard
// exists, or if a node has not caught up after an hour of the shard's time.
func (s *Sharded) AddShard(name string, keys []string) (moved int, bytes uint64) {
	if s.groups[name] != nil {
		return 0, 0
	}
	next := NewRing(s.ring.vnodes, append(s.ring.Nodes(), name)...)
	g := s.build(name)
	for _, k := range keys {
		if next.Owner(k) != name {
			continue
		}
		old := s.groups[s.ring.Owner(k)]
		v, ok := old.Value(old.Primary(), k)
		if !ok {
			continue
		}
		g.Write(k, v.Value)
		moved++
		bytes += recordSize(k, v.Value)
	}
	for deadline := g.Now().Add(time.Hour); !g.settled(); g.RunFor(10 * time.Millisecond) {
		if g.Now().After(deadline) {
			return 0, 0
		}
	}
	s.groups[name] = g
	s.names = append(s.names, name)
	s.ring = next
	s.Moved += moved
	s.Bytes += bytes
	return moved, bytes
}
