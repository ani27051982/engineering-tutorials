// Response caching for GETs at the gateway: an LRU of whole responses with a
// TTL, invalidation by path on writes, and request coalescing (one upstream
// call for many concurrent misses of the same key).
//
// Consistency: a cached response may be up to its TTL old (bounded
// staleness). A write through THIS gateway instance invalidates the path,
// so a client that writes and then reads through the same instance reads
// its own write. Another instance keeps its copy until the TTL ends; that
// stale read is the price of a per-instance cache, and the
// consistency tests show it.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"container/list"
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
	done chan struct{}
	resp *CachedResponse // nil if the leader's response was not cacheable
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
func CacheKey(route, host, path, rawQuery, scope string) string {
	return route + "|" + strings.ToLower(host) + "|" + path + "?" + rawQuery + "|" + scope
}

// TTLFor returns how long a response may be cached: the route's TTL,
// shortened by the upstream's Cache-Control max-age, and zero when the
// upstream says no-store or private or sets a cookie.
func TTLFor(routeTTL time.Duration, status int, h http.Header) time.Duration {
	if routeTTL <= 0 || status != http.StatusOK || h.Get("Set-Cookie") != "" {
		return 0
	}
	ttl := routeTTL
	for _, d := range strings.Split(h.Get("Cache-Control"), ",") {
		d = strings.TrimSpace(strings.ToLower(d))
		switch {
		case d == "no-store" || d == "private" || d == "no-cache":
			return 0
		case strings.HasPrefix(d, "max-age="):
			if n, err := strconv.Atoi(strings.TrimPrefix(d, "max-age=")); err == nil {
				if age := time.Duration(n) * time.Second; age < ttl {
					ttl = age
				}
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
	if ttl <= 0 || (c.MaxEntryBytes > 0 && len(resp.Body) > c.MaxEntryBytes) {
		return false
	}
	now := c.clock()
	resp.StoredAt, resp.Expires = now, now.Add(ttl)
	c.mu.Lock()
	defer c.mu.Unlock()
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
// clients) and returns how many were dropped.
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
// flight and should Wait on it.
func (c *ResponseCache) Join(key string) (f *flight, leader bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if f, ok := c.flights[key]; ok {
		return f, false
	}
	f = &flight{done: make(chan struct{})}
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
