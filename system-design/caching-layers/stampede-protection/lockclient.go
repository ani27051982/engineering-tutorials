// LockClient is how an app instance talks to the lease service over the
// network: every call costs a round trip (set with SetLatency to make the
// lock service slow), honours the caller's deadline, and releases a lease
// that is granted after the caller gave up. Without that last step a slow
// lock service would leave orphan leases that block every other instance
// until they expire.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"context"
	"sync"
	"sync/atomic"
	"time"
)

// LockClient wraps a LeaseService with network latency and timeouts.
type LockClient struct {
	svc   *LeaseService
	clock Clock

	mu      sync.Mutex
	latency time.Duration

	timeouts     atomic.Uint64
	lateReleased atomic.Uint64
}

// NewLockClient talks to svc; clock stamps the lease times.
func NewLockClient(svc *LeaseService, clock Clock) *LockClient {
	return &LockClient{svc: svc, clock: clockOrReal(clock)}
}

// SetLatency sets the round-trip time of every call.
func (c *LockClient) SetLatency(d time.Duration) {
	c.mu.Lock()
	c.latency = d
	c.mu.Unlock()
}

// Latency returns the round-trip time of every call.
func (c *LockClient) Latency() time.Duration {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.latency
}

func sleep(d time.Duration) {
	if d > 0 {
		time.Sleep(d)
	}
}

// Acquire asks for the lease on key. The request reaches the service after
// half the round trip and the answer comes back after the other half. If
// ctx ends first, Acquire returns ctx.Err() and, should the late answer be
// a grant, releases it.
func (c *LockClient) Acquire(ctx context.Context, key, holder string, ttl time.Duration) (LeaseReply, error) {
	half := c.Latency() / 2
	if half == 0 { // in-process call: no goroutine needed
		if err := ctx.Err(); err != nil {
			c.timeouts.Add(1)
			return LeaseReply{}, err
		}
		return c.svc.Acquire(key, holder, ttl, c.clock.Now()), nil
	}
	ch := make(chan LeaseReply, 1)
	go func() {
		sleep(half)
		r := c.svc.Acquire(key, holder, ttl, c.clock.Now())
		sleep(half)
		ch <- r
	}()
	select {
	case r := <-ch:
		return r, nil
	case <-ctx.Done():
		c.timeouts.Add(1)
		go func() {
			if r := <-ch; r.Granted {
				c.svc.Release(key, r.Token, c.clock.Now())
				c.lateReleased.Add(1)
			}
		}()
		return LeaseReply{}, ctx.Err()
	}
}

// Release frees the lease (one way: half a round trip).
func (c *LockClient) Release(key string, token uint64) {
	sleep(c.Latency() / 2)
	c.svc.Release(key, token, c.clock.Now())
}

// Timeouts returns how many Acquire calls gave up.
func (c *LockClient) Timeouts() uint64 { return c.timeouts.Load() }

// LateReleased returns how many leases granted after a timeout were released.
func (c *LockClient) LateReleased() uint64 { return c.lateReleased.Load() }
