// Heterogeneous nodes and failure domains: weighted nodes on the ring,
// replica placement that never puts two copies in one rack or zone, and
// weighted rendezvous hashing.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"math"
	"sort"
	"strconv"
	"sync"
)

// MaxWeight is the largest node weight accepted. A weight is a multiplier on
// the virtual-node count, so 64 x 160 = 10,240 points for one node is
// already far more than any real cluster needs.
const MaxWeight = 64

// ErrBadWeight is returned for a weight below 0 or above MaxWeight.
var ErrBadWeight = errors.New("chash: weight must be between 1 and 64")

// ErrNoSuchNode is returned when changing a node that is not a member.
var ErrNoSuchNode = errors.New("chash: no such node")

// ErrTooFewDomains is returned by ReplicasAcross when the cluster has fewer
// distinct racks or zones than requested copies. Placing two copies in one
// zone silently would break the promise that a zone outage loses no data.
var ErrTooFewDomains = errors.New("chash: fewer failure domains than requested replicas")

// Node describes one physical node.
type Node struct {
	Name string `json:"name"`
	// Weight is the node's capacity relative to a standard node: a machine
	// with twice the disk and CPU gets weight 2 and about twice the keys.
	// 0 means 1.
	Weight int `json:"weight,omitempty"`
	// Zone is the availability zone (a failure domain that loses power or
	// network as a whole); Rack is the rack inside it. Empty means the
	// node is its own domain at that level: a node with a zone but no rack
	// counts as a rack of its own.
	Zone string `json:"zone,omitempty"`
	Rack string `json:"rack,omitempty"`
}

// validate checks what every way of adding a node must check.
func (n Node) validate() error {
	if !validName(n.Name) {
		return ErrBadNodeName
	}
	if n.Weight < 0 || n.Weight > MaxWeight {
		return ErrBadWeight
	}
	return nil
}

// Level says which failure domain replicas must not share.
type Level int

const (
	// LevelNode: no two copies on one machine (what Replicas does).
	LevelNode Level = iota
	// LevelRack: no two copies in one rack (a top-of-rack switch or power
	// strip failing takes out the whole rack).
	LevelRack
	// LevelZone: no two copies in one availability zone.
	LevelZone
)

// String names the level as used in URLs and golden files.
func (l Level) String() string {
	switch l {
	case LevelRack:
		return "rack"
	case LevelZone:
		return "zone"
	default:
		return "node"
	}
}

// ParseLevel is the inverse of Level.String.
func ParseLevel(s string) (Level, bool) {
	switch s {
	case "node", "":
		return LevelNode, true
	case "rack":
		return LevelRack, true
	case "zone":
		return LevelZone, true
	}
	return LevelNode, false
}

// domainID names one failure domain. The fields are kept apart, so no
// choice of names can make two different domains look the same.
type domainID struct{ zone, rack, node string }

// domain returns the failure domain of node at level. Callers hold the lock.
func (r *Ring) domain(node string, level Level) domainID {
	s := r.specs[node]
	switch {
	case level == LevelZone && s.Zone != "":
		return domainID{zone: s.Zone}
	case level == LevelRack && s.Rack != "":
		return domainID{zone: s.Zone, rack: s.Rack}
	}
	return domainID{node: node}
}

// ReplicasAcross returns n nodes for key, walking clockwise like Replicas
// but skipping any node whose failure domain (rack or zone, by level)
// already holds a copy. The first entry is still the key's owner, so the
// primary never moves because of placement rules.
//
// This is the idea behind Cassandra's NetworkTopologyStrategy and Ceph's
// CRUSH rules: with replication factor 3 over three zones, losing a whole
// zone leaves two copies of every key.
func (r *Ring) ReplicasAcross(key string, n int, level Level) ([]string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.points) == 0 {
		return nil, ErrEmptyRing
	}
	if n < 1 || n > len(r.nodes) {
		return nil, ErrTooFewNodes
	}
	if n > r.domains(level) {
		return nil, ErrTooFewDomains
	}
	return r.walkAcross(key, n, level), nil
}

// replicasUpTo is ReplicasAcross for a caller that did not ask for a number
// of copies: want is lowered to what the ring can place, counted under the
// same lock as the walk, so a node that leaves in between cannot turn a
// default into an error.
func (r *Ring) replicasUpTo(key string, want int, level Level) ([]string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.points) == 0 {
		return nil, ErrEmptyRing
	}
	return r.walkAcross(key, max(1, min(want, r.domains(level))), level), nil
}

// domains counts the distinct failure domains. Callers hold the lock.
func (r *Ring) domains(level Level) int {
	seen := map[domainID]bool{}
	for node := range r.nodes {
		seen[r.domain(node, level)] = true
	}
	return len(seen)
}

// walkAcross collects n nodes in distinct domains clockwise from key.
// Callers hold the lock and guarantee 1 <= n <= domains(level).
func (r *Ring) walkAcross(key string, n int, level Level) []string {
	out := make([]string, 0, n)
	used := map[domainID]bool{}
	start := r.search(Hash32(key))
	for i := 0; i < len(r.points) && len(out) < n; i++ {
		p := r.points[(start+i)%len(r.points)]
		d := r.domain(p.node, level)
		if !used[d] {
			used[d] = true
			out = append(out, p.node)
		}
	}
	return out
}

// Spec returns the description of a member node.
func (r *Ring) Spec(node string) (Node, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	s, ok := r.specs[node]
	return s, ok
}

// Specs returns every member, in name order.
func (r *Ring) Specs() []Node {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return r.specList()
}

// specList is Specs for callers that hold the lock.
func (r *Ring) specList() []Node {
	out := make([]Node, 0, len(r.specs))
	for _, s := range r.specs {
		out = append(out, s)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}

// snapshot returns the members, their shares and the version of one and the
// same membership. Three separate calls could each see a different one.
func (r *Ring) snapshot() (nodes []Node, sharesPPM map[string]int, version uint64) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return r.specList(), r.sharesPPM(), r.version
}

// SetWeight changes a node's weight in place. Points "<node>#0" up to the
// smaller of the two counts stay where they are, so going from weight 2 to 1
// moves only the keys of the points removed (and from 1 to 2 only the keys
// the new points take over). Removing the node and adding it back with the
// new weight would give the same ring; doing it in one step means the node
// never disappears from lookups in between.
func (r *Ring) SetWeight(node string, weight int) error {
	if weight < 1 || weight > MaxWeight {
		return ErrBadWeight
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	s, ok := r.specs[node]
	if !ok {
		return ErrNoSuchNode
	}
	oldN, newN := r.vnodes*s.Weight, r.vnodes*weight
	s.Weight = weight
	r.specs[node] = s
	switch {
	case newN > oldN:
		r.addPoints(node, oldN, newN)
	case newN < oldN:
		// Counted, not just marked: two points of one node can share a
		// hash, and then only the one that goes may be dropped.
		drop := map[uint32]int{}
		for i := newN; i < oldN; i++ {
			drop[Hash32(node+"#"+strconv.Itoa(i))]++
		}
		kept := r.points[:0]
		for _, p := range r.points {
			if p.node == node && drop[p.hash] > 0 {
				drop[p.hash]--
				continue
			}
			kept = append(kept, p)
		}
		r.points = kept
	}
	r.version++
	return nil
}

// WeightedRendezvous is rendezvous hashing for nodes of different sizes
// (the "logarithmic method" of Schindelhauer and Schomaker, 2005). A node's
// score for a key is weight / -ln(u), where u in (0, 1) comes from the same
// hash as Score. A node with weight 2 wins about twice as many keys, and,
// as with plain HRW, removing a node moves only the keys it was winning.
//
// Simply multiplying the hash by the weight looks right but is wrong: the
// shares it gives are not proportional to the weights (with weights 1 and
// 2 the bigger node wins 75% of keys, not 67%); the -ln(u) transform turns
// the hash into an exponential variable, for which the maths works out.
//
// WeightedRendezvous is safe for concurrent use.
type WeightedRendezvous struct {
	mu    sync.RWMutex
	nodes []string // sorted, for deterministic tie-breaks
	w     map[string]float64
}

// NewWeightedRendezvous creates a table from node name to weight. Names
// with a weight of 0 or less are skipped.
func NewWeightedRendezvous(weights map[string]float64) *WeightedRendezvous {
	r := &WeightedRendezvous{w: map[string]float64{}}
	for n, w := range weights {
		if n != "" && w > 0 {
			r.w[n] = w
			r.nodes = append(r.nodes, n)
		}
	}
	sort.Strings(r.nodes)
	return r
}

// WeightedScore is the score of node with weight w for key.
func WeightedScore(node, key string, w float64) float64 {
	// Top 53 bits as a float in (0, 1): never 0 (ln 0 is -Inf) or 1.
	u := (float64(Score(node, key)>>11) + 0.5) / (1 << 53)
	return w / -math.Log(u)
}

// Get implements Locator.
func (r *WeightedRendezvous) Get(key string) (string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.nodes) == 0 {
		return "", ErrEmptyRing
	}
	best, bestScore := "", -1.0
	for _, n := range r.nodes {
		if s := WeightedScore(n, key, r.w[n]); s > bestScore {
			best, bestScore = n, s
		}
	}
	return best, nil
}

// Remove removes node and reports whether it was present.
func (r *WeightedRendezvous) Remove(node string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if _, ok := r.w[node]; !ok {
		return false
	}
	delete(r.w, node)
	i := sort.SearchStrings(r.nodes, node)
	r.nodes = append(r.nodes[:i], r.nodes[i+1:]...)
	return true
}
