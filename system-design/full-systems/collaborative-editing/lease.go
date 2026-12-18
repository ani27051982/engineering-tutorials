// Document ownership by lease. Exactly one document server may own a
// document at a time; it holds a lease that it renews well before the TTL
// runs out. When the owner dies, nobody renews, the lease expires and the
// router gives the document to another server with a HIGHER epoch. The
// epoch is the fencing token the op log checks, so an old owner that wakes
// up after a long pause cannot write over the new one even though its own
// clock still says it holds the lease.
//
// In production the lease table lives in a coordination service (etcd,
// ZooKeeper, Chubby-like) or in the same database as the op log.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"errors"
	"fmt"
	"sync"
	"time"
)

// Lease says which node owns a document until when.
type Lease struct {
	Doc     string    `json:"doc"`
	Node    string    `json:"node"`
	Epoch   uint64    `json:"epoch"`
	Expires time.Time `json:"expires"`
}

// ErrLeaseHeld means another node holds an unexpired lease.
var ErrLeaseHeld = errors.New("lease held by another node")

// LeaseTable hands out leases with increasing epochs per document.
type LeaseTable struct {
	mu     sync.Mutex
	clock  Clock
	ttl    time.Duration
	leases map[string]Lease
	epochs map[string]uint64
}

// NewLeaseTable creates a lease table.
func NewLeaseTable(clock Clock, ttl time.Duration) *LeaseTable {
	return &LeaseTable{clock: clockOrReal(clock), ttl: ttl, leases: map[string]Lease{}, epochs: map[string]uint64{}}
}

// TTL returns the lease duration.
func (t *LeaseTable) TTL() time.Duration { return t.ttl }

// Acquire gives doc to node with a new epoch, unless another node holds an
// unexpired lease. Re-acquiring your own live lease just renews it.
func (t *LeaseTable) Acquire(doc, node string) (Lease, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	now := t.clock.Now()
	if l, ok := t.leases[doc]; ok && now.Before(l.Expires) {
		if l.Node != node {
			return l, fmt.Errorf("%w: %s until %s", ErrLeaseHeld, l.Node, l.Expires.Format(time.RFC3339Nano))
		}
		l.Expires = now.Add(t.ttl)
		t.leases[doc] = l
		return l, nil
	}
	t.epochs[doc]++
	l := Lease{Doc: doc, Node: node, Epoch: t.epochs[doc], Expires: now.Add(t.ttl)}
	t.leases[doc] = l
	return l, nil
}

// Renew extends a lease the node still holds with that epoch.
func (t *LeaseTable) Renew(doc, node string, epoch uint64) (Lease, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	now := t.clock.Now()
	l, ok := t.leases[doc]
	if !ok || l.Node != node || l.Epoch != epoch || !now.Before(l.Expires) {
		return l, fmt.Errorf("%w: cannot renew %s epoch %d", ErrLeaseHeld, doc, epoch)
	}
	l.Expires = now.Add(t.ttl)
	t.leases[doc] = l
	return l, nil
}

// Release gives the document up (a planned move).
func (t *LeaseTable) Release(doc, node string, epoch uint64) {
	t.mu.Lock()
	defer t.mu.Unlock()
	if l, ok := t.leases[doc]; ok && l.Node == node && l.Epoch == epoch {
		delete(t.leases, doc)
	}
}

// Holder returns the unexpired lease on doc, if any.
func (t *LeaseTable) Holder(doc string) (Lease, bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	l, ok := t.leases[doc]
	if !ok || !t.clock.Now().Before(l.Expires) {
		return l, false
	}
	return l, true
}

// Last returns the most recent lease on doc even if it expired.
func (t *LeaseTable) Last(doc string) (Lease, bool) {
	t.mu.Lock()
	defer t.mu.Unlock()
	l, ok := t.leases[doc]
	return l, ok
}
