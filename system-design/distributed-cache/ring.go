// Compact immutable consistent-hash ring the cache client uses to pick the
// distinct replica nodes for each key.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"hash/fnv"
	"sort"
	"strconv"
)

// ring is the consistent-hash ring the client uses to shard keys. It is a
// compact copy of the Ring in ../consistent-hashing (same hash, same
// "<node>#<i>" virtual-node names, same distinct-node replica walk), kept
// here so this module has no dependencies; see that lesson for the full
// treatment. It is immutable after construction, so it needs no lock.
type ring struct {
	points []ringPoint // sorted by (hash, node)
	nodes  int
}

type ringPoint struct {
	hash uint32
	node string
}

func newRing(vnodes int, nodes []string) *ring {
	if vnodes < 1 {
		vnodes = 1
	}
	r := &ring{nodes: len(nodes)}
	for _, n := range nodes {
		for i := 0; i < vnodes; i++ {
			r.points = append(r.points, ringPoint{hash32(n + "#" + strconv.Itoa(i)), n})
		}
	}
	sort.Slice(r.points, func(i, j int) bool {
		if r.points[i].hash != r.points[j].hash {
			return r.points[i].hash < r.points[j].hash
		}
		return r.points[i].node < r.points[j].node
	})
	return r
}

// replicas returns the first n distinct nodes clockwise from key (fewer if
// the ring has fewer nodes). The first is the primary.
func (r *ring) replicas(key string, n int) []string {
	if len(r.points) == 0 {
		return nil
	}
	n = min(n, r.nodes)
	h := hash32(key)
	start := sort.Search(len(r.points), func(i int) bool { return r.points[i].hash >= h })
	out := make([]string, 0, n)
	seen := map[string]bool{}
	for i := 0; i < len(r.points) && len(out) < n; i++ {
		// Wrap past the top of the ring back to index 0.
		p := r.points[(start+i)%len(r.points)]
		if !seen[p.node] {
			seen[p.node] = true
			out = append(out, p.node)
		}
	}
	return out
}

// hash32 is FNV-1a 32 with the murmur3 finaliser, as in consistent-hashing.
func hash32(s string) uint32 {
	h := fnv.New32a()
	_, _ = h.Write([]byte(s))
	x := h.Sum32()
	x ^= x >> 16
	x *= 0x85ebca6b
	x ^= x >> 13
	x *= 0xc2b2ae35
	x ^= x >> 16
	return x
}
