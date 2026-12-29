// Unit tests for cache.go: TTL from Cache-Control, LRU eviction,
// invalidation by path and request coalescing (through the gateway).
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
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
		{200, http.Header{"Cache-Control": {"max-age=60", "no-store"}}, 0}, // two lines are one list
		{200, http.Header{"Cache-Control": {"max-age=600, s-maxage=10"}}, 10 * time.Second},
		{200, http.Header{"Cache-Control": {`private="x-name", max-age=30`}}, 0},
		{200, http.Header{"Cache-Control": {"max-age=0"}}, 0},
		{200, http.Header{"Cache-Control": {"max-age=soon"}}, 0},
		{200, http.Header{"Cache-Control": {"max-age=9223372037"}}, route}, // does not overflow
		{200, http.Header{"Cache-Control": {"max-age=99999999999999999999"}}, route},
		{200, http.Header{"Vary": {"Accept-Encoding"}}, 0}, // the key does not hold that header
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

func TestCacheKeyPartsCannotRunIntoEachOther(t *testing.T) {
	pairs := [][2]string{
		{CacheKey("r", "h", "/1?next=/a", "b=2", ""), CacheKey("r", "h", "/1", "next=/a?b=2", "")},
		{CacheKey("r", "h", "/1", "x", "auth0|123"), CacheKey("r", "h", "/1", "x|auth0", "123")},
		{CacheKey("r", "h", "/1", "x", ""), CacheKey("r", "h", "/1x", "", "")},
	}
	for i, p := range pairs {
		if p[0] == p[1] {
			t.Errorf("pair %d: two different requests share the key %q", i, p[0])
		}
	}
	if CacheKey("r", "Shop.Example.com", "/1", "", "") != CacheKey("r", "shop.example.com", "/1", "", "") {
		t.Error("the host is not case-sensitive")
	}
}

// slowRead reads the user at once and holds the answer back until release is
// closed: a GET that began before a write and arrives after it.
type slowRead struct {
	http.RoundTripper
	hold    atomic.Bool
	read    chan struct{}
	release chan struct{}
}

func (s *slowRead) RoundTrip(req *http.Request) (*http.Response, error) {
	resp, err := s.RoundTripper.RoundTrip(req)
	if req.Method == http.MethodGet && s.hold.CompareAndSwap(true, false) {
		close(s.read)
		<-s.release
	}
	return resp, err
}

func TestReadThatBeganBeforeAWriteIsNotCached(t *testing.T) {
	slow := &slowRead{read: make(chan struct{}), release: make(chan struct{})}
	r := newRig(t, func(o *Options, _ *Config) {
		inner := o.NewTransport
		o.NewTransport = func(s UpstreamSpec) http.RoundTripper {
			if s.Name != "users" {
				return inner(s)
			}
			slow.RoundTripper = inner(s)
			return slow
		}
	})
	tok := r.token(t, "alice")
	slow.hold.Store(true)
	done := make(chan struct{})
	go func() { defer close(done); r.do("GET", "/api/v1/users/9", tok, "") }()
	<-slow.read // version 1 is on its way
	if rec := r.do("PUT", "/api/v1/users/9", tok, `{"name":"Nine"}`); rec.Code != 200 {
		t.Fatalf("PUT %d", rec.Code)
	}
	// A read after the write must not wait for the old answer, either.
	after := make(chan string, 1)
	go func() { after <- r.do("GET", "/api/v1/users/9", tok, "").Body.String() }()
	select {
	case body := <-after:
		if !strings.Contains(body, "Nine") {
			t.Errorf("read after the write: %s", body)
		}
	case <-time.After(10 * time.Second):
		t.Error("a read after the write waits for the answer of a read from before it")
	}
	close(slow.release)
	<-done
	if rec := r.do("GET", "/api/v1/users/9", tok, ""); !strings.Contains(rec.Body.String(), "Nine") {
		t.Fatalf("the old answer was cached over the write: %s %s", rec.Header().Get("X-Cache"), rec.Body)
	}
}

// onHeader calls f at the moment the client sees the status line.
type onHeader struct {
	*httptest.ResponseRecorder
	f func()
}

func (o *onHeader) WriteHeader(code int) {
	o.ResponseRecorder.WriteHeader(code)
	o.f()
}

func TestWriteDropsTheCachedCopyBeforeTheClientGetsItsAnswer(t *testing.T) {
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	r.do("GET", "/api/v1/users/9", tok, "")
	next := ""
	w := &onHeader{httptest.NewRecorder(), func() { next = r.do("GET", "/api/v1/users/9", tok, "").Body.String() }}
	req := httptest.NewRequest("PUT", "/api/v1/users/9", strings.NewReader(`{"name":"Nine"}`))
	req.Header.Set("Authorization", "Bearer "+tok)
	r.g.Handler().ServeHTTP(w, req)
	if !strings.Contains(next, "Nine") {
		t.Fatalf("the client read this right after its PUT was answered: %s", next)
	}
	if got := r.g.M.Cache.Value("users-v1", "invalidated"); got != 1 {
		t.Fatalf("invalidated %v", got)
	}
}

// stuck never answers, whatever the request's deadline says, until released.
type stuck struct {
	calls   atomic.Int64
	entered chan struct{}
	release chan struct{}
}

func (s *stuck) RoundTrip(*http.Request) (*http.Response, error) {
	s.calls.Add(1)
	s.entered <- struct{}{}
	<-s.release
	return nil, errors.New("released")
}

func TestWaitingForAnotherRequestCountsAgainstTheRouteTimeout(t *testing.T) {
	up := &stuck{entered: make(chan struct{}, 10), release: make(chan struct{})}
	r := newRig(t, func(o *Options, c *Config) {
		o.NewTransport = func(UpstreamSpec) http.RoundTripper { return up }
		for i := range c.Routes {
			c.Routes[i].TimeoutMs, c.Routes[i].TryTimeoutMs, c.Routes[i].Retries = 50, 50, 0
		}
	})
	leader := make(chan struct{})
	go func() { defer close(leader); r.do("GET", "/api/v1/catalog/sku-1", "", "") }()
	<-up.entered
	follower := make(chan *httptest.ResponseRecorder, 1)
	go func() { follower <- r.do("GET", "/api/v1/catalog/sku-1", "", "") }()
	select {
	case rec := <-follower:
		if rec.Code != 504 || rec.Header().Get("X-Gateway-Error") != "timeout" || up.calls.Load() != 1 {
			t.Errorf("%d %q after %d upstream calls", rec.Code, rec.Header().Get("X-Gateway-Error"), up.calls.Load())
		}
	case <-time.After(10 * time.Second):
		t.Error("route timeout 50 ms, but the request still waits for the first one's answer")
	}
	close(up.release)
	<-leader
}

func TestReloadDropsTheCacheOfChangedRoutesOnly(t *testing.T) {
	r := newRig(t, nil)
	tok := r.token(t, "alice")
	get := func(path string) (string, string) {
		rec := r.do("GET", path, tok, "")
		return rec.Header().Get("X-Cache"), rec.Body.String()
	}
	get("/api/v1/users/7")
	get("/api/v1/catalog/sku-1")
	cfg := r.g.Table().Config
	apply := func(version int, rewrite string) {
		cfg.Version = version
		cfg.Routes = append([]RouteSpec(nil), cfg.Routes...)
		cfg.Routes[0].Rewrite = rewrite
		if err := r.g.Apply(cfg); err != nil {
			t.Fatal(err)
		}
	}
	apply(2, "/v2/users")
	if x, body := get("/api/v1/users/7"); x != "MISS" || !strings.Contains(body, `"api":"v2"`) {
		t.Errorf("changed route: %s %s", x, body)
	}
	if x, _ := get("/api/v1/catalog/sku-1"); x != "HIT" {
		t.Errorf("unchanged route lost its cache: %s", x)
	}
	apply(3, "/users") // rolled back: version 1's answers are old by now
	if x, _ := get("/api/v1/users/7"); x != "MISS" {
		t.Errorf("rolled-back route: %s", x)
	}
	cfg.Upstreams = append([]UpstreamSpec(nil), cfg.Upstreams...)
	cfg.Upstreams[2].MaxConcurrent = 10
	apply(4, "/users")
	if x, _ := get("/api/v1/catalog/sku-1"); x != "MISS" {
		t.Errorf("route to a changed upstream: %s", x)
	}
	// An aggregate route names its upstreams in its parts.
	for i := range cfg.Routes {
		if len(cfg.Routes[i].Aggregate) > 0 {
			cfg.Routes[i].CacheTTLMs = 5000
		}
	}
	apply(5, "/users")
	get("/api/v1/profile/7")
	if x, _ := get("/api/v1/profile/7"); x != "HIT" {
		t.Fatalf("aggregate route is not cached: %s", x)
	}
	cfg.Upstreams = append([]UpstreamSpec(nil), cfg.Upstreams...)
	cfg.Upstreams[1].MaxConcurrent = 11
	apply(6, "/users")
	if x, _ := get("/api/v1/profile/7"); x != "MISS" {
		t.Errorf("aggregate route with a part from a changed upstream: %s", x)
	}
}

// A profile without its orders must not be served for the rest of the TTL
// after orders is back.
func TestPartialAnswerIsNotCached(t *testing.T) {
	r := newRig(t, nil)
	cfg := r.g.Table().Config
	cfg.Version = 2
	cfg.Routes = append([]RouteSpec(nil), cfg.Routes...)
	for i := range cfg.Routes {
		if len(cfg.Routes[i].Aggregate) > 0 {
			cfg.Routes[i].CacheTTLMs = 5000
		}
	}
	if err := r.g.Apply(cfg); err != nil {
		t.Fatal(err)
	}
	tok := r.token(t, "alice")
	r.svc.Orders.Faults.SetHang(true)
	if rec := r.do("GET", "/api/v1/profile/7", tok, ""); rec.Header().Get("X-Partial") != "true" {
		t.Fatalf("not partial: %d %s", rec.Code, rec.Body)
	}
	r.svc.Orders.Faults.Reset()
	if rec := r.do("GET", "/api/v1/profile/7", tok, ""); rec.Header().Get("X-Partial") != "" || !strings.Contains(rec.Body.String(), `"partial":false`) {
		t.Errorf("orders is back, but the client gets %s: %s", rec.Header().Get("X-Cache"), rec.Body)
	}
}
