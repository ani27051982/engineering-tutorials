// Package proxy shows the Proxy pattern: an object with the same interface as
// a real service stands in front of it and controls access to it.
//
//   - CachingProxy remembers answers from a slow backend for a TTL, so repeat
//     reads are cheap. Time is injected (a func returning time.Time) so tests
//     can move the clock instead of sleeping.
//   - ProtectionProxy checks the caller's role before forwarding.
//
// Because both proxies implement DataService, they can be stacked and the
// caller cannot tell a proxy from the real thing.
//
// Author: Animesh Kumar Dubey
package proxy

import (
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"
)

// Sentinel errors.
var (
	ErrNotFound  = errors.New("proxy: key not found")
	ErrForbidden = errors.New("proxy: forbidden")
)

// DataService is the subject interface shared by the real service and proxies.
type DataService interface {
	Fetch(key string) (string, error)
}

// SlowDataService is the real subject: correct but expensive to call.
// It counts calls so tests can prove that a cache hit never reached it.
type SlowDataService struct {
	mu      sync.Mutex
	data    map[string]string
	latency time.Duration
	sleep   func(time.Duration)
	calls   int
}

// NewSlowDataService returns a backend serving data. Every Fetch calls
// sleep(latency); pass a no-op sleep in tests and time.Sleep in a demo.
func NewSlowDataService(data map[string]string, latency time.Duration, sleep func(time.Duration)) *SlowDataService {
	copied := make(map[string]string, len(data))
	for k, v := range data {
		copied[k] = v
	}
	return &SlowDataService{data: copied, latency: latency, sleep: sleep}
}

// Fetch returns the value for key or ErrNotFound.
func (s *SlowDataService) Fetch(key string) (string, error) {
	s.sleep(s.latency) // outside the lock: slowness must not serialise callers
	s.mu.Lock()
	defer s.mu.Unlock()
	s.calls++
	v, ok := s.data[key]
	if !ok {
		return "", fmt.Errorf("%w: %q", ErrNotFound, key)
	}
	return v, nil
}

// Update changes a value in the backend (to demonstrate stale caches).
func (s *SlowDataService) Update(key, value string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.data[key] = value
}

// Calls reports how many times Fetch reached the backend.
func (s *SlowDataService) Calls() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.calls
}

type cacheEntry struct {
	value   string
	expires time.Time
}

// CachingProxy caches successful Fetch results for a fixed TTL.
//
// Design choices worth noticing:
//   - Errors are not cached: a transient failure should not stick for a TTL.
//   - An entry is valid while now < expires, so a TTL of 0 disables caching.
//   - Two goroutines missing the same key at once may both call the backend
//     (no request coalescing). That keeps the lesson small; see
//     golang.org/x/sync/singleflight for the production answer.
type CachingProxy struct {
	backend DataService
	ttl     time.Duration
	now     func() time.Time

	mu     sync.Mutex
	cache  map[string]cacheEntry
	hits   int
	misses int
	// invalidations counts Invalidate calls, so a fetch can see that one
	// happened while it was waiting for the backend. One counter serves all
	// keys: invalidating another key also leaves the fetched value uncached,
	// which costs one more backend call but never serves an old value.
	invalidations int
}

// NewCachingProxy wraps backend. now is the clock (time.Now in production).
func NewCachingProxy(backend DataService, ttl time.Duration, now func() time.Time) *CachingProxy {
	return &CachingProxy{backend: backend, ttl: ttl, now: now, cache: make(map[string]cacheEntry)}
}

// Fetch serves from cache when fresh, otherwise asks the backend.
func (p *CachingProxy) Fetch(key string) (string, error) {
	p.mu.Lock()
	start := p.now()
	if e, ok := p.cache[key]; ok && start.Before(e.expires) {
		p.hits++
		p.mu.Unlock()
		return e.value, nil
	}
	p.misses++
	invalidations := p.invalidations
	p.mu.Unlock()

	// Call the backend without holding the lock, otherwise one slow key
	// would block reads of every other (cached) key.
	v, err := p.backend.Fetch(key)
	if err != nil {
		return "", err
	}
	p.mu.Lock()
	defer p.mu.Unlock()
	// The backend may have read v before a write that was followed by
	// Invalidate; caching v now would bring the old value back for a whole TTL.
	// The age counts from the start of the fetch: v may be that old already.
	if p.invalidations == invalidations {
		p.cache[key] = cacheEntry{value: v, expires: start.Add(p.ttl)}
	}
	return v, nil
}

// Invalidate drops key from the cache so the next Fetch reaches the backend.
func (p *CachingProxy) Invalidate(key string) {
	p.mu.Lock()
	defer p.mu.Unlock()
	delete(p.cache, key)
	p.invalidations++
}

// Stats returns cache hits and misses since creation.
func (p *CachingProxy) Stats() (hits, misses int) {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.hits, p.misses
}

// AdminPrefix marks keys only the "admin" role may read.
const AdminPrefix = "admin/"

// ProtectionProxy forwards only the calls the role is allowed to make.
type ProtectionProxy struct {
	backend DataService
	role    string
}

// NewProtectionProxy wraps backend for a caller with the given role.
func NewProtectionProxy(backend DataService, role string) *ProtectionProxy {
	return &ProtectionProxy{backend: backend, role: role}
}

// Fetch rejects admin keys for non-admins before the backend is touched.
func (p *ProtectionProxy) Fetch(key string) (string, error) {
	if strings.HasPrefix(key, AdminPrefix) && p.role != "admin" {
		return "", fmt.Errorf("%w: role %q cannot read %q", ErrForbidden, p.role, key)
	}
	return p.backend.Fetch(key)
}
