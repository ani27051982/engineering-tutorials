// The per-instance engine: what one app instance does when a request asks
// for a key. It is a small state machine with no I/O of its own, so the
// same code runs behind the real HTTP service (which turns its decisions
// into database calls, lease calls and channel waits) and inside the
// virtual-clock simulation (which turns them into events).
//
// A request ends in one of: a fresh hit, a stale hit (stale-while-
// revalidate), joining an in-process flight (singleflight), or leading a
// flight that loads from the database, possibly after taking a lease from
// the lease service or waiting for another instance's lease holder.
//
// Author: Animesh Kumar Dubey

package stampede

import (
	"errors"
	"fmt"
	"math"
	"math/rand/v2"
	"sync"
	"time"
)

// The protection modes. "all" is singleflight + lease + stale-while-
// revalidate + XFetch + TTL jitter.
const (
	ModeNone         = "none"
	ModeSingleFlight = "singleflight"
	ModeLease        = "lease"
	ModeXFetch       = "xfetch"
	ModeStale        = "stale"
	ModeAll          = "all"
)

// Modes lists every mode, in the order the lesson compares them.
var Modes = []string{ModeNone, ModeSingleFlight, ModeLease, ModeXFetch, ModeStale, ModeAll}

// Policy is one way of protecting the database from a stampede.
type Policy struct {
	Name string
	// SingleFlight: requests for the same key in one instance share one
	// recompute (Go's x/sync/singleflight, Guava's LoadingCache).
	SingleFlight bool
	// Lease: the instance that recomputes must hold the key's lease; the
	// others poll the cache until the value appears (memcached leases).
	Lease bool
	// StaleWhileRevalidate: after the soft TTL, serve the old value for up
	// to StaleFor while one background recompute runs (RFC 5861).
	StaleWhileRevalidate bool
	// XFetch: recompute before the TTL with a probability that grows as
	// expiry approaches (Vattani, Chierichetti, Lowenstein, VLDB 2015).
	XFetch bool
	Beta   float64 // XFetch: > 1 favours earlier recomputes, < 1 later ones

	TTL      time.Duration // soft TTL
	Jitter   float64       // the soft TTL is drawn from [TTL x (1 - Jitter), TTL]
	StaleFor time.Duration // with StaleWhileRevalidate: hard TTL = soft TTL + StaleFor

	LeaseTTL     time.Duration // a lease expires on its own after this (holder crash)
	LeaseRetry   time.Duration // poll interval while another instance holds the lease
	LeaseMaxWait time.Duration // then recompute without a lease (fail open)
	LockTimeout  time.Duration // give up on a slow lease call after this and recompute without a lease (0 or less: wait)
}

// NewPolicy returns the preset for mode with the given soft TTL.
func NewPolicy(mode string, ttl time.Duration) (Policy, error) {
	p := Policy{Name: mode, TTL: ttl, Beta: 1, LeaseTTL: time.Second, LeaseRetry: 20 * time.Millisecond,
		LeaseMaxWait: 2 * time.Second}
	switch mode {
	case ModeNone:
	case ModeSingleFlight:
		p.SingleFlight = true
	case ModeLease:
		p.SingleFlight, p.Lease = true, true
	case ModeXFetch:
		p.XFetch = true
	case ModeStale:
		p.SingleFlight, p.StaleWhileRevalidate, p.StaleFor = true, true, ttl
	case ModeAll:
		p.SingleFlight, p.Lease, p.StaleWhileRevalidate, p.XFetch = true, true, true, true
		p.StaleFor, p.Jitter = ttl, 0.2
	default:
		return Policy{}, fmt.Errorf("unknown mode %q (want one of %v)", mode, Modes)
	}
	return p, nil
}

// MustPolicy is NewPolicy for known modes.
func MustPolicy(mode string, ttl time.Duration) Policy {
	p, err := NewPolicy(mode, ttl)
	if err != nil {
		panic(err)
	}
	return p
}

// JitteredTTL draws a soft TTL from [ttl x (1 - jitter), ttl] with r in
// [0, 1). Jitter only ever shortens the TTL, so no value is fresh for longer
// than ttl after it was stored.
func JitteredTTL(ttl time.Duration, jitter, r float64) time.Duration {
	if jitter <= 0 {
		return ttl
	}
	jitter = math.Min(jitter, 1)
	return time.Duration(float64(ttl) * (1 - jitter*r))
}

// XFetchEarly is the XFetch test: recompute now if
//
//	now - delta x beta x ln(r) >= expiry
//
// with r uniform in (0, 1]. -ln(r) is exponentially distributed, so the
// chance to recompute grows smoothly as expiry approaches, and a request
// recomputes, on average, about delta x beta before expiry; delta is how
// long the last recompute took, so expensive values start earlier.
func XFetchEarly(e Entry, now time.Time, beta, r float64) bool {
	if e.Delta <= 0 || beta <= 0 {
		return false
	}
	if r <= 0 { // -ln(0) is +Inf; the largest finite gap is enough
		r = math.SmallestNonzeroFloat64
	}
	gap := float64(e.Delta) * beta * -math.Log(r)
	left := float64(e.FreshUntil.Sub(now))
	return gap >= left
}

// Action is what the caller of the engine must do next.
type Action int

// Actions.
const (
	ActNone    Action = iota
	ActHit            // answer d.Entry (fresh)
	ActStale          // answer d.Entry (past its soft TTL)
	ActJoin           // wait for d.Flight (another request of this instance is recomputing)
	ActLoad           // read the database for d.Flight, then call Finish (or Fail)
	ActLease          // ask the lease service for d.Flight's key, then call OnLeaseReply or OnLeaseTimeout
	ActRetry          // another instance holds the lease: call Retry after Policy.LeaseRetry
	ActRelease        // a lease granted after we gave up: release d.Token
)

var actionNames = [...]string{"none", "hit", "stale", "join", "load", "lease", "retry", "release"}

func (a Action) String() string { return actionNames[a] }

// Decision is the engine's answer.
type Decision struct {
	Action Action
	Entry  Entry
	Flight *Flight
	// Refresh, with ActHit or ActStale: a background recompute was started
	// for this key; the caller runs it starting with Action Next.
	Refresh *Flight
	Next    Action
	Token   uint64 // a lease the caller must release (ActRelease, or ActHit from OnLeaseReply)
}

type flightState int

const (
	stateLoading flightState = iota
	stateAwaitLease
	statePolling
	stateDone
)

// ErrNoValue is returned to the waiters of a flight that ended without a
// value.
var ErrNoValue = errors.New("recompute failed")

// Flight is one recompute of one key in one instance, with the requests
// waiting for it.
type Flight struct {
	Key        string
	Policy     *Policy
	Reason     string // miss, expired, early, stale, refresh_ahead, warm
	Background bool   // nobody is waiting on the leader (stale-while-revalidate, refresh-ahead, warm-up)
	Started    time.Time
	LoadStart  time.Time
	Token      uint64 // lease token when the lease was granted
	FailOpen   bool   // loaded without a lease (lock timeout or lease wait exhausted)
	Polled     bool   // the lease was busy at least once
	Loaded     bool   // the flight ended with a database load (not with a value another instance stored)

	inst       *Instance
	seen       Entry // what the store held when the flight started (zero: nothing)
	gone       int64 // the key's last invalidation when the flight started
	state      flightState
	waitFrom   time.Time
	waiters    int
	registered bool
	done       chan struct{}
	entry      Entry
	err        error
}

// Done is closed when the flight ends.
func (f *Flight) Done() <-chan struct{} { return f.done }

// Result returns the flight's value or error (valid after Done).
func (f *Flight) Result() (Entry, error) {
	f.inst.mu.Lock()
	defer f.inst.mu.Unlock()
	return f.entry, f.err
}

// Waiters returns how many requests joined the flight so far.
func (f *Flight) Waiters() int {
	f.inst.mu.Lock()
	defer f.inst.mu.Unlock()
	return f.waiters
}

// Instance is one app instance's view of the shared store: its own
// in-process flight table and random source. It is safe for concurrent use.
type Instance struct {
	ID    string
	store *Store

	mu      sync.Mutex
	rng     *rand.Rand
	flights map[string]*Flight
	waiting int // requests currently joined to a flight
}

// NewInstance creates an instance reading and filling store.
func NewInstance(id string, store *Store, seed uint64) *Instance {
	return &Instance{ID: id, store: store, rng: rand.New(rand.NewPCG(seed, seed^0x9e3779b97f4a7c15)),
		flights: map[string]*Flight{}}
}

// Store returns the shared store.
func (in *Instance) Store() *Store { return in.store }

// Flights returns the number of recomputes in progress in this instance.
func (in *Instance) Flights() int {
	in.mu.Lock()
	defer in.mu.Unlock()
	return len(in.flights)
}

// Waiting returns the number of requests waiting on an in-process flight.
func (in *Instance) Waiting() int {
	in.mu.Lock()
	defer in.mu.Unlock()
	return in.waiting
}

func (in *Instance) newFlight(p *Policy, key, reason string, background bool, now time.Time) *Flight {
	seen, _ := in.store.Peek(key)
	f := &Flight{Key: key, Policy: p, Reason: reason, Background: background, Started: now, inst: in,
		seen: seen, gone: in.store.invalidated(key), done: make(chan struct{})}
	if p.SingleFlight || background {
		in.flights[key] = f
		f.registered = true
	}
	return f
}

// first returns the flight's first step: take a lease, or load at once.
func (in *Instance) first(f *Flight, now time.Time) Action {
	if f.Policy.Lease {
		f.state = stateAwaitLease
		return ActLease
	}
	f.state, f.LoadStart = stateLoading, now
	return ActLoad
}

// Lookup decides what a request for key does at now under policy p.
func (in *Instance) Lookup(p *Policy, key string, now time.Time) Decision {
	in.mu.Lock()
	defer in.mu.Unlock()
	// Read the store under the instance lock: Finish writes the store
	// before it removes the flight, so a request that finds no flight is
	// sure to see the value that flight stored (reading first, then
	// locking, let a request miss, find the flight gone, and recompute a
	// second time: TestRegression_MissRacingAFinishingFlightDoesNotRecomputeTwice).
	e, ok := in.store.Get(key, now)
	var cur *Flight
	if p.SingleFlight || p.StaleWhileRevalidate {
		cur = in.flights[key]
	}
	if ok && e.Fresh(now) {
		if p.XFetch && cur == nil && XFetchEarly(e, now, p.Beta, 1-in.rng.Float64()) {
			if p.StaleWhileRevalidate { // refresh in the background, answer now
				f := in.newFlight(p, key, "early", true, now)
				return Decision{Action: ActHit, Entry: e, Refresh: f, Next: in.first(f, now)}
			}
			f := in.newFlight(p, key, "early", false, now)
			return Decision{Action: in.first(f, now), Flight: f}
		}
		return Decision{Action: ActHit, Entry: e}
	}
	if ok && p.StaleWhileRevalidate && now.Before(e.FreshUntil.Add(p.StaleFor)) {
		if cur != nil {
			return Decision{Action: ActStale, Entry: e}
		}
		f := in.newFlight(p, key, "stale", true, now)
		return Decision{Action: ActStale, Entry: e, Refresh: f, Next: in.first(f, now)}
	}
	// A flight that started before a write to the row may carry the old
	// value. Its own requests get that value, but a request that starts
	// after the write must not, so it leads a new flight. The cache knows
	// about the write, whichever instance it went through.
	if cur != nil && in.store.invalidated(key) <= cur.gone {
		cur.waiters++
		in.waiting++
		return Decision{Action: ActJoin, Flight: cur}
	}
	reason := "miss"
	if ok {
		reason = "expired"
	}
	f := in.newFlight(p, key, reason, false, now)
	return Decision{Action: in.first(f, now), Flight: f}
}

// StartRefresh starts a background recompute of key (refresh-ahead of a
// hot key, or warm-up) unless one is already running in this instance.
func (in *Instance) StartRefresh(p *Policy, key, reason string, now time.Time) Decision {
	in.mu.Lock()
	defer in.mu.Unlock()
	if in.flights[key] != nil {
		return Decision{}
	}
	f := in.newFlight(p, key, reason, true, now)
	return Decision{Action: in.first(f, now), Flight: f}
}

// OnLeaseReply handles the lease service's answer for f.
func (in *Instance) OnLeaseReply(f *Flight, r LeaseReply, now time.Time) Decision {
	in.mu.Lock()
	defer in.mu.Unlock()
	if f.state != stateAwaitLease { // we stopped waiting for this answer
		if r.Granted {
			return Decision{Action: ActRelease, Flight: f, Token: r.Token}
		}
		return Decision{}
	}
	if r.Granted {
		// Look at the store once more. Another instance may have taken the
		// lease, stored the value and released the lease between our look
		// at the store and this grant; loading now would be a second
		// recompute (TestRegression_LeaseGrantedAfterTheHolderFinishedDoesNotRecomputeTwice).
		// A fresh value that was there when the flight started does not
		// count, because an early refresh means to replace it.
		if e, ok := in.store.Peek(f.Key); ok && e.Fresh(now) && !e.sameWrite(f.seen) {
			in.complete(f, e, nil)
			return Decision{Action: ActHit, Entry: e, Flight: f, Token: r.Token}
		}
		f.Token, f.state, f.LoadStart = r.Token, stateLoading, now
		return Decision{Action: ActLoad, Flight: f}
	}
	f.Polled, f.state = true, statePolling
	if f.waitFrom.IsZero() {
		f.waitFrom = now
	}
	return Decision{Action: ActRetry, Flight: f}
}

// OnLeaseTimeout is called when the lease call took longer than
// Policy.LockTimeout: recompute without a lease (fail open). Correctness
// still holds (the store's version check); only the protection is lost.
func (in *Instance) OnLeaseTimeout(f *Flight, now time.Time) Decision {
	in.mu.Lock()
	defer in.mu.Unlock()
	if f.state != stateAwaitLease {
		return Decision{}
	}
	f.FailOpen, f.state, f.LoadStart = true, stateLoading, now
	return Decision{Action: ActLoad, Flight: f}
}

// Retry looks again after a busy lease: a value written by the holder ends
// the flight; otherwise try the lease again (the holder may have crashed
// and its lease expired), or load without one after LeaseMaxWait.
func (in *Instance) Retry(f *Flight, now time.Time) Decision {
	in.mu.Lock()
	defer in.mu.Unlock()
	e, ok := in.store.Get(f.Key, now)
	if f.state != statePolling {
		return Decision{}
	}
	if ok && e.Fresh(now) {
		in.complete(f, e, nil)
		return Decision{Action: ActHit, Entry: e, Flight: f}
	}
	if now.Sub(f.waitFrom) >= f.Policy.LeaseMaxWait {
		f.FailOpen, f.state, f.LoadStart = true, stateLoading, now
		return Decision{Action: ActLoad, Flight: f}
	}
	f.state = stateAwaitLease
	return Decision{Action: ActLease, Flight: f}
}

// Finished is the outcome of a recompute.
type Finished struct {
	Entry   Entry         // what the flight's waiters get
	Write   WriteResult   // what the store did with the new value
	Release uint64        // lease token to release (0: none)
	Cost    time.Duration // load time, the XFetch delta of the new entry
	// Duplicate: another recompute stored a value for the key while this
	// one ran, so this load was not needed. It is what every protection
	// here tries to avoid.
	Duplicate bool
}

// Finish stores the value f loaded from the database (with a jittered soft
// TTL and, for stale-while-revalidate, a hard TTL after it) and wakes the
// flight's waiters. If the store rejects the write (a newer value or a
// newer lease got there first), the waiters get the store's value instead.
func (in *Instance) Finish(f *Flight, value string, version int64, now time.Time) Finished {
	p := f.Policy
	cost := now.Sub(f.LoadStart)
	in.mu.Lock()
	ttl := JitteredTTL(p.TTL, p.Jitter, in.rng.Float64())
	in.mu.Unlock()
	e := Entry{Value: value, Version: version, Token: f.Token, WrittenAt: now, FreshUntil: now.Add(ttl),
		StaleUntil: now.Add(ttl), Delta: cost}
	if p.StaleWhileRevalidate {
		e.StaleUntil = e.FreshUntil.Add(p.StaleFor)
	}
	res, prev := in.store.swap(f.Key, e)
	dup := prev.seq != 0 && !prev.sameWrite(f.seen)
	give := e
	if res != Stored {
		if cur, ok := in.store.Peek(f.Key); ok && cur.Version >= version {
			give = cur
		}
	}
	in.mu.Lock()
	f.Loaded = true
	in.complete(f, give, nil)
	in.mu.Unlock()
	return Finished{Entry: give, Write: res, Release: f.Token, Cost: cost, Duplicate: dup}
}

// Fail ends f without a value (the database failed); its waiters get err.
// It returns the lease token to release, if any.
func (in *Instance) Fail(f *Flight, err error) uint64 {
	if err == nil {
		err = ErrNoValue
	}
	in.mu.Lock()
	defer in.mu.Unlock()
	in.complete(f, Entry{}, err)
	return f.Token
}

// Leave is called by a joined request that stops waiting (its client went
// away). The flight goes on for the others.
func (in *Instance) Leave(f *Flight) {
	in.mu.Lock()
	defer in.mu.Unlock()
	if f.state != stateDone && f.waiters > 0 {
		f.waiters--
		in.waiting--
	}
}

// complete ends f; in.mu must be held.
func (in *Instance) complete(f *Flight, e Entry, err error) {
	if f.state == stateDone {
		return
	}
	f.state, f.entry, f.err = stateDone, e, err
	in.waiting -= f.waiters
	if f.registered && in.flights[f.Key] == f {
		delete(in.flights, f.Key)
	}
	close(f.done)
}

// Seed writes key into the store as if it had just been recomputed (used
// to start the simulation and the warm-up examples from a full cache).
func (in *Instance) Seed(p *Policy, key, value string, version int64, cost time.Duration, now time.Time) Entry {
	in.mu.Lock()
	ttl := JitteredTTL(p.TTL, p.Jitter, in.rng.Float64())
	in.mu.Unlock()
	e := Entry{Value: value, Version: version, WrittenAt: now, FreshUntil: now.Add(ttl), StaleUntil: now.Add(ttl), Delta: cost}
	if p.StaleWhileRevalidate {
		e.StaleUntil = e.FreshUntil.Add(p.StaleFor)
	}
	in.store.Put(key, e)
	return e
}
