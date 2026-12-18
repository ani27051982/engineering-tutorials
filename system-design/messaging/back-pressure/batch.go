// Batching and the numbers of capacity planning.
//
// A write to a sink has a fixed cost (a round trip, a commit, an fsync)
// and a cost per message. Batching spreads the fixed cost over many
// messages, which raises the sink's capacity, at the price of waiting for
// the batch to fill: a Batcher flushes when it has Size messages or when
// the oldest has waited Linger, whichever comes first (Kafka producers call
// these batch.size and linger.ms).
//
// Little's law and the buffer formulas below are what the README's
// capacity planning uses.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"math"
	"time"
)

// Batcher groups items into batches by size and by age. Not safe for
// concurrent use.
type Batcher[T any] struct {
	Size   int
	Linger time.Duration
	items  []T
	oldest time.Time
}

// NewBatcher flushes at size items or after linger.
func NewBatcher[T any](size int, linger time.Duration) *Batcher[T] {
	if size < 1 {
		size = 1
	}
	return &Batcher[T]{Size: size, Linger: linger}
}

// Add appends item at now and returns a full batch if this filled it.
func (b *Batcher[T]) Add(now time.Time, item T) []T {
	if len(b.items) == 0 {
		b.oldest = now
	}
	b.items = append(b.items, item)
	if len(b.items) >= b.Size {
		return b.flush()
	}
	return nil
}

// Due returns the batch if its oldest item has waited Linger by now.
func (b *Batcher[T]) Due(now time.Time) []T {
	if len(b.items) > 0 && now.Sub(b.oldest) >= b.Linger {
		return b.flush()
	}
	return nil
}

// Deadline is when the current batch must be flushed (zero if empty).
func (b *Batcher[T]) Deadline() time.Time {
	if len(b.items) == 0 {
		return time.Time{}
	}
	return b.oldest.Add(b.Linger)
}

// Flush returns whatever is pending.
func (b *Batcher[T]) Flush() []T {
	if len(b.items) == 0 {
		return nil
	}
	return b.flush()
}

// Len is the pending items.
func (b *Batcher[T]) Len() int { return len(b.items) }

func (b *Batcher[T]) flush() []T {
	out := b.items
	b.items = nil
	return out
}

// WriteCost is the time one write of n messages takes: overhead + n x perMessage.
func WriteCost(n int, overhead, perMessage time.Duration) time.Duration {
	return overhead + time.Duration(n)*perMessage
}

// BatchCapacity is the messages per second one writer can do with batches
// of n: n / WriteCost(n).
func BatchCapacity(n int, overhead, perMessage time.Duration) float64 {
	return float64(n) / WriteCost(n, overhead, perMessage).Seconds()
}

// LittlesLaw is L = lambda x W: the average number in a stable system is
// the arrival rate times the average time each spends in it.
func LittlesLaw(ratePerSecond float64, w time.Duration) float64 { return ratePerSecond * w.Seconds() }

// QueueWait is how long a message that joins a queue of depth messages
// waits when the queue drains at drainRate per second (Little's law solved
// for W).
func QueueWait(depth int, drainRate float64) time.Duration {
	if drainRate <= 0 {
		return time.Duration(math.MaxInt64)
	}
	return time.Duration(float64(depth) / drainRate * float64(time.Second))
}

// BurstBacklog is the backlog a burst leaves when it arrives faster than
// the drain: (burstRate - drainRate) x burst length, or 0.
func BurstBacklog(burstRate, drainRate float64, burst time.Duration) float64 {
	return math.Max(0, (burstRate-drainRate)*burst.Seconds())
}

// DrainTime is how long a backlog takes to clear when arrivals continue at
// arrivalRate and the drain runs at drainRate (forever if it cannot keep up).
func DrainTime(backlog, drainRate, arrivalRate float64) time.Duration {
	if drainRate <= arrivalRate {
		return time.Duration(math.MaxInt64)
	}
	return time.Duration(backlog / (drainRate - arrivalRate) * float64(time.Second))
}

// BufferForLatency is the largest buffer that keeps the queueing delay
// under maxWait at the drain rate. Anything beyond it only adds latency:
// a message that would wait longer than its deadline is better rejected
// at the door.
func BufferForLatency(drainRate float64, maxWait time.Duration) int {
	return int(drainRate * maxWait.Seconds())
}
