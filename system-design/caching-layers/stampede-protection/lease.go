// The lease service: a distributed lock per cache key with an expiry and a
// fencing token, in the style of memcached leases (Facebook's "Scaling
// Memcache") or Redis SET key token NX PX ttl. The app instance that gets
// the lease recomputes the value; the others wait for it to appear in the
// cache. The lease expires on its own, so a holder that crashes cannot
// block the key forever, and every grant carries a token larger than any
// earlier one, so a holder that was only paused cannot overwrite the work
// of the holder that came after it (the store rejects its lower token).
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"sync"
	"time"
)

// LeaseReply is the answer to Acquire.
type LeaseReply struct {
	Granted   bool          `json:"granted"`
	Token     uint64        `json:"token,omitempty"`  // fencing token when granted
	Holder    string        `json:"holder,omitempty"` // current holder when not granted
	ExpiresIn time.Duration `json:"-"`
}

type lease struct {
	holder  string
	token   uint64
	expires time.Time
}

// LeaseService hands out one lease per key at a time. Time is passed in by
// the caller (the simulation evaluates a request at the moment it reaches
// the service). It is safe for concurrent use.
type LeaseService struct {
	mu     sync.Mutex
	leases map[string]lease
	next   uint64
	counts map[string]uint64
}

// NewLeaseService creates an empty lease service.
func NewLeaseService() *LeaseService {
	return &LeaseService{leases: map[string]lease{}, counts: map[string]uint64{}}
}

// Acquire grants the lease on key to holder for ttl unless someone else
// holds an unexpired one. An expired lease is taken over (counted as
// "expired": its holder crashed, stalled or forgot to release).
func (l *LeaseService) Acquire(key, holder string, ttl time.Duration, now time.Time) LeaseReply {
	l.mu.Lock()
	defer l.mu.Unlock()
	if cur, ok := l.leases[key]; ok {
		if now.Before(cur.expires) {
			l.counts["busy"]++
			return LeaseReply{Holder: cur.holder, ExpiresIn: cur.expires.Sub(now)}
		}
		l.counts["expired"]++
	}
	l.next++
	l.leases[key] = lease{holder: holder, token: l.next, expires: now.Add(ttl)}
	l.counts["granted"]++
	return LeaseReply{Granted: true, Token: l.next, Holder: holder, ExpiresIn: ttl}
}

// Release frees key if token is still the current lease. A late release
// from a holder whose lease expired and was given to someone else must not
// free the new holder's lease, hence the token check.
func (l *LeaseService) Release(key string, token uint64, now time.Time) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	cur, ok := l.leases[key]
	if !ok || cur.token != token {
		l.counts["release_ignored"]++
		return false
	}
	delete(l.leases, key)
	l.counts["released"]++
	return true
}

// Invalidate drops any lease on key and returns a new token, larger than
// every token handed out so far. Store.Invalidate records it as the key's
// fence, so a recompute that started before the database write cannot
// store its (now old) value: memcached's "a delete invalidates the lease".
func (l *LeaseService) Invalidate(key string, now time.Time) uint64 {
	l.mu.Lock()
	defer l.mu.Unlock()
	delete(l.leases, key)
	l.next++
	l.counts["invalidated"]++
	return l.next
}

// Holder returns who holds key now, if anyone.
func (l *LeaseService) Holder(key string, now time.Time) (string, uint64, bool) {
	l.mu.Lock()
	defer l.mu.Unlock()
	cur, ok := l.leases[key]
	if !ok || !now.Before(cur.expires) {
		return "", 0, false
	}
	return cur.holder, cur.token, true
}

// Counts returns how many acquires were granted, busy or took over an
// expired lease, and how many releases and invalidations happened.
func (l *LeaseService) Counts() map[string]uint64 {
	l.mu.Lock()
	defer l.mu.Unlock()
	out := make(map[string]uint64, len(l.counts))
	for k, v := range l.counts {
		out[k] = v
	}
	return out
}

// Ops returns the total number of calls the service answered.
func (l *LeaseService) Ops() uint64 {
	var n uint64
	for k, v := range l.Counts() {
		if k != "expired" { // an expired takeover is also counted as granted
			n += v
		}
	}
	return n
}
