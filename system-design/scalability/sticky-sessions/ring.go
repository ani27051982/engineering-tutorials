// A consistent-hash ring with virtual nodes, and the bounded-load walk
// ("consistent hashing with bounded loads", Mirrokni, Thorup and Zadimoghaddam,
// 2016) that caps every node at c times the average load.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"math"
	"sort"
	"strconv"
	"sync"
)

// Ring places every node at VNodes points on a 64-bit circle. A key belongs
// to the first point clockwise from its hash. Adding a node moves only the
// keys that now land on its points (about 1/(N+1) of them); removing one
// moves only its own keys.
type Ring struct {
	nodes  []string
	points []uint64
	owner  []int // index into nodes for each point

	// memo caches Walk per key: a walk visits a few hundred points to find
	// every distinct node, and the same users come back again and again.
	mu   sync.Mutex
	memo map[string][]string
}

// maxMemo bounds the walk cache; when full it is simply cleared.
const maxMemo = 100_000

// DefaultVNodes is the number of points per node. 160 points keep the
// share of each node within a few percent of 1/N for small clusters (the
// spread shrinks like 1/sqrt(points)).
const DefaultVNodes = 160

// NewRing builds a ring. vnodes <= 0 means DefaultVNodes.
func NewRing(nodes []string, vnodes int) *Ring {
	if vnodes <= 0 {
		vnodes = DefaultVNodes
	}
	r := &Ring{nodes: append([]string(nil), nodes...)}
	type pt struct {
		h uint64
		n int
	}
	pts := make([]pt, 0, len(nodes)*vnodes)
	for i, n := range nodes {
		for v := 0; v < vnodes; v++ {
			pts = append(pts, pt{Hash64(n + "#" + strconv.Itoa(v)), i})
		}
	}
	sort.Slice(pts, func(a, b int) bool {
		if pts[a].h != pts[b].h {
			return pts[a].h < pts[b].h
		}
		return r.nodes[pts[a].n] < r.nodes[pts[b].n]
	})
	r.points = make([]uint64, len(pts))
	r.owner = make([]int, len(pts))
	for i, p := range pts {
		r.points[i], r.owner[i] = p.h, p.n
	}
	return r
}

// Nodes returns the nodes on the ring, in the order given.
func (r *Ring) Nodes() []string { return append([]string(nil), r.nodes...) }

// Walk returns every distinct node in clockwise order starting at the key's
// position: the first is the owner, the second the natural place for its
// replica and its failover target, and so on.
func (r *Ring) Walk(key string) []string {
	if len(r.points) == 0 {
		return nil
	}
	r.mu.Lock()
	if w, ok := r.memo[key]; ok {
		r.mu.Unlock()
		return w
	}
	r.mu.Unlock()
	w := r.walk(key)
	r.mu.Lock()
	if r.memo == nil || len(r.memo) >= maxMemo {
		r.memo = map[string][]string{}
	}
	r.memo[key] = w
	r.mu.Unlock()
	return w
}

func (r *Ring) walk(key string) []string {
	h := Hash64(key)
	start := sort.Search(len(r.points), func(i int) bool { return r.points[i] >= h })
	seen := make([]bool, len(r.nodes))
	out := make([]string, 0, len(r.nodes))
	for i := 0; i < len(r.points) && len(out) < len(r.nodes); i++ {
		n := r.owner[(start+i)%len(r.points)]
		if !seen[n] {
			seen[n] = true
			out = append(out, r.nodes[n])
		}
	}
	return out
}

// Callers must not modify the slice Walk returns (it is shared by the cache).

// Owner returns the first node clockwise from the key.
func (r *Ring) Owner(key string) string {
	w := r.Walk(key)
	if len(w) == 0 {
		return ""
	}
	return w[0]
}

// Shares returns the fraction of the circle each node owns.
func (r *Ring) Shares() map[string]float64 {
	out := map[string]float64{}
	if len(r.points) == 0 {
		return out
	}
	for i := range r.points {
		prev := r.points[(i-1+len(r.points))%len(r.points)]
		arc := r.points[i] - prev // wraps around correctly for i == 0
		out[r.nodes[r.owner[i]]] += float64(arc) / math.Pow(2, 64)
	}
	return out
}

// BoundedCap is the most load one node may carry after placing one more
// unit: ceil(c x (total + 1) / nodes). With c > 1 some node is always under
// the cap, so the walk always ends.
func BoundedCap(c float64, total, nodes int) int {
	if nodes <= 0 {
		return 0
	}
	return int(math.Ceil(c * float64(total+1) / float64(nodes)))
}

// BoundedPick walks the key's clockwise order and returns the first
// candidate whose load is under the cap, and how many nodes it skipped
// (0: the key's normal owner took it; more: it spilled). candidates filters
// the walk (down or draining nodes); load reports each node's current load
// (requests in flight in the proxy, requests in the window in the
// examples). If every candidate is at the cap (possible only with c <= 1)
// it returns the least loaded one.
func BoundedPick(walk []string, ok func(string) bool, load func(string) int, c float64) (node string, skipped int) {
	usable := make([]string, 0, len(walk))
	total := 0
	for _, n := range walk {
		if ok(n) {
			usable = append(usable, n)
			total += load(n)
		}
	}
	if len(usable) == 0 {
		return "", 0
	}
	limit := BoundedCap(c, total, len(usable))
	for i, n := range usable {
		if load(n)+1 <= limit {
			return n, i
		}
	}
	best := 0
	for i, n := range usable {
		if load(n) < load(usable[best]) {
			best = i
		}
	}
	return usable[best], best
}
