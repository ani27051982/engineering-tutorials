// Credit-based flow control: the receiver says how much it can take and
// the sender never sends more. Two shapes of the same idea:
//
//   - Credits is demand counted in messages, as in Reactive Streams: the
//     subscriber calls request(n), the publisher may then emit n more
//     items and must stop at zero. Nothing is ever dropped and no buffer
//     can overflow, because the buffer size is the credit.
//   - SendWindow and RecvWindow are demand counted in bytes, as in HTTP/2
//     and gRPC (and, with a different encoding, TCP's receive window): the
//     sender may have at most `window` unacknowledged bytes; the receiver
//     sends a WINDOW_UPDATE once it has consumed enough (here: half the
//     window), so updates are batched instead of one per message.
//
// Across a network the credit takes a round trip to come back, so the
// throughput of one stream is at most window / RTT (the bandwidth-delay
// product). The credit_flow_control example measures it.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"sync"
)

// Credits is outstanding demand from a subscriber. Safe for concurrent use.
type Credits struct {
	mu        sync.Mutex
	available int64
	requested int64 // total ever requested
	used      int64 // total ever used
	waits     int64 // times a sender found no credit
	changed   chan struct{}
}

// NewCredits starts with initial credits (the subscriber's first request).
func NewCredits(initial int) *Credits {
	return &Credits{available: int64(initial), requested: int64(initial), changed: make(chan struct{})}
}

// Request adds n credits (reactive-streams request(n)). n <= 0 is ignored,
// as the Reactive Streams rules forbid non-positive requests.
func (c *Credits) Request(n int) {
	if n <= 0 {
		return
	}
	c.mu.Lock()
	c.available += int64(n)
	c.requested += int64(n)
	close(c.changed)
	c.changed = make(chan struct{})
	c.mu.Unlock()
}

// TryAcquire takes one credit if there is one.
func (c *Credits) TryAcquire() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.available <= 0 {
		c.waits++
		return false
	}
	c.available--
	c.used++
	return true
}

// Acquire waits for one credit or for ctx to end.
func (c *Credits) Acquire(ctx context.Context) error {
	waited := false
	for {
		c.mu.Lock()
		if c.available > 0 {
			c.available--
			c.used++
			c.mu.Unlock()
			return nil
		}
		if !waited {
			c.waits++
			waited = true
		}
		ch := c.changed
		c.mu.Unlock()
		select {
		case <-ch:
		case <-ctx.Done():
			return ctx.Err()
		}
	}
}

// Available returns the credits the sender may still use.
func (c *Credits) Available() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return int(c.available)
}

// CreditStats are the totals of a Credits.
type CreditStats struct {
	Available int64 `json:"available"`
	Requested int64 `json:"requested"`
	Used      int64 `json:"used"`
	Waits     int64 `json:"sender_waits"`
}

// Stats returns the totals.
func (c *Credits) Stats() CreditStats {
	c.mu.Lock()
	defer c.mu.Unlock()
	return CreditStats{Available: c.available, Requested: c.requested, Used: c.used, Waits: c.waits}
}

// SendWindow is the sender's view of an HTTP/2-style flow-control window.
// Not safe for concurrent use (one stream, one sender).
type SendWindow struct {
	available int64
}

// NewSendWindow starts with the initial window size (HTTP/2's default is
// 65,535 bytes).
func NewSendWindow(size int64) *SendWindow { return &SendWindow{available: size} }

// TrySend spends n bytes of window, or reports false (the sender waits).
func (w *SendWindow) TrySend(n int64) bool {
	if n > w.available {
		return false
	}
	w.available -= n
	return true
}

// Apply adds a WINDOW_UPDATE increment from the receiver.
func (w *SendWindow) Apply(increment int64) { w.available += increment }

// Available is how many bytes may be sent now.
func (w *SendWindow) Available() int64 { return w.available }

// RecvWindow is the receiver's side: it counts consumed bytes and decides
// when to send a WINDOW_UPDATE.
type RecvWindow struct {
	size      int64
	pending   int64 // consumed but not yet returned to the sender
	threshold int64
	updates   int
}

// NewRecvWindow returns a receiver window that sends an update once half
// of the window has been consumed (what most HTTP/2 implementations do;
// updating on every byte would double the packets).
func NewRecvWindow(size int64) *RecvWindow {
	t := size / 2
	if t < 1 {
		t = 1
	}
	return &RecvWindow{size: size, threshold: t}
}

// Consumed records n bytes processed by the application and returns the
// WINDOW_UPDATE increment to send now (0: not yet).
func (w *RecvWindow) Consumed(n int64) int64 {
	w.pending += n
	if w.pending < w.threshold {
		return 0
	}
	inc := w.pending
	w.pending = 0
	w.updates++
	return inc
}

// Updates is the number of WINDOW_UPDATE frames sent.
func (w *RecvWindow) Updates() int { return w.updates }

// MaxThroughput is the bandwidth-delay bound of one flow-controlled
// stream: at most window units per round trip.
func MaxThroughput(window float64, rttSeconds float64) float64 {
	if rttSeconds <= 0 {
		return 0
	}
	return window / rttSeconds
}

// WindowFor is the window needed to keep a stream at rate units per second
// over a round trip of rttSeconds (the bandwidth-delay product).
func WindowFor(rate, rttSeconds float64) float64 { return rate * rttSeconds }
