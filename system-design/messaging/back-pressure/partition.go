// Back-pressure across a broker, and partitions.
//
// A broker (Kafka, Pulsar, Kinesis) decouples the producer from the
// consumer: the producer appends to a durable log and never sees the
// consumer's speed. The queue is the log itself, so the back-pressure
// signal becomes consumer lag (log end offset minus committed offset) and
// the consumer protects its own memory by pausing the partitions whose
// local buffers are full and resuming them when they have drained, the way
// Kafka's KafkaConsumer.pause/resume is used. Lag then grows on the broker,
// on disk, where it is cheap; alerts and autoscalers watch it.
//
// PartitionBuffers keeps one bounded buffer per partition with a high and
// a low watermark. Per-partition buffers matter when one partition is hot:
// with one shared buffer, the hot partition fills it and the consumer stops
// fetching every partition (head-of-line blocking); with one buffer each,
// only the hot partition is paused.
//
// AssignRange and AssignSticky spread partitions over the consumers of a
// group, and Moved counts what a rebalance moved (each moved partition
// pauses while its new owner starts).
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"sort"
)

// PartitionBuffers holds fetched messages per partition. Not safe for
// concurrent use (one consumer owns it).
type PartitionBuffers[T any] struct {
	high, low int
	shared    bool // one buffer for every partition (the head-of-line variant)
	bufs      map[int]*deque[T]
	paused    map[int]bool
	total     int
	Pauses    int
	Resumes   int
}

// NewPartitionBuffers pauses a partition when its buffer reaches high and
// resumes it when it is down to low. With shared, the watermarks apply to
// the total over all partitions, and pausing pauses all of them.
func NewPartitionBuffers[T any](high, low int, shared bool) *PartitionBuffers[T] {
	if low >= high {
		low = high / 2
	}
	return &PartitionBuffers[T]{high: high, low: low, shared: shared, bufs: map[int]*deque[T]{}, paused: map[int]bool{}}
}

func (b *PartitionBuffers[T]) buf(p int) *deque[T] {
	d := b.bufs[p]
	if d == nil {
		d = &deque[T]{}
		b.bufs[p] = d
	}
	return d
}

// Paused reports whether partition p should not be fetched now.
func (b *PartitionBuffers[T]) Paused(p int) bool {
	if b.shared {
		return b.paused[-1]
	}
	return b.paused[p]
}

// Add stores fetched messages of partition p and pauses it (or, shared,
// everything) at the high watermark.
func (b *PartitionBuffers[T]) Add(p int, items ...T) {
	d := b.buf(p)
	for _, it := range items {
		d.pushBack(it)
	}
	b.total += len(items)
	key, n := p, d.len()
	if b.shared {
		key, n = -1, b.total
	}
	if n >= b.high && !b.paused[key] {
		b.paused[key] = true
		b.Pauses++
	}
}

// Pop removes the oldest message of partition p and resumes it at the low
// watermark.
func (b *PartitionBuffers[T]) Pop(p int) (T, bool) {
	var zero T
	d := b.bufs[p]
	if d == nil || d.len() == 0 {
		return zero, false
	}
	it := d.popFront()
	b.total--
	key, n := p, d.len()
	if b.shared {
		key, n = -1, b.total
	}
	if b.paused[key] && n <= b.low {
		b.paused[key] = false
		b.Resumes++
	}
	return it, true
}

// Len is the buffered messages of partition p.
func (b *PartitionBuffers[T]) Len(p int) int {
	if d := b.bufs[p]; d != nil {
		return d.len()
	}
	return 0
}

// Total is the buffered messages over all partitions.
func (b *PartitionBuffers[T]) Total() int { return b.total }

// PausedPartitions lists the paused partitions among ps.
func (b *PartitionBuffers[T]) PausedPartitions(ps []int) []int {
	var out []int
	for _, p := range ps {
		if b.Paused(p) {
			out = append(out, p)
		}
	}
	return out
}

// Lag is consumer lag for one partition: messages in the log that the
// group has not committed yet.
func Lag(logEnd, committed int64) int64 {
	if committed > logEnd {
		return 0
	}
	return logEnd - committed
}

// AssignRange gives each consumer a contiguous range of partitions, like
// Kafka's RangeAssignor (consumers sorted by name, the first ones get one
// extra when it does not divide).
func AssignRange(partitions int, consumers []string) map[string][]int {
	cs := append([]string(nil), consumers...)
	sort.Strings(cs)
	out := map[string][]int{}
	if len(cs) == 0 {
		return out
	}
	per, extra := partitions/len(cs), partitions%len(cs)
	p := 0
	for i, c := range cs {
		n := per
		if i < extra {
			n++
		}
		for j := 0; j < n; j++ {
			out[c] = append(out[c], p)
			p++
		}
	}
	return out
}

// AssignSticky rebalances prev onto consumers moving as few partitions as
// possible: consumers that stay keep what they had up to their fair share,
// and only the surplus and the partitions of departed consumers move (the
// goal of Kafka's StickyAssignor and of cooperative rebalancing).
func AssignSticky(prev map[string][]int, partitions int, consumers []string) map[string][]int {
	cs := append([]string(nil), consumers...)
	sort.Strings(cs)
	out := map[string][]int{}
	if len(cs) == 0 {
		return out
	}
	// The shares that are one larger go to the consumers that own the most
	// now (then by name): given by name alone, they would take a partition
	// away from a consumer that could have kept it.
	byOwned := append([]string(nil), cs...)
	sort.SliceStable(byOwned, func(i, j int) bool { return len(prev[byOwned[i]]) > len(prev[byOwned[j]]) })
	per, extra := partitions/len(cs), partitions%len(cs)
	quota := map[string]int{}
	for i, c := range byOwned {
		quota[c] = per
		if i < extra {
			quota[c]++
		}
	}
	owned := map[int]bool{}
	for _, c := range cs {
		ps := append([]int(nil), prev[c]...)
		sort.Ints(ps)
		for _, p := range ps {
			if p < partitions && len(out[c]) < quota[c] && !owned[p] {
				out[c] = append(out[c], p)
				owned[p] = true
			}
		}
	}
	var free []int
	for p := 0; p < partitions; p++ {
		if !owned[p] {
			free = append(free, p)
		}
	}
	for _, c := range cs {
		for len(out[c]) < quota[c] && len(free) > 0 {
			out[c] = append(out[c], free[0])
			free = free[1:]
		}
		sort.Ints(out[c])
	}
	return out
}

// Moved counts partitions whose owner differs between two assignments.
func Moved(prev, next map[string][]int) int {
	owner := map[int]string{}
	for c, ps := range prev {
		for _, p := range ps {
			owner[p] = c
		}
	}
	n := 0
	for c, ps := range next {
		for _, p := range ps {
			if owner[p] != c {
				n++
			}
		}
	}
	return n
}
