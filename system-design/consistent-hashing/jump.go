// Jump consistent hash, mapping a 64-bit key to a numbered bucket with no
// table, and a Jump locator over named nodes.
//
// Author: Animesh Kumar Dubey

package chash

// JumpHash is jump consistent hash (Lamping and Veach, Google, 2014). It
// maps a 64-bit key to a bucket in [0, buckets) with no table at all: a few
// multiplications per "jump", O(log buckets) of them on average.
//
// It is perfectly balanced and moves the minimum when buckets grows from N
// to N+1: exactly the keys that now land in bucket N, about 1/(N+1). The
// catch is that buckets are numbered: you can only add or remove the
// highest-numbered one. Removing a node from the middle means renumbering,
// which moves many keys, so jump hash suits storage shards that are only
// ever appended (each bucket itself replicated), not a cache fleet where
// any machine can die.
//
// It returns -1 when buckets < 1.
func JumpHash(key uint64, buckets int) int {
	if buckets < 1 {
		return -1
	}
	var b, j int64 = -1, 0
	for j < int64(buckets) {
		b = j
		// A 64-bit linear congruential step gives the next pseudo-random
		// value for this key; the jump to the next candidate bucket is
		// (b+1) / u for a uniform u in (0, 1], built from the top 31 bits.
		key = key*2862933555777941757 + 1
		j = int64(float64(b+1) * (float64(int64(1)<<31) / float64((key>>33)+1)))
	}
	return int(b)
}

// Jump places string keys into numbered buckets with JumpHash(Hash64(key)).
// Buckets are named by the nodes slice: bucket i is nodes[i].
type Jump struct {
	nodes []string
}

// NewJump creates a jump-hash locator over nodes, in order.
func NewJump(nodes ...string) *Jump {
	return &Jump{nodes: append([]string(nil), nodes...)}
}

// Get implements Locator.
func (j *Jump) Get(key string) (string, error) {
	if len(j.nodes) == 0 {
		return "", ErrEmptyRing
	}
	return j.nodes[JumpHash(Hash64(key), len(j.nodes))], nil
}
