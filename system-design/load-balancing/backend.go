// Package lb is a teaching implementation of load balancing.
//
// It contains five selection strategies that all satisfy the same Strategy
// interface (round robin, smooth weighted round robin, least connections,
// consistent hashing / IP hash and power of two random choices) and a real
// reverse proxy, built on net/http/httputil, that plugs any of them in and
// ejects unhealthy backends using passive health checks.
//
// The design keeps "which backend?" (a Strategy) separate from "is it alive?"
// (the Proxy's health tracker): a strategy only ever sees an alive predicate.
// That separation is what lets the same health logic work with every
// algorithm, and what lets each algorithm be unit tested without HTTP.
//
// Author: Animesh Kumar Dubey
package lb

import (
	"errors"
	"math/rand/v2"
	"net/url"
	"sync/atomic"
)

// ErrNoBackend is returned by every strategy when no backend is alive.
// The proxy turns it into 503 Service Unavailable.
var ErrNoBackend = errors.New("lb: no alive backend")

// Backend is one upstream server.
//
// The active-connection counter lives on the Backend (not inside a strategy)
// because it is a fact about the server that several parts of the system
// read: least connections and power of two choices use it to decide, and the
// proxy updates it around every request.
type Backend struct {
	// Name identifies the backend in logs, tests and the consistent-hash ring.
	// It must be unique within a pool; Proxy.AddBackend refuses a second
	// backend with the same name.
	Name string
	// Weight is the relative capacity used by weighted strategies. Values
	// below 1 are treated as 1 so that a misconfigured backend still gets
	// some traffic instead of silently none.
	Weight int
	// URL is where the proxy forwards requests. Strategies never read it.
	URL *url.URL
	// Zone is the availability zone the backend runs in (for example
	// "eu-west-1a"). Only zone-aware routing (zone.go) reads it; an empty
	// zone means "unknown" and is treated like any other zone name.
	Zone string

	active atomic.Int64
}

// NewBackend creates a backend with the given name and weight and no URL,
// which is enough for using a strategy on its own.
func NewBackend(name string, weight int) *Backend {
	if weight < 1 {
		weight = 1
	}
	return &Backend{Name: name, Weight: weight}
}

// NewHTTPBackend creates a backend that the proxy can forward to.
func NewHTTPBackend(name string, weight int, rawURL string) (*Backend, error) {
	u, err := url.Parse(rawURL)
	if err != nil {
		return nil, err
	}
	if u.Scheme == "" || u.Host == "" {
		return nil, errors.New("lb: backend URL needs a scheme and a host: " + rawURL)
	}
	b := NewBackend(name, weight)
	b.URL = u
	return b, nil
}

// Acquire records that a request to this backend has started.
func (b *Backend) Acquire() { b.active.Add(1) }

// Release records that a request to this backend has finished. Every
// Acquire must be paired with exactly one Release (use defer), otherwise
// least connections will consider the backend busier than it is forever.
func (b *Backend) Release() { b.active.Add(-1) }

// Active returns the number of in-flight requests on this backend.
func (b *Backend) Active() int64 { return b.active.Load() }

// Strategy picks a backend for one request.
//
// key is a request attribute used by affinity strategies (the client IP for
// IP hash, a user or session id for consistent hashing). Strategies that do
// not need it ignore it. alive reports whether a backend may receive traffic
// right now; a nil alive means every backend is alive.
//
// Implementations must be safe for concurrent use: a proxy calls Pick from
// many goroutines at once.
type Strategy interface {
	// Name returns a short, stable identifier such as "round-robin".
	Name() string
	// Pick returns the chosen backend or ErrNoBackend.
	Pick(key string, alive func(*Backend) bool) (*Backend, error)
}

// randomOr returns rng, or a randomly seeded source when rng is nil. It must
// not be a fixed seed: a fleet of proxies that all make the same "random"
// choices sends its probes, retries and picks to the same backends at the
// same moment, which is what the randomness is there to prevent.
func randomOr(rng *rand.Rand) *rand.Rand {
	if rng == nil {
		return rand.New(rand.NewPCG(rand.Uint64(), rand.Uint64()))
	}
	return rng
}

// isAlive applies the nil-means-everything convention in one place.
func isAlive(alive func(*Backend) bool, b *Backend) bool {
	return alive == nil || alive(b)
}
