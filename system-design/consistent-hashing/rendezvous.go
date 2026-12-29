// Rendezvous (highest random weight) hashing, where the highest-scoring node
// owns a key and the runners-up hold its replicas.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"sort"
	"sync"
)

// Rendezvous is highest random weight (HRW) hashing (Thaler and Ravishankar,
// 1996). For a key, every node gets a score Hash64(node + "/" + key); the
// node with the highest score owns the key, and the next highest hold the
// replicas.
//
// Removing a node only moves the keys it was winning (each goes to its
// runner-up), and adding a node only steals the keys where the newcomer now
// scores highest: the same 1/N movement as a ring, with no virtual nodes, no
// sorted array and a naturally even spread. The price is O(N) work per
// lookup instead of O(log V), which is fine for tens of nodes and is why
// HRW is popular for picking among a handful of caches or replicas.
//
// Rendezvous is safe for concurrent use.
type Rendezvous struct {
	mu    sync.RWMutex
	nodes []string // sorted, for deterministic tie-breaks
}

// NewRendezvous creates an HRW table over nodes (empty names and duplicates
// are skipped).
func NewRendezvous(nodes ...string) *Rendezvous {
	r := &Rendezvous{}
	for _, n := range nodes {
		_ = r.Add(n)
	}
	return r
}

// Add adds node. Like Ring.Add it rejects empty names (ErrBadNodeName)
// and nodes already present (ErrDuplicateNode).
func (r *Rendezvous) Add(node string) error {
	if node == "" {
		return ErrBadNodeName
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	i := sort.SearchStrings(r.nodes, node)
	if i < len(r.nodes) && r.nodes[i] == node {
		return ErrDuplicateNode
	}
	r.nodes = append(r.nodes, "")
	copy(r.nodes[i+1:], r.nodes[i:])
	r.nodes[i] = node
	return nil
}

// Remove removes node and reports whether it was present.
func (r *Rendezvous) Remove(node string) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	i := sort.SearchStrings(r.nodes, node)
	if i == len(r.nodes) || r.nodes[i] != node {
		return false
	}
	r.nodes = append(r.nodes[:i], r.nodes[i+1:]...)
	return true
}

// Score is the weight of node for key. Exposed so the lesson (and its
// diagram) can show the scores that decide ownership.
func Score(node, key string) uint64 {
	// The separator keeps ("ab","c") and ("a","bc") from scoring the same.
	return Hash64(node + "/" + key)
}

// Get implements Locator: the highest-scoring node owns key. One pass over
// the nodes finds it, with nothing to sort. Nodes are in name order, so a
// tie goes to the smaller name, as in Top.
func (r *Rendezvous) Get(key string) (string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.nodes) == 0 {
		return "", ErrEmptyRing
	}
	best, bestScore := r.nodes[0], Score(r.nodes[0], key)
	for _, n := range r.nodes[1:] {
		if s := Score(n, key); s > bestScore {
			best, bestScore = n, s
		}
	}
	return best, nil
}

// Top returns the n highest-scoring nodes for key, best first: the owner
// followed by its replicas. Ties (practically impossible with 64-bit scores)
// go to the smaller name so the order is still deterministic. It sorts all
// the scores, so it costs O(N log N).
func (r *Rendezvous) Top(key string, n int) ([]string, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	if len(r.nodes) == 0 {
		return nil, ErrEmptyRing
	}
	if n < 1 || n > len(r.nodes) {
		return nil, ErrTooFewNodes
	}
	type scored struct {
		node  string
		score uint64
	}
	all := make([]scored, len(r.nodes))
	for i, node := range r.nodes {
		all[i] = scored{node, Score(node, key)}
	}
	sort.SliceStable(all, func(i, j int) bool { return all[i].score > all[j].score })
	out := make([]string, n)
	for i := range out {
		out[i] = all[i].node
	}
	return out, nil
}
