// Lease-based leader election: injectable clocks, a lock service issuing
// fencing tokens, fenced and unfenced storage, and a lease-renewing candidate
// node.
//
// Author: Animesh Kumar Dubey

package election

import (
	"errors"
	"sync"
	"time"
)

// Clock is the source of time for leases. Injecting it lets a test pause a
// node for 15 seconds without waiting 15 seconds.
type Clock interface {
	Now() time.Time
}

// SystemClock is the real wall clock.
type SystemClock struct{}

// Now implements Clock.
func (SystemClock) Now() time.Time { return time.Now() }

// FakeClock is a manually advanced clock. It is safe for concurrent use.
type FakeClock struct {
	mu sync.Mutex
	t  time.Time
}

// NewFakeClock returns a clock frozen at start.
func NewFakeClock(start time.Time) *FakeClock { return &FakeClock{t: start} }

// Now implements Clock.
func (f *FakeClock) Now() time.Time {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.t
}

// Advance moves the clock forward (or backward, for negative d).
func (f *FakeClock) Advance(d time.Duration) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.t = f.t.Add(d)
}

var (
	// ErrLockHeld: another node holds a live lease.
	ErrLockHeld = errors.New("election: lock is held by another node")
	// ErrLeaseLost: the lease being renewed or released has expired or
	// was taken over; the caller is no longer the leader.
	ErrLeaseLost = errors.New("election: lease expired or taken over")
	// ErrFenced: a write carried a fencing token older than one the
	// storage has already seen, so it comes from a deposed leader.
	ErrFenced = errors.New("election: write fenced off: token is older than the newest seen")
	// ErrBadTTL: a lease must last a positive duration.
	ErrBadTTL = errors.New("election: lease TTL must be positive")
)

// Lease is a time-limited right to lead.
type Lease struct {
	Holder string `json:"holder"`
	// Token is the fencing token: it increases by one with every new lease
	// (also when the same node gets the lock again after its lease ran
	// out), never when a holder renews. Storage that
	// remembers the largest token it has seen can refuse writes from any
	// earlier holder.
	Token   uint64    `json:"token"`
	Expires time.Time `json:"expires"`
}

// LockService is a single lock with leases, the primitive that ZooKeeper
// (ephemeral znodes, with zxid as a token), etcd (leases, with the key's
// revision as a token) and Chubby (sequencers) offer. Whoever holds the
// lock is the leader. A lease ends when its holder releases it or fails
// to renew it in time, so a crashed leader cannot block the cluster.
//
// Time is the lock service's own clock. A client's belief that it still
// holds the lease is only a guess, made from its own clock at the moment
// it last checked, and can be wrong by the length of any pause since.
//
// LockService is safe for concurrent use.
type LockService struct {
	mu        sync.Mutex
	clock     Clock
	current   Lease
	lastToken uint64
}

// NewLockService creates an unlocked lock service.
func NewLockService(clock Clock) *LockService {
	if clock == nil {
		clock = SystemClock{}
	}
	return &LockService{clock: clock}
}

func (l *LockService) live() bool {
	return l.current.Holder != "" && l.clock.Now().Before(l.current.Expires)
}

// Acquire takes the lock for owner for ttl. If owner already holds a live
// lease it is extended and keeps its token (a retried Acquire must not
// look like a new leader). If another node holds a live lease the call
// fails with ErrLockHeld and returns that lease, so the caller knows who
// leads and until when.
func (l *LockService) Acquire(owner string, ttl time.Duration) (Lease, error) {
	if ttl <= 0 {
		return Lease{}, ErrBadTTL
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.clock.Now()
	if l.live() {
		if l.current.Holder != owner {
			return l.current, ErrLockHeld
		}
		l.current.Expires = now.Add(ttl)
		return l.current, nil
	}
	l.lastToken++
	l.current = Lease{Holder: owner, Token: l.lastToken, Expires: now.Add(ttl)}
	return l.current, nil
}

// Renew extends lease if it is still the live lease.
func (l *LockService) Renew(lease Lease, ttl time.Duration) (Lease, error) {
	if ttl <= 0 {
		return Lease{}, ErrBadTTL
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.live() || l.current.Holder != lease.Holder || l.current.Token != lease.Token {
		return Lease{}, ErrLeaseLost
	}
	l.current.Expires = l.clock.Now().Add(ttl)
	return l.current, nil
}

// Release gives the lock up early so a successor need not wait for the
// lease to expire.
func (l *LockService) Release(lease Lease) error {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.live() || l.current.Holder != lease.Holder || l.current.Token != lease.Token {
		return ErrLeaseLost
	}
	l.current = Lease{}
	return nil
}

// Current returns the live lease, if any.
func (l *LockService) Current() (Lease, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if !l.live() {
		return Lease{}, false
	}
	return l.current, true
}

// WriteRecord is one write attempt seen by a storage.
type WriteRecord struct {
	Writer   string `json:"writer"`
	Token    uint64 `json:"token"`
	Key      string `json:"key"`
	Value    string `json:"value"`
	Accepted bool   `json:"accepted"`
}

// Storage is the resource the leader writes to: a database, a file, a
// queue. It sees only the writes, never the lock service.
type Storage interface {
	Write(writer string, token uint64, key, value string) error
	Read(key string) (string, bool)
	Log() []WriteRecord
}

// FencedStorage refuses writes whose token is lower than the largest
// token it has seen. This check must live in the storage: only the storage
// sees writes in the order they actually land, after any pause or network
// delay on the way.
type FencedStorage struct {
	mu      sync.Mutex
	highest uint64
	data    map[string]string
	log     []WriteRecord
}

// NewFencedStorage creates an empty fenced storage.
func NewFencedStorage() *FencedStorage { return &FencedStorage{data: map[string]string{}} }

// Write implements Storage. Equal tokens are accepted: one leader makes
// many writes with the same token.
func (s *FencedStorage) Write(writer string, token uint64, key, value string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	if token < s.highest {
		s.log = append(s.log, WriteRecord{writer, token, key, value, false})
		return ErrFenced
	}
	s.highest = token
	s.data[key] = value
	s.log = append(s.log, WriteRecord{writer, token, key, value, true})
	return nil
}

// Read implements Storage.
func (s *FencedStorage) Read(key string) (string, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.data[key]
	return v, ok
}

// Log implements Storage.
func (s *FencedStorage) Log() []WriteRecord {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]WriteRecord(nil), s.log...)
}

// UnfencedStorage accepts every write. It exists to show what goes wrong
// without fencing: a paused old leader's late write overwrites the new
// leader's data (split brain).
type UnfencedStorage struct {
	mu   sync.Mutex
	data map[string]string
	log  []WriteRecord
}

// NewUnfencedStorage creates an empty unfenced storage.
func NewUnfencedStorage() *UnfencedStorage { return &UnfencedStorage{data: map[string]string{}} }

// Write implements Storage; it never refuses.
func (s *UnfencedStorage) Write(writer string, token uint64, key, value string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.data[key] = value
	s.log = append(s.log, WriteRecord{writer, token, key, value, true})
	return nil
}

// Read implements Storage.
func (s *UnfencedStorage) Read(key string) (string, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	v, ok := s.data[key]
	return v, ok
}

// Log implements Storage.
func (s *UnfencedStorage) Log() []WriteRecord {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]WriteRecord(nil), s.log...)
}

// LeaseNode is a candidate that leads while it holds the lock.
//
// Step is its main loop body: call it regularly (well within the TTL).
// It campaigns when it does not hold the lease and renews when it does.
// A node that stops calling Step, because it crashed or is stuck in a
// long GC pause, loses the lease when the TTL runs out and another node
// takes over.
type LeaseNode struct {
	ID    string
	svc   *LockService
	clock Clock
	ttl   time.Duration

	mu    sync.Mutex
	lease Lease
	held  bool
}

// NewLeaseNode creates a candidate that asks svc for leases of ttl. clock
// is the node's own clock (in a test, usually the same fake clock).
func NewLeaseNode(id string, svc *LockService, clock Clock, ttl time.Duration) *LeaseNode {
	if clock == nil {
		clock = SystemClock{}
	}
	return &LeaseNode{ID: id, svc: svc, clock: clock, ttl: ttl}
}

// Step campaigns or renews once and reports whether the node holds the
// lease afterwards.
func (n *LeaseNode) Step() bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.held {
		l, err := n.svc.Renew(n.lease, n.ttl)
		if err == nil {
			n.lease = l
			return true
		}
		n.held = false // deposed: someone else holds the lock now
	}
	l, err := n.svc.Acquire(n.ID, n.ttl)
	if err != nil {
		return false
	}
	n.lease, n.held = l, true
	return true
}

// IsLeader is the node's local belief: it holds a lease that has not
// expired by its own clock. It is only true at the moment of the check: a
// pause between the check and the write, or a clock that runs slow, lets a
// node act after its lease ended, which is exactly why writes need fencing
// tokens.
func (n *LeaseNode) IsLeader() bool {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.held && n.clock.Now().Before(n.lease.Expires)
}

// Token returns the fencing token of the node's last lease (0 if none).
func (n *LeaseNode) Token() uint64 {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.lease.Token
}

// Resign releases the lease so another node can lead immediately.
func (n *LeaseNode) Resign() error {
	n.mu.Lock()
	defer n.mu.Unlock()
	if !n.held {
		return ErrLeaseLost
	}
	n.held = false
	return n.svc.Release(n.lease)
}

// Write sends one write to s with the node's fencing token. Like real
// leader code it does not re-check the lease first: the decision to write
// was made when IsLeader was last true, and a pause of any length can
// separate that check from this call.
func (n *LeaseNode) Write(s Storage, key, value string) error {
	return s.Write(n.ID, n.Token(), key, value)
}

// LeaseStatus is a lease node's view, served by its status endpoint.
type LeaseStatus struct {
	ID       string `json:"id"`
	Leader   bool   `json:"leader"`
	Token    uint64 `json:"token"`
	Holder   string `json:"lock_holder"`
	ExpireMs int64  `json:"lease_expires_in_ms"`
}

// Status returns the node's local view plus what the lock service says.
func (n *LeaseNode) Status() LeaseStatus {
	st := LeaseStatus{ID: n.ID, Leader: n.IsLeader(), Token: n.Token()}
	if cur, ok := n.svc.Current(); ok {
		st.Holder = cur.Holder
		st.ExpireMs = cur.Expires.Sub(n.clock.Now()).Milliseconds()
	}
	return st
}
