// Unit tests for routes.go: host and longest-prefix matching, segment
// boundaries, versioned routes, rewrites, validation and hot reload.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"errors"
	"net/url"
	"strings"
	"sync"
	"testing"
)

func testTable(t *testing.T) *Table {
	t.Helper()
	tbl, err := Compile(Config{
		Version:   1,
		Upstreams: []UpstreamSpec{{Name: "a", URL: "http://a"}, {Name: "b", URL: "http://b"}},
		Routes: []RouteSpec{
			{Name: "root", PathPrefix: "/", Upstream: "a"},
			{Name: "users", PathPrefix: "/api/v1/users", Upstream: "a", Rewrite: "/users"},
			{Name: "users-admin", PathPrefix: "/api/v1/users/admin", Upstream: "b"},
			{Name: "users-v2", PathPrefix: "/api/v2/users/", Upstream: "b", Rewrite: "/v2/users"},
			{Name: "writes", PathPrefix: "/api/v1/items", Methods: []string{"POST"}, Upstream: "b"},
			{Name: "shop", Host: "shop.example.com", PathPrefix: "/api/v1/users", Upstream: "b"},
			{Name: "wild", Host: "*.example.com", PathPrefix: "/x", Upstream: "b"},
			{Name: "deep-wild", Host: "*.eu.example.com", PathPrefix: "/x", Upstream: "a"},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	return tbl
}

func TestLongestPrefixOnSegmentBoundaries(t *testing.T) {
	tbl := testTable(t)
	cases := []struct{ host, method, path, want string }{
		{"api.local", "GET", "/api/v1/users", "users"},
		{"api.local", "GET", "/api/v1/users/7", "users"},
		{"api.local", "GET", "/api/v1/users/admin/7", "users-admin"},
		{"api.local", "GET", "/api/v1/usersx", "root"}, // not a segment boundary
		{"api.local", "GET", "/api/v2/users/7", "users-v2"},
		{"api.local", "GET", "/anything", "root"},
		{"shop.example.com", "GET", "/api/v1/users/7", "shop"}, // exact host beats any host
		{"SHOP.example.com:8080", "GET", "/api/v1/users/7", "shop"},
		{"a.example.com", "GET", "/x/1", "wild"},
		{"a.eu.example.com", "GET", "/x/1", "deep-wild"}, // most specific wildcard first
		{"example.com", "GET", "/x/1", "root"},           // *.example.com needs a subdomain
		{"api.local", "POST", "/api/v1/items", "writes"},
		{"api.local", "GET", "/api/v1/items", "root"}, // method filter falls through to the catch-all
	}
	for _, c := range cases {
		r, err := tbl.Match(c.host, c.method, c.path)
		if err != nil || r.Name != c.want {
			t.Errorf("%s %s %s: got %v %v, want %s", c.host, c.method, c.path, r, err, c.want)
		}
	}
}

func TestMethodNotAllowedWithoutCatchAll(t *testing.T) {
	tbl, _ := Compile(Config{Version: 1, Upstreams: []UpstreamSpec{{Name: "a", URL: "http://a"}},
		Routes: []RouteSpec{{Name: "w", PathPrefix: "/w", Methods: []string{"POST"}, Upstream: "a"}}})
	if _, err := tbl.Match("h", "GET", "/w"); !errors.Is(err, ErrMethodNotAllowed) {
		t.Fatalf("got %v", err)
	}
	if _, err := tbl.Match("h", "GET", "/z"); !errors.Is(err, ErrNoRoute) {
		t.Fatalf("got %v", err)
	}
}

func TestRewritePath(t *testing.T) {
	tbl := testTable(t)
	r, _ := tbl.Match("h", "GET", "/api/v1/users/7")
	if got := r.RewritePath("/api/v1/users/7"); got != "/users/7" {
		t.Fatal(got)
	}
	r2, _ := tbl.Match("h", "GET", "/api/v2/users/7")
	if got := r2.RewritePath("/api/v2/users/7"); got != "/v2/users/7" {
		t.Fatal(got)
	}
	if got := r.Rest("/api/v1/users/7"); got != "7" {
		t.Fatal(got)
	}
}

func TestCompileRejectsBadConfigs(t *testing.T) {
	ups := []UpstreamSpec{{Name: "a", URL: "http://a"}}
	bad := []Config{
		{Upstreams: ups, Routes: []RouteSpec{{Name: "x", PathPrefix: "nope", Upstream: "a"}}},
		{Upstreams: ups, Routes: []RouteSpec{{Name: "x", PathPrefix: "/x", Upstream: "ghost"}}},
		{Upstreams: ups, Routes: []RouteSpec{{Name: "x", PathPrefix: "/x", Upstream: "a"}, {Name: "x", PathPrefix: "/y", Upstream: "a"}}},
		{Upstreams: ups, Routes: []RouteSpec{{Name: "x", PathPrefix: "/x", Upstream: "a"}, {Name: "y", PathPrefix: "/x/", Upstream: "a"}}},
		{Upstreams: append(ups, ups[0]), Routes: []RouteSpec{{Name: "x", PathPrefix: "/x", Upstream: "a"}}},
		{Upstreams: ups, Routes: nil}, // every request would be a 404
		{Upstreams: ups, Routes: []RouteSpec{{Name: "x", PathPrefix: "/x", Upstream: "a", Methods: []string{"GET", "PUT"}},
			{Name: "y", PathPrefix: "/x", Upstream: "a", Methods: []string{"put", "get"}}}}, // the same methods in another order
		{Upstreams: ups, Routes: []RouteSpec{{Name: "x", PathPrefix: "/x//y", Upstream: "a"}}}, // could never match
		{Upstreams: ups, Routes: []RouteSpec{{Name: "agg", PathPrefix: "/p", Aggregate: []PartSpec{{Name: "p", Upstream: "ghost", Path: "/"}}}}},
	}
	for i, c := range bad {
		if _, err := Compile(c); err == nil {
			t.Errorf("config %d accepted", i)
		}
	}
}

func TestRouterReloadIsAtomicAndVersioned(t *testing.T) {
	ups := []UpstreamSpec{{Name: "a", URL: "http://a"}, {Name: "b", URL: "http://b"}}
	r, err := NewRouter(Config{Version: 1, Upstreams: ups, Routes: []RouteSpec{{Name: "v1", PathPrefix: "/api", Upstream: "a"}}})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := r.Reload(Config{Version: 1, Upstreams: ups}); err == nil {
		t.Fatal("same version must be rejected")
	}
	// Readers run while the table flips between two versions; every lookup
	// must find a route (never a half-built table).
	var wg sync.WaitGroup
	stop := make(chan struct{})
	misses := 0
	var mu sync.Mutex
	for i := 0; i < 4; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case <-stop:
					return
				default:
				}
				if _, err := r.Load().Match("h", "GET", "/api/x"); err != nil {
					mu.Lock()
					misses++
					mu.Unlock()
				}
			}
		}()
	}
	for v := 2; v < 200; v++ {
		up := "a"
		if v%2 == 0 {
			up = "b"
		}
		if _, err := r.Reload(Config{Version: v, Upstreams: ups, Routes: []RouteSpec{{Name: "r", PathPrefix: "/api", Upstream: up}}}); err != nil {
			t.Fatal(err)
		}
	}
	close(stop)
	wg.Wait()
	if misses != 0 || r.Reloads() != 198 || r.Load().Version != 199 {
		t.Fatalf("misses %d reloads %d version %d", misses, r.Reloads(), r.Load().Version)
	}
}

func TestUnsafePathsAreFound(t *testing.T) {
	for target, want := range map[string]bool{
		"/":                         false,
		"/api/v1/users/7":           false,
		"/api/v1/users/7/":          false,
		"/a..b/.hidden/...":         false, // dots inside a name are fine
		"/a%20b/caf%C3%A9":          false,
		"/a/%252e%252e/b":           false, // a name that contains a percent sign
		"http://shop.example.com":   false, // absolute form without a path
		"/pub/../admin/secret":      true,
		"/pub/..":                   true,
		"/pub/./x":                  true,
		"/pub/%2e%2e/admin/secret":  true,
		"/pub/%2E./admin/secret":    true,
		"/pub/..;x=1/admin/secret":  true, // some servers cut ";x=1" off first
		"/pub/..%2fadmin%2fsecret":  true,
		"/pub/a%2Fb":                true,
		"/pub/..%5cadmin":           true,
		"/pub/a%5Cb":                true,
		"//admin/secret":            true,
		"/pub//admin":               true,
		"/pub/7//":                  true,
		"*":                         true,
		"http://shop.example.com//": true,
	} {
		u, err := url.ParseRequestURI(target)
		if err != nil {
			t.Fatalf("%s: %v", target, err)
		}
		if got := UnsafePath(u); got != want {
			t.Errorf("UnsafePath(%s) = %v, want %v", target, got, want)
		}
	}
}

func TestAllowedMethodsOfEveryMatchingRoute(t *testing.T) {
	tbl, err := Compile(Config{Version: 1, Upstreams: []UpstreamSpec{{Name: "a", URL: "http://a"}}, Routes: []RouteSpec{
		{Name: "read", PathPrefix: "/w", Methods: []string{"get"}, Upstream: "a"},
		{Name: "write", PathPrefix: "/w/x", Methods: []string{"PUT", "POST"}, Upstream: "a"},
		{Name: "wild", Host: "*.example.com", PathPrefix: "/w", Methods: []string{"PATCH"}, Upstream: "a"},
		{Name: "host", Host: "a.example.com", PathPrefix: "/w", Methods: []string{"OPTIONS"}, Upstream: "a"},
		{Name: "other", PathPrefix: "/other", Methods: []string{"DELETE"}, Upstream: "a"},
	}})
	if err != nil {
		t.Fatal(err)
	}
	for host, want := range map[string]string{"api.local": "GET POST PUT", "a.example.com:80": "GET OPTIONS PATCH POST PUT"} {
		if got := strings.Join(tbl.AllowedMethods(host, "/w/x/1"), " "); got != want {
			t.Errorf("%s: %q, want %q", host, got, want)
		}
	}
}
