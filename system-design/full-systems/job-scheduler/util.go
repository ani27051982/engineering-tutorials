// Small shared helpers: a generic priority queue, stable hashing and
// deterministic per-job offsets.
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"container/heap"
	"hash/fnv"
	"time"
)

// pq is a binary heap ordered by less.
type pq[T any] struct {
	items []T
	less  func(a, b T) bool
}

func newPQ[T any](less func(a, b T) bool) *pq[T] { return &pq[T]{less: less} }

func (q *pq[T]) Len() int           { return len(q.items) }
func (q *pq[T]) Less(i, j int) bool { return q.less(q.items[i], q.items[j]) }
func (q *pq[T]) Swap(i, j int)      { q.items[i], q.items[j] = q.items[j], q.items[i] }
func (q *pq[T]) Push(x any)         { q.items = append(q.items, x.(T)) }
func (q *pq[T]) Pop() any {
	n := len(q.items) - 1
	x := q.items[n]
	var zero T
	q.items[n] = zero
	q.items = q.items[:n]
	return x
}
func (q *pq[T]) push(x T) { heap.Push(q, x) }
func (q *pq[T]) pop() T   { return heap.Pop(q).(T) }
func (q *pq[T]) peek() T  { return q.items[0] }

// hash64 is FNV-1a over the parts, separated so ("ab","c") != ("a","bc").
func hash64(parts ...string) uint64 {
	h := fnv.New64a()
	for _, p := range parts {
		h.Write([]byte(p))
		h.Write([]byte{0})
	}
	return mix64(h.Sum64())
}

// mix64 is the splitmix64 finaliser: FNV alone clusters short similar keys.
func mix64(x uint64) uint64 {
	x ^= x >> 30
	x *= 0xbf58476d1ce4e5b9
	x ^= x >> 27
	x *= 0x94d049bb133111eb
	x ^= x >> 31
	return x
}

// SpreadOffset is a deterministic offset in [0, window) for one fire of one
// job: the same job and fire time always get the same offset, so every
// scheduler node and every retry agrees. The fire time is part of the hash,
// so the offset differs from day to day (the "H" in a Jenkins schedule is one
// fixed value per job).
func SpreadOffset(jobID string, nominal time.Time, window time.Duration) time.Duration {
	if window <= 0 {
		return 0
	}
	ms := window.Milliseconds()
	if ms <= 0 {
		return 0
	}
	return time.Duration(hash64(jobID, nominal.UTC().Format(time.RFC3339Nano))%uint64(ms)) * time.Millisecond
}
