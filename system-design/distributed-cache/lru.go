// Plain least-recently-used map, a hash map plus recency-ordered linked list,
// shared by the node store and the near cache.
//
// Author: Animesh Kumar Dubey

package dcache

import "container/list"

// lru is a plain least-recently-used map shared by the node store and the
// client's near cache: a hash map for O(1) lookup plus a doubly linked list
// kept in recency order, front = most recently used. It is not safe for
// concurrent use; its owners hold their own locks.
type lru[V any] struct {
	capacity int
	order    *list.List               // of *lruItem[V]
	items    map[string]*list.Element // key -> element in order
}

type lruItem[V any] struct {
	key   string
	value V
}

func newLRU[V any](capacity int) *lru[V] {
	if capacity < 1 {
		capacity = 1
	}
	return &lru[V]{capacity: capacity, order: list.New(), items: map[string]*list.Element{}}
}

// get returns the value and marks the key most recently used.
func (l *lru[V]) get(key string) (V, bool) {
	e, ok := l.items[key]
	if !ok {
		var zero V
		return zero, false
	}
	l.order.MoveToFront(e)
	return e.Value.(*lruItem[V]).value, true
}

// peek returns the value without changing recency.
func (l *lru[V]) peek(key string) (V, bool) {
	e, ok := l.items[key]
	if !ok {
		var zero V
		return zero, false
	}
	return e.Value.(*lruItem[V]).value, true
}

// put inserts or replaces key and returns how many entries were evicted
// to stay within capacity (0 or 1).
func (l *lru[V]) put(key string, v V) int {
	if e, ok := l.items[key]; ok {
		e.Value.(*lruItem[V]).value = v
		l.order.MoveToFront(e)
		return 0
	}
	l.items[key] = l.order.PushFront(&lruItem[V]{key, v})
	if l.order.Len() <= l.capacity {
		return 0
	}
	oldest := l.order.Back()
	l.order.Remove(oldest)
	delete(l.items, oldest.Value.(*lruItem[V]).key)
	return 1
}

// remove deletes key and reports whether it was present.
func (l *lru[V]) remove(key string) bool {
	e, ok := l.items[key]
	if !ok {
		return false
	}
	l.order.Remove(e)
	delete(l.items, key)
	return true
}

func (l *lru[V]) len() int { return l.order.Len() }

// keys returns keys from most to least recently used.
func (l *lru[V]) keys() []string {
	out := make([]string, 0, l.order.Len())
	for e := l.order.Front(); e != nil; e = e.Next() {
		out = append(out, e.Value.(*lruItem[V]).key)
	}
	return out
}
