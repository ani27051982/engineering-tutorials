// Read routing: which node answers a read.
//
// Reads are what replicas are for, but a replica answers as of what it has
// applied, so every routing policy is a consistency choice:
//
//	primary     strong: sees every acknowledged write (and may see one whose commit still waits); no read scaling
//	any-replica eventual: round robin over every replica, however far behind
//	lag-aware   bounded staleness: skip replicas lagging more than LagThreshold
//	session     read-your-writes: a replica must have applied the session's last write LSN
//	pinned      monotonic reads by stickiness: the session always reads the same replica
//	lsn-floor   read-your-writes and monotonic reads: a replica must have applied the
//	            highest LSN the session has written or read (the X-Session-LSN token)
//
// When no replica qualifies, the read goes to the primary (a fallback,
// counted), so the guarantee holds and the cost shows up as primary load.
// If the primary itself is behind the session's LSN, a failover lost writes
// the session has seen, and the read fails (ErrSessionAhead) instead of
// going back in time. The token has no epoch, so this shows only until the
// new primary's LSN has passed the token.
//
// Author: Animesh Kumar Dubey

package repl

import (
	"errors"
	"fmt"
	"time"
)

// Policy is a read routing policy.
type Policy string

// Routing policies.
const (
	PolicyPrimary  Policy = "primary"
	PolicyAny      Policy = "any-replica"
	PolicyLagAware Policy = "lag-aware"
	PolicySession  Policy = "session"
	PolicyPinned   Policy = "pinned"
	PolicyLSNFloor Policy = "lsn-floor"
)

// Policies lists every policy.
var Policies = []Policy{PolicyAny, PolicyLagAware, PolicySession, PolicyPinned, PolicyLSNFloor, PolicyPrimary}

// ParsePolicy reads a policy name.
func ParsePolicy(s string) (Policy, error) {
	for _, p := range Policies {
		if string(p) == s {
			return p, nil
		}
	}
	return "", fmt.Errorf("repl: unknown read policy %q", s)
}

// ErrNoNode means no node can serve the read (no primary during a failover).
var ErrNoNode = errors.New("repl: no node can serve this read")

// ErrSessionAhead means the primary's LSN is below the session's token: the
// failover lost writes this session made or read. The client must drop its
// token and read again.
var ErrSessionAhead = errors.New("repl: the session's LSN is newer than the primary: writes it saw were lost in a failover")

// Session is what a client carries between requests.
type Session struct {
	ID       string
	WriteLSN uint64 // LSN of its last acknowledged write (read-your-writes token)
	Floor    uint64 // highest LSN it has written or seen (monotonic token)
	Pin      string // pinned replica
}

// Observe updates the session after a read served by a node that had
// applied up to applied.
func (s *Session) Observe(applied uint64) {
	if applied > s.Floor {
		s.Floor = applied
	}
}

// Wrote updates the session after an acknowledged write.
func (s *Session) Wrote(lsn uint64) {
	if lsn > s.WriteLSN {
		s.WriteLSN = lsn
	}
	if lsn > s.Floor {
		s.Floor = lsn
	}
}

// Router picks nodes for reads. It is not safe for concurrent use; the
// service guards it with the cluster lock (RouteLocked).
type Router struct {
	LagThreshold time.Duration // lag-aware, session and lsn-floor skip replicas lagging more [1 s]
	rr           uint64
}

// Decision is where a read goes and why.
type Decision struct {
	Node     string `json:"node"`
	Fallback bool   `json:"fallback"` // went to the primary because no replica qualified
	Reason   string `json:"reason"`
}

// Route picks a node from the cluster's current status.
func (rt *Router) Route(c *Cluster, p Policy, s *Session) (Decision, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return rt.RouteLocked(c, p, s)
}

// RouteLocked is Route under the cluster lock.
func (rt *Router) RouteLocked(c *Cluster, p Policy, s *Session) (Decision, error) {
	return rt.Pick(c.StatusLocked(), c.PrimaryLocked(), p, s)
}

// Pick chooses from a status snapshot. primary is the current lease holder.
func (rt *Router) Pick(view []NodeStatus, primary string, p Policy, s *Session) (Decision, error) {
	thr := rt.LagThreshold
	if thr == 0 {
		thr = time.Second
	}
	if s == nil {
		s = &Session{}
	}
	var replicas []NodeStatus
	var prim *NodeStatus
	for i := range view {
		v := view[i]
		if v.ID == primary && v.Role == "primary" && v.Up {
			prim = &view[i]
		}
		if v.Up && v.Role == "replica" && !v.Forked {
			replicas = append(replicas, v)
		}
	}
	toPrimary := func(reason string, fallback bool) (Decision, error) {
		if prim == nil {
			return Decision{Reason: reason + "; no primary right now"}, ErrNoNode
		}
		return Decision{Node: prim.ID, Fallback: fallback, Reason: reason}, nil
	}
	sessionPrimary := func(reason string, need uint64) (Decision, error) {
		if prim != nil && prim.Applied < need {
			return Decision{Reason: fmt.Sprintf("%s, and the primary is only at %d", reason, prim.Applied)}, ErrSessionAhead
		}
		return toPrimary(reason, true)
	}
	pick := func(ok func(NodeStatus) bool) (NodeStatus, bool) {
		var cands []NodeStatus
		for _, r := range replicas {
			if ok(r) {
				cands = append(cands, r)
			}
		}
		if len(cands) == 0 {
			return NodeStatus{}, false
		}
		rt.rr++
		return cands[int(rt.rr%uint64(len(cands)))], true
	}
	fresh := func(r NodeStatus) bool { return r.LagSeconds <= thr.Seconds() }
	switch p {
	case PolicyPrimary:
		return toPrimary("strong read", false)
	case PolicyAny:
		if r, ok := pick(func(NodeStatus) bool { return true }); ok {
			return Decision{Node: r.ID, Reason: "round robin over replicas"}, nil
		}
		return toPrimary("no replica is up", true)
	case PolicyLagAware:
		if r, ok := pick(fresh); ok {
			return Decision{Node: r.ID, Reason: fmt.Sprintf("lag %.3f s <= %v", r.LagSeconds, thr)}, nil
		}
		return toPrimary("every replica lags more than "+thr.String(), true)
	case PolicySession:
		if r, ok := pick(func(r NodeStatus) bool { return fresh(r) && r.Applied >= s.WriteLSN }); ok {
			return Decision{Node: r.ID, Reason: fmt.Sprintf("applied %d >= session write LSN %d", r.Applied, s.WriteLSN)}, nil
		}
		return sessionPrimary(fmt.Sprintf("no replica has applied the session's write LSN %d", s.WriteLSN), s.WriteLSN)
	case PolicyLSNFloor:
		need := max(s.WriteLSN, s.Floor)
		if r, ok := pick(func(r NodeStatus) bool { return fresh(r) && r.Applied >= need }); ok {
			return Decision{Node: r.ID, Reason: fmt.Sprintf("applied %d >= session floor %d", r.Applied, need)}, nil
		}
		return sessionPrimary(fmt.Sprintf("no replica has applied the session's floor LSN %d", need), need)
	case PolicyPinned:
		for _, r := range replicas {
			if r.ID == s.Pin {
				return Decision{Node: r.ID, Reason: "pinned"}, nil
			}
		}
		if r, ok := pick(fresh); ok {
			old := s.Pin
			s.Pin = r.ID
			if old == "" {
				return Decision{Node: r.ID, Reason: "pinned to " + r.ID}, nil
			}
			return Decision{Node: r.ID, Reason: old + " is gone: re-pinned to " + r.ID}, nil
		}
		return toPrimary("no replica to pin to", true)
	}
	return Decision{}, fmt.Errorf("repl: unknown read policy %q", p)
}

// Read routes and serves one read for session s, then updates the session
// (the LSN floor moves to what the serving node had applied).
func (rt *Router) Read(c *Cluster, p Policy, s *Session, key string) (ReadResult, Decision, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	return rt.ReadLocked(c, p, s, key)
}

// ReadLocked is Read under the cluster lock.
func (rt *Router) ReadLocked(c *Cluster, p Policy, s *Session, key string) (ReadResult, Decision, error) {
	d, err := rt.RouteLocked(c, p, s)
	if err != nil {
		return ReadResult{}, d, err
	}
	res, err := c.ReadLocked(d.Node, key)
	if err != nil {
		return res, d, err
	}
	if s != nil {
		s.Observe(res.Applied)
	}
	return res, d, nil
}
