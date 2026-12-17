// Unit tests for cache.go: TTL from Cache-Control, LRU eviction,
// invalidation by path and request coalescing (through the gateway).
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"net/http"
	"sync"
	"testing"
	"time"
)

func TestTTLFor(t *testing.T) {
	route := 60 * time.Second
	cases := []struct {
		status int
		hdr    http.Header
		want   time.Duration
	}{
		{200, http.Header{}, route},
		{200, http.Header{"Cache-Control": {"public, max-age=30"}}, 30 * time.Second},
		{200, http.Header{"Cache-Control": {"max-age=600"}}, route}, // the route caps it
		{200, http.Header{"Cache-Control": {"no-store"}}, 0},
		{200, http.Header{"Cache-Control": {"private, max-age=30"}}, 0},
		{200, http.Header{"Set-Cookie": {"a=b"}}, 0},
		{503, http.Header{}, 0},
	}
	for i, c := range cases {
		if got := TTLFor(route, c.status, c.hdr); got != c.want {
			t.Errorf("case %d: %v want %v", i, got, c.want)
		}
	}
}

func TestCacheLRUAndExpiry(t *testing.T) {
	c := NewManualClock(t0)
	rc := NewResponseCache(2, 100, c.Now)
	put := func(k string) { rc.Put(k, "/"+k, &CachedResponse{Status: 200, Body: []byte(k)}, time.Minute) }
	put("a")
	put("b")
	rc.Get("a") // a is now most recent
	put("c")    // evicts b
	if _, ok := rc.Get("b"); ok {
		t.Fatal("b should be evicted")
	}
	if _, ok := rc.Get("a"); !ok {
		t.Fatal("a should stay")
	}
	if rc.Put("big", "/big", &CachedResponse{Body: make([]byte, 101)}, time.Minute) {
		t.Fatal("entries over MaxEntryBytes are not stored")
	}
	c.Advance(time.Minute)
	if _, ok := rc.Get("a"); ok || rc.Len() != 1 {
		t.Fatalf("a expired; len %d", rc.Len())
	}
}

func TestInvalidatePathDropsEveryVariant(t *testing.T) {
	rc := NewResponseCache(10, 0, NewManualClock(t0).Now)
	for _, k := range []string{CacheKey("r", "h", "/u/1", "", "alice"), CacheKey("r", "h", "/u/1", "x=1", "bob"), CacheKey("r", "h", "/u/2", "", "")} {
		path := "/u/1"
		if k == CacheKey("r", "h", "/u/2", "", "") {
			path = "/u/2"
		}
		rc.Put(k, path, &CachedResponse{Status: 200}, time.Minute)
	}
	if n := rc.InvalidatePath("/u/1"); n != 2 || rc.Len() != 1 {
		t.Fatalf("dropped %d, left %d", n, rc.Len())
	}
}

func TestConcurrentMissesAreCoalesced(t *testing.T) {
	r := newRig(t, nil)
	r.svc.Catalog.Faults.SetDelay(50 * time.Millisecond)
	var wg sync.WaitGroup
	results := make([]string, 20)
	for i := 0; i < 20; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			results[i] = r.do("GET", "/api/v1/catalog/sku-9", "", "").Header().Get("X-Cache")
		}(i)
	}
	wg.Wait()
	if calls := r.svc.Catalog.Calls.Load(); calls != 1 {
		t.Fatalf("20 concurrent misses made %d upstream calls, want 1", calls)
	}
	misses := 0
	for _, x := range results {
		if x == "MISS" {
			misses++
		}
	}
	if misses != 1 {
		t.Fatalf("results %v", results)
	}
	hits := r.g.M.Cache.Value("catalog", "coalesced") + r.g.M.Cache.Value("catalog", "hit")
	if hits != 19 {
		t.Fatalf("coalesced+hit = %v", hits)
	}
}
