// Guard: every store call made by a gateway node goes through a timeout, a
// circuit breaker and a fail policy (open, closed or local fallback).
//
// Author: Animesh Kumar Dubey

package distributed

import (
	"sync/atomic"
	"time"

	ratelimit "tutorials/system-design/rate-limiting"
)

// FailMode says what a node decides when the store cannot answer.
type FailMode int

const (
	// FailOpen admits the request: availability first. Right for most
	// product APIs, where a limiter outage must not become a site outage.
	// The cost is that no limit kept in the store holds while it is gone;
	// only a node's own global level still does.
	FailOpen FailMode = iota
	// FailClosed rejects the request: protection first. Right for limits
	// that guard money or abuse (OTP sends, login attempts, paid quotas).
	FailClosed
	// FailLocal falls back to a local limiter: limited, but approximately,
	// with no store at all. How well depends on that limiter: the
	// simulation gives each node 1/N of the limit, while a node that keeps
	// the full limit makes the fleet N times too generous.
	FailLocal
)

func (m FailMode) String() string { return [...]string{"fail-open", "fail-closed", "fail-local"}[m] }

// Outcome says how a decision was reached.
type Outcome int

// Outcomes of one guarded call.
const (
	FromStore    Outcome = iota // the store answered in time
	FromFallback                // the store failed or timed out; the fail mode decided
	ShortCircuit                // the breaker was open; the fail mode decided at once
	LocalOnly                   // no store call was needed (a local strategy)
)

func (o Outcome) String() string {
	return [...]string{"store", "fallback", "short-circuit", "local"}[o]
}

// Result is a decision plus what it cost.
type Result struct {
	Decision ratelimit.Decision
	Latency  time.Duration // extra latency the limiter added to the request
	Outcome  Outcome
	Degraded bool // decided by the fail mode, not by the shared state
}

// GuardStats are the counters a Guard keeps (exported to /metrics).
type GuardStats struct {
	Calls, Errors, Timeouts, ShortCircuits, FailOpens, FailCloseds, FailLocals atomic.Int64
}

// Guard wraps a Backend reached over a Network.
type Guard struct {
	Backend Backend
	Net     Network
	Timeout time.Duration     // how long a node waits for the store
	Breaker *Breaker          // nil: no breaker (every call pays the timeout)
	Mode    FailMode          // what to decide when the store fails
	Local   ratelimit.Limiter // the fallback for FailLocal
	Stats   GuardStats
}

// Try runs op at node time now and reports whether the store answered in
// time. The op executes on the store if the store is reachable, even when
// the reply arrives after the timeout: a timed-out INCR still counted. With
// fail closed a slow store therefore makes the limiter slightly stricter.
// With fail open it makes it slightly looser: a "no" that comes too late is
// ignored and the request is let in.
func (g *Guard) Try(now time.Time, op func(Backend) (ratelimit.Decision, error)) (ratelimit.Decision, time.Duration, Outcome, bool) {
	if g.Breaker != nil && !g.Breaker.Allow(now) {
		g.Stats.ShortCircuits.Add(1)
		return ratelimit.Decision{}, 0, ShortCircuit, false
	}
	g.Stats.Calls.Add(1)
	net := g.Net
	if net == nil {
		net = Healthy{}
	}
	lat, reachable := net.Trip(now)
	if !reachable {
		g.Stats.Errors.Add(1)
		g.fail(now)
		return ratelimit.Decision{}, g.Timeout, FromFallback, false
	}
	d, err := op(g.Backend)
	if err != nil {
		g.Stats.Errors.Add(1)
		g.fail(now)
		return ratelimit.Decision{}, lat, FromFallback, false
	}
	if g.Timeout > 0 && lat > g.Timeout {
		g.Stats.Timeouts.Add(1)
		g.fail(now)
		return ratelimit.Decision{}, g.Timeout, FromFallback, false
	}
	if g.Breaker != nil {
		g.Breaker.Success()
	}
	return d, lat, FromStore, true
}

// Do is Try plus the fail mode: when the store did not answer, the fail
// mode decides (open, closed or the local fallback limiter).
func (g *Guard) Do(now time.Time, key string, op func(Backend) (ratelimit.Decision, error)) Result {
	d, lat, o, ok := g.Try(now, op)
	if ok {
		return Result{Decision: d, Latency: lat, Outcome: o}
	}
	return g.fallback(key, lat, o)
}

func (g *Guard) fail(now time.Time) {
	if g.Breaker != nil {
		g.Breaker.Failure(now)
	}
}

func (g *Guard) fallback(key string, waited time.Duration, o Outcome) Result {
	r := Result{Latency: waited, Outcome: o, Degraded: true}
	switch g.Mode {
	case FailOpen:
		g.Stats.FailOpens.Add(1)
		r.Decision = ratelimit.Decision{Allowed: true}
	case FailClosed:
		g.Stats.FailCloseds.Add(1)
		r.Decision = ratelimit.Decision{RetryAfter: time.Second, Reset: time.Second}
	case FailLocal:
		g.Stats.FailLocals.Add(1)
		r.Decision = g.Local.Allow(key)
	}
	return r
}
