// Response caching for GETs at the gateway: an LRU of whole responses with a
// TTL, invalidation by path on writes, and request coalescing (one upstream
// call for many concurrent misses of the same key).
//
// Consistency: a cached response may be up to its TTL old (bounded
// staleness). A write through THIS gateway instance invalidates the path,
// so a client that writes and then reads the same path through the same
// instance reads its own write. A read that was already on its way to the
// upstream when the write came is not stored. Another path to the same
// resource (/api/v2/users/9 after a write to /api/v1/users/9) is another
// entry. Another instance keeps its copy until the TTL ends; that
// stale read is the price of a per-instance cache, and the
// consistency tests show it.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"container/list"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

// CachedResponse is one stored response.
type CachedResponse struct {
	Status   int
	Header   http.Header
	Body     []byte
	StoredAt time.Time
	Expires  time.Time
}

type cacheItem struct {
	key, path string
	resp      *CachedResponse
}

type flight struct {
	path  string
	stale bool // a write to path came in between: do not store (guarded by the cache's mu)
	done  chan struct{}
	resp  *CachedResponse // nil if the leader's response was not cacheable; read it after done
}

// ResponseCache is safe for concurrent use.
type ResponseCache struct {
	MaxEntries    int
	MaxEntryBytes int
	clock         Clock

	mu      sync.Mutex
	ll      *list.List
	items   map[string]*list.Element
	byPath  map[string]map[string]bool
	flights map[string]*flight
}

// NewResponseCache creates a cache; nil clock means time.Now.
func NewResponseCache(maxEntries, maxEntryBytes int, clock Clock) *ResponseCache {
	return &ResponseCache{MaxEntries: maxEntries, MaxEntryBytes: maxEntryBytes, clock: clock.orNow(),
		ll: list.New(), items: map[string]*list.Element{}, byPath: map[string]map[string]bool{}, flights: map[string]*flight{}}
}

// CacheKey builds the key. scope is the client id on authenticated routes,
// so one client's response is never served to another; "" on public routes.
// Each part is written with its length, because every separator can also
// occur inside a path (%3F), a query or a client id ("auth0|123"): two
// different requests must never get the same key.
func CacheKey(route, host, path, rawQuery, scope string) string {
	var sb strings.Builder
	for _, part := range [...]string{route, strings.ToLower(host), path, rawQuery, scope} {
		sb.WriteString(strconv.Itoa(len(part)))
		sb.WriteByte(':')
		sb.WriteString(part)
	}
	return sb.String()
}

// TTLFor returns how long a response may be cached: the route's TTL,
// shortened by the upstream's Cache-Control max-age or s-maxage, and zero
// when the upstream says no-store, no-cache or private or sets a cookie. It
// is also zero for a response with a Vary header: the answer depends on
// request headers (such as Accept-Encoding) that are not part of the key.
func TTLFor(routeTTL time.Duration, status int, h http.Header) time.Duration {
	if routeTTL <= 0 || status != http.StatusOK || len(h.Values("Set-Cookie")) > 0 || len(h.Values("Vary")) > 0 {
		return 0
	}
	ttl := routeTTL
	// The header may come as several lines; together they are one list.
	for _, d := range strings.Split(strings.Join(h.Values("Cache-Control"), ","), ",") {
		name, value, _ := strings.Cut(strings.TrimSpace(strings.ToLower(d)), "=")
		switch name {
		case "no-store", "private", "no-cache":
			return 0
		case "max-age", "s-maxage":
			n, err := strconv.ParseInt(strings.Trim(value, `"`), 10, 64)
			if errors.Is(err, strconv.ErrRange) {
				continue // longer than any route's TTL
			}
			if err != nil || n <= 0 {
				return 0
			}
			if n < int64(ttl/time.Second)+1 {
				ttl = min(ttl, time.Duration(n)*time.Second)
			}
		}
	}
	return ttl
}

// Get returns a fresh entry. An expired one is removed.
func (c *ResponseCache) Get(key string) (*CachedResponse, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	el, ok := c.items[key]
	if !ok {
		return nil, false
	}
	it := el.Value.(*cacheItem)
	if !c.clock().Before(it.resp.Expires) {
		c.remove(el)
		return nil, false
	}
	c.ll.MoveToFront(el)
	return it.resp, true
}

// Put stores resp for ttl. Too-large bodies are not stored.
func (c *ResponseCache) Put(key, path string, resp *CachedResponse, ttl time.Duration) bool {
	return c.put(key, path, resp, ttl, nil)
}

// put stores the response of flight f (nil: of no flight), unless a write to
// the path has made it stale.
func (c *ResponseCache) put(key, path string, resp *CachedResponse, ttl time.Duration, f *flight) bool {
	if ttl <= 0 || (c.MaxEntryBytes > 0 && len(resp.Body) > c.MaxEntryBytes) {
		return false
	}
	now := c.clock()
	resp.StoredAt, resp.Expires = now, now.Add(ttl)
	c.mu.Lock()
	defer c.mu.Unlock()
	if f != nil && f.stale {
		return false
	}
	if el, ok := c.items[key]; ok {
		c.remove(el)
	}
	c.items[key] = c.ll.PushFront(&cacheItem{key: key, path: path, resp: resp})
	if c.byPath[path] == nil {
		c.byPath[path] = map[string]bool{}
	}
	c.byPath[path][key] = true
	for c.MaxEntries > 0 && c.ll.Len() > c.MaxEntries {
		c.remove(c.ll.Back())
	}
	return true
}

func (c *ResponseCache) remove(el *list.Element) {
	it := el.Value.(*cacheItem)
	c.ll.Remove(el)
	delete(c.items, it.key)
	if m := c.byPath[it.path]; m != nil {
		delete(m, it.key)
		if len(m) == 0 {
			delete(c.byPath, it.path)
		}
	}
}

// InvalidatePath drops every entry for path (all query strings, all
// clients) and returns how many were dropped. Reads of the path that are
// still on their way may bring the old version, so they will not be stored
// and later readers do not wait for them.
func (c *ResponseCache) InvalidatePath(path string) int {
	c.mu.Lock()
	defer c.mu.Unlock()
	n := 0
	for key := range c.byPath[path] {
		if el, ok := c.items[key]; ok {
			c.remove(el)
			n++
		}
	}
	for key, f := range c.flights {
		if f.path == path {
			f.stale = true
			delete(c.flights, key)
		}
	}
	return n
}

// Len returns the number of entries.
func (c *ResponseCache) Len() int {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.ll.Len()
}

// Join coalesces misses. The first caller for a key becomes the leader
// (leader true) and must call Finish; later callers get the leader's
// flight and should wait until its done channel is closed.
func (c *ResponseCache) Join(key, path string) (f *flight, leader bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if f, ok := c.flights[key]; ok {
		return f, false
	}
	f = &flight{path: path, done: make(chan struct{})}
	c.flights[key] = f
	return f, true
}

// Finish ends the leader's flight with the cacheable response, or nil.
func (c *ResponseCache) Finish(key string, f *flight, resp *CachedResponse) {
	c.mu.Lock()
	if c.flights[key] == f {
		delete(c.flights, key)
	}
	c.mu.Unlock()
	f.resp = resp
	close(f.done)
}
