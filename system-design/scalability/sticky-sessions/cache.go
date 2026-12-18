// A small LRU cache: the per-backend cache of user data (profile,
// permissions, recent documents) that affinity keeps warm. With affinity a
// backend sees a quarter of the users and keeps most of them cached; without
// it every backend sees every user and the same cache holds a smaller share.
// That hit rate is the real reason to use sticky sessions.
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"container/list"
	"sync"
)

// LRU is a fixed-size least-recently-used set of keys. Safe for concurrent use.
type LRU struct {
	mu           sync.Mutex
	cap          int
	order        *list.List
	byKey        map[string]*list.Element
	hits, misses uint64
}

// NewLRU returns a cache that holds up to capacity keys.
func NewLRU(capacity int) *LRU {
	if capacity < 1 {
		capacity = 1
	}
	return &LRU{cap: capacity, order: list.New(), byKey: map[string]*list.Element{}}
}

// Touch looks a key up, inserting it on a miss (the backend fetched it),
// and reports whether it was a hit.
func (c *LRU) Touch(key string) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if e, ok := c.byKey[key]; ok {
		c.order.MoveToFront(e)
		c.hits++
		return true
	}
	c.misses++
	c.byKey[key] = c.order.PushFront(key)
	if c.order.Len() > c.cap {
		old := c.order.Back()
		c.order.Remove(old)
		delete(c.byKey, old.Value.(string))
	}
	return false
}

// Stats returns hits and misses so far.
func (c *LRU) Stats() (hits, misses uint64) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.hits, c.misses
}

// Len returns the number of cached keys.
func (c *LRU) Len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.order.Len()
}
