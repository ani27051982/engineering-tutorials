// Partitioning documents across document servers.
//
// Every document has exactly one owner (it is the ordering point for OT),
// so documents, not operations, are the unit of partitioning. A document
// is placed by rendezvous hashing (highest random weight) of its id over the
// live nodes: every router computes the same owner without coordination,
// and when a node dies only its documents move. A pin table overrides the
// hash for documents moved on purpose (rebalancing).
//
// A single viral document cannot be split, because its operations need one
// order. Rebalancing therefore moves the OTHER documents away from the node
// that holds a hot one, and the hot document's read traffic (viewers) goes
// to a relay tier instead of the owner.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"hash/fnv"
	"sort"
	"sync"
)

// Placement maps documents to nodes.
type Placement struct {
	mu    sync.Mutex
	nodes []string
	down  map[string]bool
	pins  map[string]string

	// HotLoad is the load from which on a document counts as hot, whatever
	// the average is: a good value is a fixed share of what one server can
	// take. 0 leaves only the rule "more than an average server carries",
	// which says less and less the fuller the servers are.
	HotLoad float64
}

// NewPlacement creates a placement over the given nodes.
func NewPlacement(nodes ...string) *Placement {
	return &Placement{nodes: append([]string(nil), nodes...), down: map[string]bool{}, pins: map[string]string{}}
}

func hrwScore(doc, node string) uint64 {
	h := fnv.New64a()
	h.Write([]byte(doc))
	h.Write([]byte{0})
	h.Write([]byte(node))
	x := h.Sum64()
	// splitmix64 finaliser: FNV alone clusters on short, similar keys.
	x ^= x >> 30
	x *= 0xbf58476d1ce4e5b9
	x ^= x >> 27
	x *= 0x94d049bb133111eb
	x ^= x >> 31
	return x
}

// Nodes returns the configured nodes.
func (p *Placement) Nodes() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return append([]string(nil), p.nodes...)
}

// AddNode adds a node.
func (p *Placement) AddNode(n string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.nodes = append(p.nodes, n)
}

// SetDown marks a node dead or alive for placement.
func (p *Placement) SetDown(n string, down bool) {
	p.mu.Lock()
	defer p.mu.Unlock()
	p.down[n] = down
}

// Pin forces doc onto node (empty node removes the pin).
func (p *Placement) Pin(doc, node string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	if node == "" {
		delete(p.pins, doc)
	} else {
		p.pins[doc] = node
	}
}

// Pins returns a copy of the pin table.
func (p *Placement) Pins() map[string]string {
	p.mu.Lock()
	defer p.mu.Unlock()
	out := make(map[string]string, len(p.pins))
	for k, v := range p.pins {
		out[k] = v
	}
	return out
}

// Owner returns the node that should own doc: its pin if that node is up,
// otherwise the live node with the highest rendezvous score.
func (p *Placement) Owner(doc string) string {
	p.mu.Lock()
	defer p.mu.Unlock()
	if n, ok := p.pins[doc]; ok && !p.down[n] {
		return n
	}
	best, bestScore := "", uint64(0)
	for _, n := range p.nodes {
		if p.down[n] {
			continue
		}
		if s := hrwScore(doc, n); best == "" || s > bestScore {
			best, bestScore = n, s
		}
	}
	return best
}

// Move is one document moved by the rebalancer.
type Move struct {
	Doc  string  `json:"doc"`
	From string  `json:"from"`
	To   string  `json:"to"`
	Load float64 `json:"load"`
}

// Rebalance moves documents off the most loaded node to the least loaded
// one, largest first among those that fit, until the most loaded node is
// within slack of the average or no move helps. A hot document (HotLoad or
// more, or more load than an average node) is never moved, because moving it
// pauses all its editors and just relocates the hot spot; its neighbours
// move instead. Moves are applied as pins and returned. A pin decides where a
// document is opened next: one that is open stays with its owner until the
// lease ends or Cluster.Move hands it over.
func (p *Placement) Rebalance(load map[string]float64, slack float64, maxMoves int) []Move {
	var moves []Move
	for len(moves) < maxMoves {
		perNode := map[string]float64{}
		docsOn := map[string][]string{}
		for _, n := range p.liveNodes() {
			perNode[n] = 0
		}
		for _, d := range sortedKeys(load) {
			n := p.Owner(d)
			perNode[n] += load[d]
			docsOn[n] = append(docsOn[n], d)
		}
		hot, cold := "", ""
		total := 0.0
		for _, n := range p.liveNodes() {
			total += perNode[n]
			if hot == "" || perNode[n] > perNode[hot] {
				hot = n
			}
			if cold == "" || perNode[n] < perNode[cold] {
				cold = n
			}
		}
		avg := total / float64(len(perNode))
		if hot == cold || perNode[hot] <= avg*(1+slack) {
			break
		}
		gap := perNode[hot] - perNode[cold]
		ds := docsOn[hot]
		sort.Slice(ds, func(i, j int) bool {
			if load[ds[i]] != load[ds[j]] {
				return load[ds[i]] > load[ds[j]]
			}
			return ds[i] < ds[j]
		})
		moved := false
		for _, d := range ds {
			l := load[d]
			if l >= avg || (p.HotLoad > 0 && l >= p.HotLoad) {
				continue // hot
			}
			// Moving d helps only if the cold node stays below the hot one's
			// old load.
			if l > 0 && l < gap {
				p.Pin(d, cold)
				moves = append(moves, Move{Doc: d, From: hot, To: cold, Load: l})
				moved = true
				break
			}
		}
		if !moved {
			break
		}
	}
	return moves
}

func (p *Placement) liveNodes() []string {
	p.mu.Lock()
	defer p.mu.Unlock()
	out := make([]string, 0, len(p.nodes))
	for _, n := range p.nodes {
		if !p.down[n] {
			out = append(out, n)
		}
	}
	return out
}

// NodeLoads sums load per live node under the current placement.
func (p *Placement) NodeLoads(load map[string]float64) map[string]float64 {
	out := map[string]float64{}
	for _, n := range p.liveNodes() {
		out[n] = 0
	}
	for _, d := range sortedKeys(load) {
		out[p.Owner(d)] += load[d]
	}
	return out
}

// sortedKeys keeps float sums independent of map order (golden files).
func sortedKeys(m map[string]float64) []string {
	out := make([]string, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	sort.Strings(out)
	return out
}
