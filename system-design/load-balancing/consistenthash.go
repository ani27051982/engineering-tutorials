// Consistent-hash load-balancing strategy with virtual nodes that keeps each
// request key, such as a client IP, on the same backend.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"hash/fnv"
	"sort"
	"strconv"
	"sync"
)

// ConsistentHash maps a request key (client IP, user id, cache key) to a
// backend so that the same key keeps landing on the same backend, and so
// that adding or removing one backend only moves about 1/N of the keys.
//
// Each backend is placed on a hash ring many times ("virtual nodes", or
// replicas). A key is hashed onto the same ring and served by the first
// backend point clockwise from it. Virtual nodes smooth out the otherwise
// lumpy distribution you get from a handful of points.
//
// When to pick it: you need affinity, for example a per-backend cache or
// in-memory sessions (IP hash is this strategy with the client IP as key).
// Trade-off: a hot key overloads its backend, and affinity is lost for the
// keys that move when the pool changes.
//
// Compare with hash(key) % N, which moves almost every key when N changes.
type ConsistentHash struct {
	mu       sync.RWMutex
	replicas int
	ring     []uint32            // sorted virtual-node hashes
	owner    map[uint32]*Backend // virtual-node hash -> backend
	members  map[string]*Backend
}

// NewConsistentHash creates a ring with replicas virtual nodes per backend.
// 100-200 replicas is a common choice; values below 1 become 1.
func NewConsistentHash(replicas int, backends ...*Backend) *ConsistentHash {
	if replicas < 1 {
		replicas = 1
	}
	c := &ConsistentHash{replicas: replicas, owner: map[uint32]*Backend{}, members: map[string]*Backend{}}
	for _, b := range backends {
		c.Add(b)
	}
	return c
}

// NewIPHash is consistent hashing used with the client IP as the key. It is
// a separate constructor only so that the name in logs says what it is for.
func NewIPHash(backends ...*Backend) *ConsistentHash {
	return NewConsistentHash(160, backends...)
}

// hashKey is 32-bit FNV-1a followed by the murmur3 finaliser. FNV is fast
// and stable across runs and platforms (unlike Go's map hash), but on short,
// similar strings such as "a#0", "a#1" its output bits are poorly mixed and
// virtual nodes clump together; the finaliser spreads them over the whole
// ring. Not for security.
func hashKey(s string) uint32 {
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

// Name implements Strategy.
func (c *ConsistentHash) Name() string { return "consistent-hash" }

// Add places a backend on the ring. Adding a name that is already present
// is a no-op.
func (c *ConsistentHash) Add(b *Backend) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if _, ok := c.members[b.Name]; ok {
		return
	}
	c.members[b.Name] = b
	for i := 0; i < c.replicas; i++ {
		h := hashKey(b.Name + "#" + strconv.Itoa(i))
		// On the (rare) collision of two virtual nodes the first owner
		// keeps the point, so the ring stays deterministic.
		if _, taken := c.owner[h]; taken {
			continue
		}
		c.owner[h] = b
		c.ring = append(c.ring, h)
	}
	sort.Slice(c.ring, func(i, j int) bool { return c.ring[i] < c.ring[j] })
}

// Remove takes a backend off the ring.
func (c *ConsistentHash) Remove(name string) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if _, ok := c.members[name]; !ok {
		return
	}
	delete(c.members, name)
	kept := c.ring[:0]
	for _, h := range c.ring {
		if c.owner[h].Name == name {
			delete(c.owner, h)
			continue
		}
		kept = append(kept, h)
	}
	c.ring = kept
}

// Pick implements Strategy. If the owner of the key is not alive the
// search continues clockwise, so only the keys of the dead backend move,
// and they spread over the other backends instead of all landing on one.
func (c *ConsistentHash) Pick(key string, alive func(*Backend) bool) (*Backend, error) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	n := len(c.ring)
	if n == 0 {
		return nil, ErrNoBackend
	}
	h := hashKey(key)
	// First point >= h. If h is past the last point, the search must wrap
	// around to index 0: the ring is a circle, not a line.
	start := sort.Search(n, func(i int) bool { return c.ring[i] >= h })
	for i := 0; i < n; i++ {
		b := c.owner[c.ring[(start+i)%n]]
		if isAlive(alive, b) {
			return b, nil
		}
	}
	return nil, ErrNoBackend
}

// Members returns the backends on the ring, sorted by name.
func (c *ConsistentHash) Members() []*Backend {
	c.mu.RLock()
	defer c.mu.RUnlock()
	out := make([]*Backend, 0, len(c.members))
	for _, b := range c.members {
		out = append(out, b)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Name < out[j].Name })
	return out
}
