// Consistency choices for a load balancer: what affinity buys (read your
// writes from a per-backend cache) and what its absence allows (a stale
// read), shown on a tiny in-memory "session cache" per backend.
//
// Author: Animesh Kumar Dubey

package lb

import (
	"math/rand/v2"
	"testing"
)

// sessionCache is a per-backend write-through cache in front of a shared
// store that replicates to other backends' caches only on a miss: the
// typical in-process cache that makes sticky routing matter.
type sessionCache map[*Backend]map[string]string

func (c sessionCache) write(b *Backend, store map[string]string, k, v string) {
	store[k] = v
	if c[b] == nil {
		c[b] = map[string]string{}
	}
	c[b][k] = v
}

func (c sessionCache) read(b *Backend, store map[string]string, k string) string {
	if v, ok := c[b][k]; ok {
		return v // may be stale: nobody invalidates other backends' caches
	}
	if c[b] == nil {
		c[b] = map[string]string{}
	}
	c[b][k] = store[k]
	return store[k]
}

// readYourWrites counts how often a user reads back something other than
// what they just wrote, routing every request with s.
func readYourWrites(s Strategy) int {
	cache, store := sessionCache{}, map[string]string{}
	stale := 0
	for round := 0; round < 20; round++ {
		for u := 0; u < 10; u++ {
			key := "user-" + string(rune('a'+u))
			v := key + "@" + string(rune('A'+round))
			wb, _ := s.Pick(key, nil)
			cache.write(wb, store, key, v)
			rb, _ := s.Pick(key, nil)
			if cache.read(rb, store, key) != v {
				stale++
			}
		}
	}
	return stale
}

// Anomaly: with round robin the read lands on another backend whose cache
// still holds an older value, so the user does not see their own write.
func TestStaleReadWithoutAffinity(t *testing.T) {
	if n := readYourWrites(NewRoundRobin(pool(3)...)); n == 0 {
		t.Fatal("expected stale reads without affinity")
	}
	if n := readYourWrites(NewPowerOfTwoChoices(rand.New(rand.NewPCG(1, 1)), pool(3)...)); n == 0 {
		t.Fatal("expected stale reads with P2C too")
	}
}

// The chosen model: consistent hashing pins a user to one backend, so the
// user always reads their own writes (read-your-writes) as long as the
// pool does not change.
func TestReadYourWritesWithConsistentHash(t *testing.T) {
	if n := readYourWrites(NewConsistentHash(160, pool(3)...)); n != 0 {
		t.Fatalf("%d stale reads with affinity", n)
	}
}
