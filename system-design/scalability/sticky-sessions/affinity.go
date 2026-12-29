// Affinity methods: how the proxy picks the backend for a request so the
// same user keeps reaching the same backend.
//
// Every method answers the same question through the same small View of the
// backend pool, so the proxy, the simulation and the worked examples run
// exactly the same routing code:
//
//	RoundRobin      no affinity: the baseline (state must live elsewhere)
//	SourceIPHash    hash(client IP) mod N           (NGINX ip_hash style)
//	CookieInsert    proxy-inserted, HMAC-signed cookie names the backend
//	SessionHash     hash(session id) mod N          (application cookie)
//	ConsistentHash  hash(session id) on a ring, optionally with bounded loads
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"fmt"
	"net"
	"strings"
	"sync"
	"time"
)

// Request is what the proxy knows about a request when it routes it.
type Request struct {
	ClientIP  string // after X-Forwarded-For handling
	SessionID string // the application session id (sid cookie)
	Cookie    string // the proxy's own sticky cookie, if the client sent one
}

// View is the pool as the methods see it.
type View interface {
	// Nodes returns the members in a stable order (join order). Down and
	// draining nodes are members; drained (removed) nodes are not.
	Nodes() []string
	// Up reports whether a node may receive traffic at all.
	Up(node string) bool
	// Draining reports whether a node refuses new sessions.
	Draining(node string) bool
	// Load returns the requests in flight on a node.
	Load(node string) int
	// Has reports whether the session key is known to live on node (the
	// proxy's stick table). Draining needs it: a hash alone cannot tell an
	// existing session from a new one.
	Has(key, node string) bool
}

// Routing reasons, also used as metric labels.
const (
	ReasonRoundRobin = "round_robin" // no affinity
	ReasonHash       = "hash"        // the key's home node
	ReasonCookie     = "cookie"      // a valid cookie named the node
	ReasonNew        = "new"         // a new session was placed
	ReasonFailover   = "failover"    // the home node is down (or, with a cookie, drained), its successor took over
	ReasonDraining   = "draining"    // the home node is draining and this session is new
	ReasonSpill      = "spill"       // bounded loads: the home node was at the cap
	ReasonTampered   = "tampered"    // a cookie failed its MAC check; placed as new
	ReasonExpired    = "expired"     // a cookie had expired; placed as new
	ReasonMalformed  = "malformed"   // a cookie could not be parsed; placed as new
	ReasonNoBackend  = "no_backend"  // nothing is up
)

// Decision is where a request goes.
type Decision struct {
	Node string `json:"node"` // serves the request
	// Owner holds the session state. It is Node, except for a bounded-load
	// spill: the request is served by a less loaded node, which reads and
	// writes the state at its owner, so the state never forks.
	Owner     string `json:"owner"`
	Secondary string `json:"secondary,omitempty"` // where the owner replicates and where it fails over
	Home      string `json:"home,omitempty"`      // the key's natural node before skips
	Reason    string `json:"reason"`
	Key       string `json:"-"` // the affinity key that was hashed (IP or session id)
	SetCookie string `json:"-"` // a new value for the proxy cookie, if it must be (re)issued
}

// Method is one affinity method.
type Method interface {
	Name() string
	Route(r Request, v View, now time.Time) Decision
}

// accepts reports whether node may take the session key: it is up, and it
// is either not draining or the session already lives there.
func accepts(v View, key, node string) bool {
	return v.Up(node) && (!v.Draining(node) || v.Has(key, node))
}

// takesNew reports whether node may get new sessions or new replicas.
func takesNew(v View, node string) bool { return v.Up(node) && !v.Draining(node) }

// fromWalk turns a preference order into a decision: the first node that
// accepts the session key, why the earlier ones were skipped, and the next node
// after it that takes new work as the secondary.
func fromWalk(walk []string, key string, v View) Decision {
	d := Decision{Key: key, Reason: ReasonNoBackend}
	if len(walk) == 0 {
		return d
	}
	d.Home = walk[0]
	at := -1
	for i, n := range walk {
		if accepts(v, key, n) {
			at = i
			break
		}
	}
	if at < 0 {
		return d
	}
	d.Node, d.Owner = walk[at], walk[at]
	switch {
	case at == 0:
		d.Reason = ReasonHash
	case !v.Up(walk[0]):
		d.Reason = ReasonFailover
	default:
		d.Reason = ReasonDraining
	}
	d.Secondary = nextTakingNew(walk, at, v)
	return d
}

func nextTakingNew(walk []string, at int, v View) string {
	for i := 1; i < len(walk); i++ {
		n := walk[(at+i)%len(walk)]
		if n != walk[at] && takesNew(v, n) {
			return n
		}
	}
	return ""
}

// moduloWalk is the order a modulo hash tries nodes in: hash mod N, then
// the following indexes. Note the N: one more or one less member changes
// the start for most keys, which is why modulo hashing reshuffles almost
// everyone when the pool changes.
func moduloWalk(nodes []string, h uint64) []string {
	if len(nodes) == 0 {
		return nil
	}
	start := int(h % uint64(len(nodes)))
	out := make([]string, len(nodes))
	for i := range nodes {
		out[i] = nodes[(start+i)%len(nodes)]
	}
	return out
}

// ---------------------------------------------------------------------------

// RoundRobin spreads requests evenly and remembers nothing: the baseline.
// With in-memory session state every request lands on a different backend,
// so the state has to live in a shared store (or move with every request).
type RoundRobin struct {
	mu   sync.Mutex
	next int
}

func (*RoundRobin) Name() string { return "round-robin" }

func (m *RoundRobin) Route(r Request, v View, _ time.Time) Decision {
	nodes := v.Nodes()
	m.mu.Lock()
	defer m.mu.Unlock()
	for i := 0; i < len(nodes); i++ {
		n := nodes[(m.next+i)%len(nodes)]
		if takesNew(v, n) {
			m.next = (m.next + i + 1) % len(nodes)
			return Decision{Node: n, Owner: n, Reason: ReasonRoundRobin, Key: r.SessionID}
		}
	}
	return Decision{Reason: ReasonNoBackend, Key: r.SessionID}
}

// ---------------------------------------------------------------------------

// SourceIPHash pins a client IP to a backend: hash(IP) mod N, falling
// through to the next index when that node is down or draining. It needs
// no cookie and works for any TCP protocol, but everyone behind one NAT or
// corporate proxy shares an IP and therefore a backend.
type SourceIPHash struct {
	// Prefix24 hashes only the first three octets of an IPv4 address, as
	// NGINX ip_hash does (so a client that hops addresses inside a /24
	// stays put, and a whole /24 shares a backend).
	Prefix24 bool
}

func (*SourceIPHash) Name() string { return "source-ip-hash" }

// IPKey is the hash key for an address under the Prefix24 rule.
func (m *SourceIPHash) IPKey(ip string) string {
	if !m.Prefix24 {
		return ip
	}
	if p := net.ParseIP(ip).To4(); p != nil {
		return fmt.Sprintf("%d.%d.%d", p[0], p[1], p[2])
	}
	return ip
}

func (m *SourceIPHash) Route(r Request, v View, _ time.Time) Decision {
	// The IP picks the order; the session id is what the stick table (and
	// so a draining node) knows about.
	return fromWalk(moduloWalk(v.Nodes(), Hash64(m.IPKey(r.ClientIP))), r.SessionID, v)
}

// ---------------------------------------------------------------------------

// SessionHash pins a session id: hash(session id) mod N. Every proxy
// instance computes the same answer with no shared state; adding or
// removing a member moves about N/(N+1) of the sessions.
type SessionHash struct{}

func (SessionHash) Name() string { return "session-hash" }

func (SessionHash) Route(r Request, v View, _ time.Time) Decision {
	return fromWalk(moduloWalk(v.Nodes(), Hash64(r.SessionID)), r.SessionID, v)
}

// ---------------------------------------------------------------------------

// ConsistentHash pins a session id with a hash ring: adding a member moves
// only about 1/(N+1) of the sessions. With Bound > 1 it is "consistent
// hashing with bounded loads": a node whose requests in flight would pass
// Bound x the average is skipped for this request, which caps every node
// at about Bound x the average at the price of moving those requests off
// their home node.
type ConsistentHash struct {
	VNodes int
	Bound  float64 // 0 or 1: plain consistent hashing

	mu   sync.Mutex
	sig  string
	ring *Ring
}

func (m *ConsistentHash) Name() string {
	if m.Bound > 1 {
		return fmt.Sprintf("consistent-hash-bounded-%.2f", m.Bound)
	}
	return "consistent-hash"
}

// Ring returns the ring for the current members (rebuilt when they change).
func (m *ConsistentHash) Ring(nodes []string) *Ring {
	sig := strings.Join(nodes, ",")
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.ring == nil || m.sig != sig {
		m.ring, m.sig = NewRing(nodes, m.VNodes), sig
	}
	return m.ring
}

func (m *ConsistentHash) Route(r Request, v View, _ time.Time) Decision {
	key := r.SessionID
	walk := m.Ring(v.Nodes()).Walk(key)
	d := fromWalk(walk, key, v)
	if m.Bound <= 1 || d.Node == "" {
		return d
	}
	node, _ := BoundedPick(walk, func(n string) bool { return accepts(v, key, n) }, v.Load, m.Bound)
	if node != d.Node {
		// Served elsewhere; the owner and its secondary stay as they were.
		d.Node, d.Reason = node, ReasonSpill
	}
	return d
}

// ---------------------------------------------------------------------------

// CookieInsert is proxy-inserted cookie affinity: the first request is
// placed round robin, and the proxy sets a cookie naming the backend (and
// the secondary that holds the replica), signed with an HMAC so a client
// cannot forge or edit the pin. Existing sessions never move when the
// pool grows; only new sessions use new nodes.
type CookieInsert struct {
	Codec *CookieCodec

	mu   sync.Mutex
	next int
}

func (*CookieInsert) Name() string { return "cookie" }

func (m *CookieInsert) Route(r Request, v View, now time.Time) Decision {
	reason := ReasonNew
	if r.Cookie != "" {
		pin, err := m.Codec.Decode(r.Cookie, now)
		switch {
		case err == nil:
			if v.Up(pin.Primary) {
				d := Decision{Node: pin.Primary, Owner: pin.Primary, Home: pin.Primary, Secondary: pin.Secondary, Reason: ReasonCookie, Key: r.SessionID}
				if pin.Secondary == "" || !takesNew(v, pin.Secondary) {
					// The replica holder left: pick a new secondary and reissue.
					d.Secondary = secondaryFor(r.SessionID, pin.Primary, v)
					d.SetCookie = m.Codec.Encode(Pin{Primary: d.Node, Secondary: d.Secondary}, now)
				} else if pin.Expires.Sub(now) < m.Codec.ttl()/2 {
					d.SetCookie = m.Codec.Encode(Pin{Primary: d.Node, Secondary: d.Secondary}, now) // sliding expiry
				}
				return d
			}
			if pin.Secondary != "" && v.Up(pin.Secondary) {
				d := Decision{Node: pin.Secondary, Owner: pin.Secondary, Home: pin.Primary, Reason: ReasonFailover, Key: r.SessionID}
				d.Secondary = secondaryFor(r.SessionID, d.Node, v)
				d.SetCookie = m.Codec.Encode(Pin{Primary: d.Node, Secondary: d.Secondary}, now)
				return d
			}
			reason = ReasonFailover
		case err == ErrCookieTampered || err == ErrCookieUnknownKey:
			reason = ReasonTampered
		case err == ErrCookieExpired:
			reason = ReasonExpired
		default:
			reason = ReasonMalformed
		}
	}
	nodes := v.Nodes()
	m.mu.Lock()
	node := ""
	for i := 0; i < len(nodes); i++ {
		n := nodes[(m.next+i)%len(nodes)]
		if takesNew(v, n) {
			node, m.next = n, (m.next+i+1)%len(nodes)
			break
		}
	}
	m.mu.Unlock()
	if node == "" {
		return Decision{Reason: ReasonNoBackend, Key: r.SessionID}
	}
	d := Decision{Node: node, Owner: node, Home: node, Reason: reason, Key: r.SessionID, Secondary: secondaryFor(r.SessionID, node, v)}
	d.SetCookie = m.Codec.Encode(Pin{Primary: d.Node, Secondary: d.Secondary}, now)
	return d
}

// secondaryFor picks the replica holder of a session by rendezvous
// hashing (highest hash of session id and node wins) among the other nodes
// that take new work. Unlike "the next node in the list", this spreads a
// crashed or drained node's sessions over every survivor instead of
// doubling the load of one neighbour.
func secondaryFor(key, node string, v View) string {
	best, bestH := "", uint64(0)
	for _, n := range v.Nodes() {
		if n == node || !takesNew(v, n) {
			continue
		}
		if h := Hash64(key + "|" + n); best == "" || h > bestH {
			best, bestH = n, h
		}
	}
	return best
}

// MethodNames lists the names NewMethod accepts.
var MethodNames = []string{"round-robin", "source-ip", "cookie", "session-hash", "consistent-hash", "bounded"}

// NewMethod builds a method by name. bound is used by "bounded" (default
// 1.25); codec by "cookie".
func NewMethod(name string, bound float64, codec *CookieCodec) (Method, error) {
	switch name {
	case "round-robin":
		return &RoundRobin{}, nil
	case "source-ip":
		return &SourceIPHash{}, nil
	case "cookie":
		if codec == nil || len(codec.Keys) == 0 {
			return nil, fmt.Errorf("the cookie method needs a signing key")
		}
		for _, k := range codec.Keys {
			// An empty secret (an unset variable) would let anyone sign cookies.
			if len(k.Secret) == 0 {
				return nil, fmt.Errorf("signing key %q of the cookie method is empty", k.ID)
			}
		}
		return &CookieInsert{Codec: codec}, nil
	case "session-hash":
		return SessionHash{}, nil
	case "consistent-hash":
		return &ConsistentHash{}, nil
	case "bounded":
		if bound <= 1 {
			bound = 1.25
		}
		return &ConsistentHash{Bound: bound}, nil
	}
	return nil, fmt.Errorf("unknown method %q (want one of %s)", name, strings.Join(MethodNames, ", "))
}
