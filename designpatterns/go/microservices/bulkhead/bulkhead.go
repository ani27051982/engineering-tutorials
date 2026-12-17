// Package bulkhead shows the Bulkhead pattern: every downstream dependency
// gets its own pool of concurrent-call slots and its own waiting queue, so a
// slow "payments" dependency that holds all of its slots cannot take any of
// "catalog"'s.
//
//	Acquire(id)  slot free                      -> Active   (runs now)
//	             all slots busy, queue has room -> Queued   (FIFO, waits)
//	             all slots busy, queue full     -> Rejected (fail fast, counted)
//	Release(id)  queue not empty -> the OLDEST queued call takes the slot
//
// Invariant: the queue is only non-empty while every slot is taken, so a new
// call never overtakes a waiting one. Acquire/Release model calls that span
// time (start now, finish later); Execute wraps one synchronous call and
// rejects at once when no slot is free, because a synchronous caller cannot
// wait in the queue. Behaviour matches fixtures/regression/bulkhead.json.
//
// Author: Animesh Kumar Dubey
package bulkhead

import (
	"errors"
	"fmt"
	"slices"
	"sort"
	"strconv"
	"sync"
)

// Sentinel errors.
var (
	// ErrBulkheadFull is returned by Execute when no slot is free.
	ErrBulkheadFull = errors.New("bulkhead: full")
	// ErrInvalidConfig is returned for maxConcurrent < 1 or maxQueue < 0.
	ErrInvalidConfig = errors.New("bulkhead: invalid config")
	// ErrDuplicateCall is returned by Acquire for an id already active or queued.
	ErrDuplicateCall = errors.New("bulkhead: call already admitted")
	// ErrNotActive is returned by Release for an id that holds no slot.
	ErrNotActive = errors.New("bulkhead: call not active")
	// ErrDuplicateName is returned by Registry.Register for a taken name.
	ErrDuplicateName = errors.New("bulkhead: name already registered")
	// ErrUnknownBulkhead is returned by Registry.Get for an unknown name.
	ErrUnknownBulkhead = errors.New("bulkhead: unknown name")
)

// Admission is what Acquire did with a call.
type Admission int

// The three outcomes of Acquire.
const (
	Active Admission = iota
	Queued
	Rejected
)

// String returns "active", "queued" or "rejected" (the fixture spelling).
func (a Admission) String() string {
	switch a {
	case Active:
		return "active"
	case Queued:
		return "queued"
	case Rejected:
		return "rejected"
	}
	return "Admission(" + strconv.Itoa(int(a)) + ")"
}

// Bulkhead is one isolated pool. It is safe for concurrent use.
type Bulkhead struct {
	name          string
	maxConcurrent int
	maxQueue      int

	mu       sync.Mutex
	active   map[string]struct{}
	queue    []string // FIFO: queue[0] is the oldest waiting call
	rejected int
	nextID   int
}

// New returns an empty bulkhead with maxConcurrent slots and room for
// maxQueue waiting calls.
func New(name string, maxConcurrent, maxQueue int) (*Bulkhead, error) {
	if maxConcurrent < 1 || maxQueue < 0 {
		return nil, fmt.Errorf("%w: maxConcurrent=%d maxQueue=%d", ErrInvalidConfig, maxConcurrent, maxQueue)
	}
	return &Bulkhead{name: name, maxConcurrent: maxConcurrent, maxQueue: maxQueue, active: map[string]struct{}{}}, nil
}

// Name is the dependency this bulkhead protects.
func (b *Bulkhead) Name() string { return b.name }

// MaxConcurrent is the number of slots.
func (b *Bulkhead) MaxConcurrent() int { return b.maxConcurrent }

// Acquire admits, queues or rejects the call id.
func (b *Bulkhead) Acquire(id string) (Admission, error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if _, ok := b.active[id]; ok || slices.Contains(b.queue, id) {
		return 0, fmt.Errorf("%w: %q in %q", ErrDuplicateCall, id, b.name)
	}
	if len(b.active) < b.maxConcurrent {
		b.active[id] = struct{}{}
		return Active, nil
	}
	if len(b.queue) < b.maxQueue {
		b.queue = append(b.queue, id)
		return Queued, nil
	}
	b.rejected++
	return Rejected, nil
}

// Release frees the slot of the active call id. If calls are waiting, the
// oldest one takes the slot at once and its id is returned with ok = true.
func (b *Bulkhead) Release(id string) (promoted string, ok bool, err error) {
	b.mu.Lock()
	defer b.mu.Unlock()
	if _, active := b.active[id]; !active {
		return "", false, fmt.Errorf("%w: %q in %q", ErrNotActive, id, b.name)
	}
	delete(b.active, id)
	if len(b.queue) == 0 {
		return "", false, nil
	}
	// Hand the slot over directly instead of letting callers race for it:
	// FIFO is what makes the queue fair.
	promoted, b.queue = b.queue[0], b.queue[1:]
	b.active[promoted] = struct{}{}
	return promoted, true, nil
}

// Execute runs fn in a free slot and always releases the slot afterwards,
// returning fn's error. With no free slot it returns ErrBulkheadFull without
// calling fn (and counts a rejection).
func (b *Bulkhead) Execute(fn func() error) error {
	b.mu.Lock()
	// A free slot implies an empty queue, so taking it never overtakes a
	// waiting call.
	if len(b.active) >= b.maxConcurrent {
		b.rejected++
		b.mu.Unlock()
		return fmt.Errorf("%w: %q", ErrBulkheadFull, b.name)
	}
	b.nextID++
	// The NUL prefix cannot clash with any id a caller would choose.
	id := "\x00execute-" + strconv.Itoa(b.nextID)
	b.active[id] = struct{}{}
	b.mu.Unlock()
	defer func() { _, _, _ = b.Release(id) }() // also on panic
	return fn()
}

// ActiveCount is the number of calls holding a slot.
func (b *Bulkhead) ActiveCount() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return len(b.active)
}

// QueuedCount is the number of calls waiting for a slot.
func (b *Bulkhead) QueuedCount() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return len(b.queue)
}

// RejectedCount is the number of calls turned away since creation.
func (b *Bulkhead) RejectedCount() int {
	b.mu.Lock()
	defer b.mu.Unlock()
	return b.rejected
}

// IsSaturated reports whether every slot is taken (a health check shows this).
func (b *Bulkhead) IsSaturated() bool {
	b.mu.Lock()
	defer b.mu.Unlock()
	return len(b.active) == b.maxConcurrent
}

// Registry keeps one Bulkhead per downstream dependency. It is safe for
// concurrent use.
type Registry struct {
	mu        sync.Mutex
	bulkheads map[string]*Bulkhead
}

// NewRegistry returns an empty registry.
func NewRegistry() *Registry { return &Registry{bulkheads: map[string]*Bulkhead{}} }

// Register creates the bulkhead for name.
func (r *Registry) Register(name string, maxConcurrent, maxQueue int) (*Bulkhead, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if _, ok := r.bulkheads[name]; ok {
		return nil, fmt.Errorf("%w: %q", ErrDuplicateName, name)
	}
	b, err := New(name, maxConcurrent, maxQueue)
	if err != nil {
		return nil, err
	}
	r.bulkheads[name] = b
	return b, nil
}

// Get returns the bulkhead for name.
func (r *Registry) Get(name string) (*Bulkhead, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	b, ok := r.bulkheads[name]
	if !ok {
		return nil, fmt.Errorf("%w: %q", ErrUnknownBulkhead, name)
	}
	return b, nil
}

// Names returns every registered name, sorted.
func (r *Registry) Names() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	names := make([]string, 0, len(r.bulkheads))
	for n := range r.bulkheads {
		names = append(names, n)
	}
	sort.Strings(names)
	return names
}
