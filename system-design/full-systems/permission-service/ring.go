// The hash ring that sends every check about one object to the same check
// server, so that its cached answers are found again. When that server is
// gone, the next one on the ring takes over, and only its objects move. See
// the consistent-hashing lesson for weights, bounded load and membership.
//
// Author: Animesh Kumar Dubey

package permission

import (
	"hash/fnv"
	"sort"
	"strconv"
)

type ringPoint struct {
	hash uint64
	node int
}

// Ring places n nodes on a circle of hashes.
type Ring struct {
	points []ringPoint
	n      int
}

// pointsPerNode is how many places each node gets: more make the shares
// more even.
const pointsPerNode = 128

// NewRing creates a ring of the nodes 0 to n-1.
func NewRing(n int) *Ring {
	r := &Ring{n: n}
	for node := 0; node < n; node++ {
		for i := 0; i < pointsPerNode; i++ {
			r.points = append(r.points, ringPoint{hash64(strconv.Itoa(node) + "#" + strconv.Itoa(i)), node})
		}
	}
	sort.Slice(r.points, func(i, j int) bool { return r.points[i].hash < r.points[j].hash })
	return r
}

// hash64 is FNV-1a with a finaliser: FNV alone leaves names that differ in
// their last letter close together on the ring.
func hash64(s string) uint64 {
	h := fnv.New64a()
	h.Write([]byte(s))
	x := h.Sum64()
	x ^= x >> 33
	x *= 0xff51afd7ed558ccd
	x ^= x >> 33
	x *= 0xc4ceb9fe1a85ec53
	return x ^ x>>33
}

// Order returns all nodes in the order in which they should be asked for
// key: the owner first, then the ones that follow on the ring.
func (r *Ring) Order(key string) []int {
	h := hash64(key)
	start := sort.Search(len(r.points), func(i int) bool { return r.points[i].hash >= h })
	seen := make([]bool, r.n)
	out := make([]int, 0, r.n)
	for i := 0; len(out) < r.n; i++ {
		p := r.points[(start+i)%len(r.points)]
		if !seen[p.node] {
			seen[p.node] = true
			out = append(out, p.node)
		}
	}
	return out
}
