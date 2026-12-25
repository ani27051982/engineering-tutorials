// Package vclock is a virtual clock with tasks. Real goroutines run on it,
// but only one at a time: when a task sleeps, the task whose time comes next
// goes on, and the clock jumps to that time. So routers, movers and clients
// can overlap as they do in production, an hour takes milliseconds, and the
// same input gives the same order of events every time.
//
// A task must not hold a lock while it sleeps, and must wait for another
// task by sleeping and looking again, not on a channel.
//
// Author: Animesh Kumar Dubey
package vclock

import (
	"container/heap"
	"context"
	"sync"
	"time"
)

// Epoch is where every virtual clock starts. A fixed date keeps golden files
// free of real ones.
var Epoch = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

type sleeper struct {
	at   time.Time
	seq  int
	wake chan struct{}
}

type sleepers []sleeper

func (s sleepers) Len() int { return len(s) }
func (s sleepers) Less(i, j int) bool {
	if !s[i].at.Equal(s[j].at) {
		return s[i].at.Before(s[j].at)
	}
	return s[i].seq < s[j].seq
}
func (s sleepers) Swap(i, j int) { s[i], s[j] = s[j], s[i] }

// Push is for container/heap.
func (s *sleepers) Push(x any) { *s = append(*s, x.(sleeper)) }

// Pop is for container/heap.
func (s *sleepers) Pop() any {
	old := *s
	last := old[len(old)-1]
	*s = old[:len(old)-1]
	return last
}

// Clock is the virtual clock. It satisfies cells.Clock.
type Clock struct {
	mu      sync.Mutex
	now     time.Time
	seq     int
	waiting sleepers
	yield   chan struct{} // a running task has gone to sleep or ended
	running bool          // a task is running, so Sleep is called by a task
}

// New returns a clock that shows Epoch.
func New() *Clock { return &Clock{now: Epoch, yield: make(chan struct{})} }

// Now returns the virtual time.
func (c *Clock) Now() time.Time {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.now
}

// Since returns the time that has passed since Epoch.
func (c *Clock) Since() time.Duration { return c.Now().Sub(Epoch) }

func (c *Clock) park(at time.Time) chan struct{} {
	wake := make(chan struct{})
	c.mu.Lock()
	defer c.mu.Unlock()
	c.seq++
	heap.Push(&c.waiting, sleeper{at, c.seq, wake})
	return wake
}

// Go adds a task. It starts when the clock runs and the present task sleeps.
func (c *Clock) Go(f func()) {
	wake := c.park(c.Now())
	go func() {
		<-wake
		f()
		c.yield <- struct{}{}
	}()
}

// Run runs the tasks until all of them have ended.
func (c *Clock) Run() { c.run(func(time.Time) bool { return true }) }

// RunFor runs the tasks for d of virtual time and leaves the others asleep.
func (c *Clock) RunFor(d time.Duration) {
	end := c.Now().Add(d)
	c.run(func(at time.Time) bool { return !at.After(end) })
	c.mu.Lock()
	defer c.mu.Unlock()
	c.now = end
}

func (c *Clock) run(due func(time.Time) bool) {
	for {
		c.mu.Lock()
		if len(c.waiting) == 0 || !due(c.waiting[0].at) {
			c.mu.Unlock()
			return
		}
		next := heap.Pop(&c.waiting).(sleeper)
		c.now = next.at
		c.running = true
		c.mu.Unlock()
		close(next.wake)
		<-c.yield
		c.mu.Lock()
		c.running = false
		c.mu.Unlock()
	}
}

type deadline struct{}

// WithTimeout sets a virtual deadline that Sleep obeys. An earlier one that
// ctx already has stays in force.
func (c *Clock) WithTimeout(ctx context.Context, d time.Duration) (context.Context, context.CancelFunc) {
	end := c.Now().Add(d)
	if old, ok := ctx.Value(deadline{}).(time.Time); ok && old.Before(end) {
		end = old
	}
	return context.WithCancel(context.WithValue(ctx, deadline{}, end))
}

// Sleep lets d of virtual time pass, or the time to the virtual deadline of
// ctx, and then returns context.DeadlineExceeded. Outside of Run it just
// moves the clock.
func (c *Clock) Sleep(ctx context.Context, d time.Duration) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	var err error
	if end, ok := ctx.Value(deadline{}).(time.Time); ok {
		if left := end.Sub(c.Now()); left <= d {
			d, err = max(left, 0), context.DeadlineExceeded
		}
	}
	c.mu.Lock()
	task := c.running
	if !task {
		c.now = c.now.Add(max(d, 0))
	}
	c.mu.Unlock()
	if task {
		wake := c.park(c.Now().Add(max(d, 0)))
		c.yield <- struct{}{}
		<-wake
	}
	if e := ctx.Err(); e != nil {
		return e
	}
	return err
}
