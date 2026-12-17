// Generic min-priority queue on a binary heap that stays first-in first-out
// among equal priorities by ordering on a sequence number.
//
// Author: Animesh Kumar Dubey

package heap

// Item is one entry of a PriorityQueue: lower Priority comes out first.
type Item[V any] struct {
	Priority int
	Value    V
}

// pqEntry is an Item plus the sequence number that makes the queue stable.
type pqEntry[V any] struct {
	item Item[V]
	seq  uint64
}

// PriorityQueue is a MIN-priority queue of (priority, value) items that is
// FIFO among equal priorities: of two items with the same priority, the one
// pushed first comes out first.
//
// A binary heap on its own is NOT stable: sifting swaps elements past equal
// ones, so equal priorities come out in a scrambled order. The fix is to
// order entries by (priority, sequence number), where the sequence number is
// a per-queue counter incremented on every push (never reset). No two
// entries share a sequence number, so the order is total and deterministic.
//
// The zero value is not ready to use; call NewPriorityQueue.
type PriorityQueue[V any] struct {
	h   binaryHeap[pqEntry[V]]
	seq uint64
}

// NewPriorityQueue returns an empty priority queue.
func NewPriorityQueue[V any]() *PriorityQueue[V] {
	return &PriorityQueue[V]{h: binaryHeap[pqEntry[V]]{before: func(a, b pqEntry[V]) bool {
		if a.item.Priority != b.item.Priority {
			return a.item.Priority < b.item.Priority
		}
		return a.seq < b.seq // equal priorities: first in, first out
	}}}
}

// Push adds value with the given priority.
//
// Complexity: O(log n).
func (q *PriorityQueue[V]) Push(priority int, value V) {
	q.h.push(pqEntry[V]{item: Item[V]{priority, value}, seq: q.seq})
	q.seq++
}

// Pop removes and returns the item with the lowest priority (the earliest
// pushed among ties), or ErrEmpty.
//
// Complexity: O(log n).
func (q *PriorityQueue[V]) Pop() (Item[V], error) {
	e, err := q.h.pop()
	return e.item, err
}

// Peek returns the item Pop would return, without removing it, or ErrEmpty.
//
// Complexity: O(1).
func (q *PriorityQueue[V]) Peek() (Item[V], error) {
	e, err := q.h.peek()
	return e.item, err
}

// Drain pops every item and returns them in pop order; the queue is empty
// afterwards.
//
// Complexity: O(n log n).
func (q *PriorityQueue[V]) Drain() []Item[V] {
	entries := q.h.drain()
	out := make([]Item[V], len(entries))
	for i, e := range entries {
		out[i] = e.item
	}
	return out
}

// Size returns the number of items.
//
// Complexity: O(1).
func (q *PriorityQueue[V]) Size() int { return len(q.h.items) }

// IsEmpty reports whether the queue has no items.
//
// Complexity: O(1).
func (q *PriorityQueue[V]) IsEmpty() bool { return len(q.h.items) == 0 }
