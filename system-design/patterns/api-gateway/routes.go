// The route table: which upstream serves a request, matched by host and
// longest path prefix, with versioned routes and an atomic hot reload.
//
// A Table is immutable once built. Router holds a pointer to the current
// table and Reload swaps it in one atomic store, so a request that started
// on version 3 finishes on version 3 and the next one sees version 4: no
// request ever sees half of an update, and nothing is locked on the hot
// path.
//
// Author: Animesh Kumar Dubey

package gateway

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"sort"
	"strings"
	"sync/atomic"
	"time"
)

// Config is everything the gateway reloads at once: upstreams and routes.
type Config struct {
	Version   int            `json:"version"`
	Upstreams []UpstreamSpec `json:"upstreams"`
	Routes    []RouteSpec    `json:"routes"`
}

// UpstreamSpec names a service behind the gateway.
type UpstreamSpec struct {
	Name string `json:"name"`
	URL  string `json:"url"`
	// MaxConcurrent caps in-flight requests to this upstream from one
	// gateway instance (a bulkhead); 0 means no cap.
	MaxConcurrent int `json:"max_concurrent,omitempty"`
}

// RouteSpec is one routing rule.
type RouteSpec struct {
	Name string `json:"name"`
	// Host matches the Host header: "" matches any host, "api.example.com"
	// matches exactly, "*.example.com" matches any subdomain.
	Host string `json:"host,omitempty"`
	// PathPrefix matches on path-segment boundaries: "/api/v1/users"
	// matches "/api/v1/users" and "/api/v1/users/7", never "/api/v1/usersx".
	PathPrefix string   `json:"path_prefix"`
	Methods    []string `json:"methods,omitempty"` // empty: any method
	Upstream   string   `json:"upstream,omitempty"`
	// Rewrite replaces the matched prefix before forwarding, so
	// /api/v1/users/7 can become /users/7 on the users service.
	Rewrite string `json:"rewrite,omitempty"`
	// Public routes skip authentication (anonymous clients are rate
	// limited by IP instead).
	Public bool `json:"public,omitempty"`
	// Deprecated adds a Deprecation header (an old API version).
	Deprecated bool `json:"deprecated,omitempty"`
	// TimeoutMs is the whole request budget at the gateway, retries
	// included. TryTimeoutMs caps one attempt (default: TimeoutMs).
	TimeoutMs    int `json:"timeout_ms,omitempty"`
	TryTimeoutMs int `json:"try_timeout_ms,omitempty"`
	// Retries is the number of extra attempts for idempotent methods.
	Retries int `json:"retries,omitempty"`
	// CacheTTLMs > 0 caches 200 responses to GET for at most this long
	// (less if the upstream's Cache-Control max-age is shorter).
	CacheTTLMs   int   `json:"cache_ttl_ms,omitempty"`
	MaxBodyBytes int64 `json:"max_body_bytes,omitempty"`
	// Aggregate turns the route into a fan-out: one client call, several
	// upstream calls, one merged JSON answer.
	Aggregate []PartSpec `json:"aggregate,omitempty"`
}

// PartSpec is one upstream call of an aggregate route. In Path, "{rest}"
// is replaced by what follows the route prefix (for example the user id).
type PartSpec struct {
	Name     string `json:"name"`
	Upstream string `json:"upstream"`
	Path     string `json:"path"`
	Required bool   `json:"required,omitempty"`
}

// Route is a validated, compiled RouteSpec.
type Route struct {
	RouteSpec
	hostKind int // 2 exact, 1 wildcard, 0 any
	methods  map[string]bool
	// since is the config version in which this route, as it is now, first
	// appeared. It is part of the cache key: a reload that changes a route
	// leaves the answers of the old route behind, and only those.
	since int
}

// Timeout returns the route's request budget (default 5 s).
func (r *Route) Timeout() time.Duration {
	if r.TimeoutMs <= 0 {
		return 5 * time.Second
	}
	return time.Duration(r.TimeoutMs) * time.Millisecond
}

// TryTimeout returns the per-attempt timeout.
func (r *Route) TryTimeout() time.Duration {
	if r.TryTimeoutMs <= 0 {
		return r.Timeout()
	}
	return time.Duration(r.TryTimeoutMs) * time.Millisecond
}

// AllowsMethod reports whether the route accepts the method.
func (r *Route) AllowsMethod(m string) bool { return len(r.methods) == 0 || r.methods[m] }

// RewritePath maps an incoming path to the upstream path.
func (r *Route) RewritePath(path string) string {
	if r.Rewrite == "" {
		return path
	}
	rest := strings.TrimPrefix(path, strings.TrimSuffix(r.PathPrefix, "/"))
	out := strings.TrimSuffix(r.Rewrite, "/") + rest
	if out == "" {
		return "/"
	}
	return out
}

// Rest returns what follows the prefix, without the leading slash.
func (r *Route) Rest(path string) string {
	return strings.TrimPrefix(strings.TrimPrefix(path, strings.TrimSuffix(r.PathPrefix, "/")), "/")
}

// Table is an immutable, compiled route table.
type Table struct {
	Version int
	Config  Config
	exact   map[string][]*Route // host -> routes, longest prefix first
	wild    map[string][]*Route // ".example.com" -> routes
	any     []*Route
	// upstreams is filled by the gateway, so a request gets its route and
	// the upstream objects from the same snapshot.
	upstreams map[string]*Upstream
}

// Match errors.
var (
	ErrNoRoute          = errors.New("no route")
	ErrMethodNotAllowed = errors.New("method not allowed")
)

// UnsafePath reports whether a request path must be refused before routing.
// The gateway picks the route (and with it: public or not) by the path it
// sees. If the service behind it reads the same path in another way, a
// client can match a public route and reach something else: many servers
// turn /pub/../admin into /admin. So a path has to mean the same to
// everybody: no "." or ".." segment (also as ".." plus a ";parameter", which
// some servers cut off first), no encoded slash, no backslash, no empty
// segment.
func UnsafePath(u *url.URL) bool {
	return unsafePath(u.Path) || strings.Contains(strings.ToLower(u.RawPath), "%2f")
}

func unsafePath(p string) bool {
	if p == "" { // http://host without a path is the same as /
		return false
	}
	if p[0] != '/' || strings.Contains(p, "//") || strings.Contains(p, `\`) {
		return true
	}
	for rest := p[1:]; rest != ""; {
		seg, next, _ := strings.Cut(rest, "/")
		seg, _, _ = strings.Cut(seg, ";")
		if seg == "." || seg == ".." {
			return true
		}
		rest = next
	}
	return false
}

// Match finds the route for host and path: routes for the exact host first,
// then wildcard hosts (most specific suffix first), then host-less routes,
// and in each group the longest matching prefix. A path match whose methods
// exclude method gives ErrMethodNotAllowed (HTTP 405) unless another route
// accepts the method.
func (t *Table) Match(host, method, path string) (*Route, error) {
	host = normalizeHost(host)
	var methodMiss bool
	try := func(routes []*Route) *Route {
		for _, r := range routes {
			if !prefixMatch(r.PathPrefix, path) {
				continue
			}
			if r.AllowsMethod(method) {
				return r
			}
			methodMiss = true
		}
		return nil
	}
	if r := try(t.exact[host]); r != nil {
		return r, nil
	}
	for i := strings.IndexByte(host, '.'); i >= 0; {
		if r := try(t.wild[host[i:]]); r != nil {
			return r, nil
		}
		j := strings.IndexByte(host[i+1:], '.')
		if j < 0 {
			break
		}
		i += j + 1
	}
	if r := try(t.any); r != nil {
		return r, nil
	}
	if methodMiss {
		return nil, ErrMethodNotAllowed
	}
	return nil, ErrNoRoute
}

// AllowedMethods lists, sorted, the methods of every route that matches host
// and path: the Allow header of a 405 answer.
func (t *Table) AllowedMethods(host, path string) []string {
	host = normalizeHost(host)
	set := map[string]bool{}
	add := func(routes []*Route) {
		for _, r := range routes {
			if prefixMatch(r.PathPrefix, path) {
				for m := range r.methods {
					set[m] = true
				}
			}
		}
	}
	add(t.exact[host])
	for suffix, routes := range t.wild {
		if strings.HasSuffix(host, suffix) {
			add(routes)
		}
	}
	add(t.any)
	return sortedKeys(set)
}

// Routes returns every route, in match order within each host group.
func (t *Table) Routes() []*Route {
	var out []*Route
	for _, h := range sortedKeys(t.exact) {
		out = append(out, t.exact[h]...)
	}
	for _, h := range sortedKeys(t.wild) {
		out = append(out, t.wild[h]...)
	}
	return append(out, t.any...)
}

func prefixMatch(prefix, path string) bool {
	p := strings.TrimSuffix(prefix, "/")
	if p == "" { // "/" is a catch-all
		return true
	}
	return path == p || strings.HasPrefix(path, p+"/")
}

func normalizeHost(h string) string {
	if hh, _, err := net.SplitHostPort(h); err == nil {
		h = hh
	}
	return strings.ToLower(strings.TrimSuffix(h, "."))
}

// Compile validates cfg and builds a Table. It rejects the whole config on
// the first problem, so a bad reload can never replace a good table.
func Compile(cfg Config) (*Table, error) {
	if len(cfg.Routes) == 0 {
		return nil, errors.New("config has no routes: every request would get a 404")
	}
	ups := map[string]bool{}
	for _, u := range cfg.Upstreams {
		if u.Name == "" || u.URL == "" {
			return nil, fmt.Errorf("upstream %q: name and url are required", u.Name)
		}
		if ups[u.Name] {
			return nil, fmt.Errorf("upstream %q defined twice", u.Name)
		}
		ups[u.Name] = true
	}
	t := &Table{Version: cfg.Version, Config: cfg, exact: map[string][]*Route{}, wild: map[string][]*Route{}}
	names := map[string]bool{}
	seen := map[string]bool{}
	for _, spec := range cfg.Routes {
		if spec.Name == "" || names[spec.Name] {
			return nil, fmt.Errorf("route %q: name missing or duplicated", spec.Name)
		}
		names[spec.Name] = true
		if !strings.HasPrefix(spec.PathPrefix, "/") {
			return nil, fmt.Errorf("route %q: path_prefix must start with /", spec.Name)
		}
		if unsafePath(spec.PathPrefix) { // such requests are refused, so it could never match
			return nil, fmt.Errorf("route %q: path_prefix %q has an empty or dot segment", spec.Name, spec.PathPrefix)
		}
		if len(spec.Aggregate) == 0 && !ups[spec.Upstream] {
			return nil, fmt.Errorf("route %q: unknown upstream %q", spec.Name, spec.Upstream)
		}
		for _, p := range spec.Aggregate {
			if !ups[p.Upstream] {
				return nil, fmt.Errorf("route %q part %q: unknown upstream %q", spec.Name, p.Name, p.Upstream)
			}
		}
		r := &Route{RouteSpec: spec, methods: map[string]bool{}, since: cfg.Version}
		for _, m := range spec.Methods {
			r.methods[strings.ToUpper(m)] = true
		}
		host := strings.ToLower(spec.Host)
		key := host + " " + strings.TrimSuffix(spec.PathPrefix, "/") + " " + strings.Join(sortedKeys(r.methods), ",")
		if seen[key] {
			return nil, fmt.Errorf("route %q: same host, prefix and methods as another route", spec.Name)
		}
		seen[key] = true
		switch {
		case host == "":
			t.any = append(t.any, r)
		case strings.HasPrefix(host, "*."):
			r.hostKind = 1
			t.wild[host[1:]] = append(t.wild[host[1:]], r)
		default:
			r.hostKind = 2
			t.exact[host] = append(t.exact[host], r)
		}
	}
	byLen := func(rs []*Route) {
		sort.SliceStable(rs, func(i, j int) bool {
			return len(strings.TrimSuffix(rs[i].PathPrefix, "/")) > len(strings.TrimSuffix(rs[j].PathPrefix, "/"))
		})
	}
	for _, rs := range t.exact {
		byLen(rs)
	}
	for _, rs := range t.wild {
		byLen(rs)
	}
	byLen(t.any)
	return t, nil
}

// Router holds the current table. Load is one atomic read, so the hot path
// takes no lock; Reload builds the new table off to the side and swaps it in.
type Router struct {
	cur     atomic.Pointer[Table]
	reloads atomic.Int64
}

// NewRouter compiles cfg into the first table.
func NewRouter(cfg Config) (*Router, error) {
	t, err := Compile(cfg)
	if err != nil {
		return nil, err
	}
	r := &Router{}
	r.cur.Store(t)
	return r, nil
}

// Load returns the current table. A request should call it once and use
// that table for its whole life.
func (r *Router) Load() *Table { return r.cur.Load() }

// Reload compiles cfg and swaps it in. On error the old table stays.
// Versions must increase, so a delayed push of an old config cannot roll
// the gateway back.
func (r *Router) Reload(cfg Config) (*Table, error) {
	t, err := Compile(cfg)
	if err != nil {
		return nil, err
	}
	for {
		old := r.cur.Load()
		if cfg.Version <= old.Version {
			return nil, fmt.Errorf("config version %d is not newer than %d", cfg.Version, old.Version)
		}
		if r.cur.CompareAndSwap(old, t) {
			r.reloads.Add(1)
			return t, nil
		}
	}
}

// Reloads returns how many reloads succeeded.
func (r *Router) Reloads() int64 { return r.reloads.Load() }
