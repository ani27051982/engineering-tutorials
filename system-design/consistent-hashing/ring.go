// Consistent-hash ring with virtual nodes, supporting node add and remove, key
// lookup, replica preference lists and per-node ring shares.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"errors"
	"sort"
	"strconv"
	"sync"
	"unicode"
	"unicode/utf8"
)

// ErrEmptyRing is returned when a lookup is made on a ring with no nodes.
var ErrEmptyRing = errors.New("chash: ring has no nodes")

// ErrTooFewNodes is returned by Replicas when more distinct nodes are asked
// for than the ring holds. Returning fewer copies silently would let a
// caller believe a key is stored three times when it is stored twice.
var ErrTooFewNodes = errors.New("chash: fewer nodes than requested replicas")

// ErrBadNodeName is returned when a node name is empty, longer than
// MaxNodeName bytes, not UTF-8, or holds a control character.
var ErrBadNodeName = errors.New("chash: node name must be 1 to 128 bytes of text without control characters")

// ErrRingFull is returned when a node would push the ring past the limit on
// its points (RouterConfig.MaxPoints).
var ErrRingFull = errors.New("chash: the ring has no room for the points of another node")

// MaxNodeName is the longest node name accepted, in bytes. Names become
// metric labels and log fields, so they must stay short and printable.
const MaxNodeName = 128

// validName reports whether name can be used for a node.
func validName(name string) bool {
	if name == "" || len(name) > MaxNodeName || !utf8.ValidString(name) {
		return false
	}
	for _, c := range name {
		if unicode.IsControl(c) {
			return false
		}
	}
	return true
}

// ErrDuplicateNode is returned when adding a node that is already present.
var ErrDuplicateNode = errors.New("chash: node already present")

// point is one virtual node: a position on the ring and the physical node
// that owns it.
type point struct {
	hash uint32
	node string
}

// Ring is a consistent-hash ring with virtual nodes.
//
// The ring is the 32-bit hash space bent into a circle. Every physical node
// is placed on it VNodes times, at Hash32("<node>#<i>"); a key is placed at
// Hash32(key) and belongs to the first virtual node at or after that point,
// wrapping past the top back to 0. When a node joins it takes over only the
// arcs just before its own points, so only about 1/N of the keys move, and
// they all move to the new node. When it leaves, only its keys move, and
// because its points are scattered they spread over all remaining nodes.
//
// Nodes can carry a weight (a node with weight 2 gets twice the virtual
// nodes and so about twice the keys) and a zone and rack, used by
// ReplicasAcross to keep copies of a key in different failure domains
// (weighted.go). Every change bumps Version, so clients and servers can tell
// whether they computed an answer from the same membership.
//
// Ring is safe for concurrent use.
type Ring struct {
	mu      sync.RWMutex
	vnodes  int
	points  []point // sorted by (hash, node)
	nodes   map[string]bool
	specs   map[string]Node
	version uint64
}

// NewRing creates a ring with vnodes virtual nodes per physical node and
// adds the given nodes. Values below 1 become 1 (a plain, lumpy ring).
// Bad names (ErrBadNodeName) and duplicates are skipped.
func NewRing(vnodes int, nodes ...string) *Ring {
	if vnodes < 1 {
		vnodes = 1
	}
	r := &Ring{vnodes: vnodes, nodes: map[string]bool{}, specs: map[string]Node{}}
	for _, n := range nodes {
		_ = r.Add(n)
	}
	r.version = 1 // version 1 is the initial membership, whatever its size
	return r
}

// Version returns the membership version: 1 after NewRing, then one more
// for every successful Add, AddNode, SetWeight or Remove.
func (r *Ring) Version() uint64 {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return r.version
}

// VNodes returns the number of virtual nodes per physical node.
func (r *Ring) VNodes() int { return r.vnodes }

// Add places node on the ring. It returns ErrBadNodeName for a bad name
// and ErrDuplicateNode (changing nothing) if the node is already present.
// Checking and adding under one lock is what lets the router answer 409
// to exactly one of two racing requests to add the same node.
func (r *Ring) Add(node string) error {
	return r.AddNode(Node{Name: node})
}

// AddNode places a node with a weight, zone and rack on the ring. A weight
// of 0 means 1; weights above MaxWeight are refused (ErrBadWeight). The
// node gets vnodes x weight points named "<node>#0", "<node>#1", ..., so a
// weight-1 node sits exactly where Add would put it.
func (r *Ring) AddNode(n Node) error { return r.addNodeWithin(n, 0) }

// addNodeWithin is AddNode with a limit on the points of the whole ring
// (0 means no limit). The limit is checked under the same lock as the add,
// so two adds at once cannot both slip under it.
func (r *Ring) addNodeWithin(n Node, maxPoints int) error {
	if err := n.validate(); err != nil {
		return err
	}
	if n.Weight == 0 {
		n.Weight = 1
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.nodes[n.Name] {
		return ErrDuplicateNode
	}
	if maxPoints > 0 && len(r.points)+r.vnodes*n.Weight > maxPoints {
		return ErrRingFull
	}
	r.nodes[n.Name] = true
	r.specs[n.Name] = n
	r.addPoints(n.Name, 0, r.vnodes*n.Weight)
	r.version++
	return nil
}

// addPoints adds points "<node>#from" .. "<node>#(to-1)" and re-sorts.
// Callers hold the write lock.
func (r *Ring) addPoints(node string, from, to int) {
	for i := from; i < to; i++ {
		r.points = append(r.points, point{Hash32(node + "#" + strconv.Itoa(i)), node})
	}
	// Sorting by node name as well as hash makes the owner of a (rare)
	// collision independent of the order in which nodes were added, so
	// every client that knows the same members computes the same ring.
	sort.Slice(r.points, func(i, j int) bool {
		if r.points[i].hash != r.points[j].hash {
			return r.points[i].hash < r.points[j].hash
		}
		return r.points[i].node < r.points[j].node
	})
}

// Remove takes node off the ring and reports whether it was there.
func (r *Ring) Remove(node string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if !r.nodes[node] {
		return false
	}
	delete(r.nodes, node)
	delete(r.specs, node)
	kept := r.points[:0]
	for _, p := range r.points {
		if p.node != node {
			kept = append(kept, p)
		}
	}
	r.points = kept
	r.version++
	return true
}

// Has reports whether node is on the ring.
func (r *Ring) Has(node string) bool {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return r.nodes[node]
}

// Nodes returns the physical nodes in name order.
func (r *Ring) Nodes() []string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	out := make([]string, 0, len(r.nodes))
	for n := range r.nodes {
		out = append(out, n)
	}
	sort.Strings(out)
	return out
}

// Len returns the number of physical nodes.
func (r *Ring) Len() int {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return len(r.nodes)
}

// search returns the index of the first point at or after h. If h is past
// the last point the answer is 0: the ring is a circle, not a line, and
// forgetting that wrap is the classic consistent-hashing bug.
func (r *Ring) search(h uint32) int {
	i := sort.Search(len(r.points), func(i int) bool { return r.points[i].hash >= h })
	if i == len(r.points) {
		return 0
	}
	return i
}

// Get returns the node that owns key.
func (r *Ring) Get(key string) (string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.points) == 0 {
		return "", ErrEmptyRing
	}
	return r.points[r.search(Hash32(key))].node, nil
}

// Replicas returns the preference list of key: the first n distinct
// physical nodes met walking clockwise from the key. The first entry is the
// owner (Get), the rest hold copies.
//
// Distinct matters: with virtual nodes the next point clockwise very often
// belongs to the same physical node, and two copies on one machine are one
// failure away from zero copies. This is the walk Dynamo and Cassandra
// (SimpleStrategy) use to pick replicas.
func (r *Ring) Replicas(key string, n int) ([]string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.points) == 0 {
		return nil, ErrEmptyRing
	}
	if n < 1 || n > len(r.nodes) {
		return nil, ErrTooFewNodes
	}
	return r.walk(Hash32(key), n), nil
}

// walk collects n distinct nodes clockwise from h. Callers hold the lock
// and guarantee 1 <= n <= len(r.nodes), so the loop always terminates
// within one full turn.
func (r *Ring) walk(h uint32, n int) []string {
	out := make([]string, 0, n)
	seen := make(map[string]bool, n)
	start := r.search(h)
	for i := 0; i < len(r.points) && len(out) < n; i++ {
		p := r.points[(start+i)%len(r.points)]
		if !seen[p.node] {
			seen[p.node] = true
			out = append(out, p.node)
		}
	}
	return out
}

// NextPoints returns the owners of the n virtual nodes clockwise from key,
// repeats included. It is the naive replica walk that Replicas improves on,
// exposed so the lesson can count how often it puts two copies of a key on
// the same machine. Returns nil on an empty ring or when n < 1.
func (r *Ring) NextPoints(key string, n int) []string {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.points) == 0 || n < 1 {
		return nil
	}
	out := make([]string, 0, n)
	start := r.search(Hash32(key))
	for i := 0; i < n; i++ {
		out = append(out, r.points[(start+i)%len(r.points)].node)
	}
	return out
}

// SharesPPM returns, for every node, the fraction of the ring it owns in
// parts per million (1,000,000 = the whole ring). A node owns the arc that
// ends at each of its points. With few virtual nodes these shares are very
// uneven; with hundreds they approach 1/N each.
func (r *Ring) SharesPPM() map[string]int {
	r.mu.RLock()
	defer r.mu.RUnlock()
	return r.sharesPPM()
}

// sharesPPM is SharesPPM for callers that hold the lock.
func (r *Ring) sharesPPM() map[string]int {
	out := map[string]int{}
	n := len(r.points)
	if n == 0 {
		return out
	}
	const space = uint64(1) << 32
	owned := map[string]uint64{}
	for i, p := range r.points {
		prev := r.points[(i-1+n)%n].hash
		// Unsigned subtraction wraps, which is exactly the arc length
		// for the first point (whose predecessor is the last point).
		arc := uint64(p.hash - prev)
		if n == 1 {
			arc = space
		}
		owned[p.node] += arc
	}
	for node, a := range owned {
		out[node] = int(a * 1_000_000 / space)
	}
	return out
}
