// Package apigateway shows the API Gateway pattern: one entry point that
// receives every client request, picks the backend service by path prefix,
// adds cross-cutting concerns (here a request id for tracing) and maps
// backend failures to HTTP status codes. Clients learn one address; services
// stay private and can move or split without clients noticing.
//
// The gateway is in-process and deterministic: services are Handler values
// and request ids come from an injected generator. Gateway also implements
// net/http.Handler, so the same object can serve real HTTP traffic.
//
// Routing matches fixtures/regression/apigateway.json: longest prefix wins,
// prefixes match only on path-segment boundaries ("/users" matches "/users"
// and "/users/42" but not "/usersx"), and "/" is a catch-all.
//
// Author: Animesh Kumar Dubey
package apigateway

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"sort"
	"strings"
	"sync"
)

// Sentinel errors.
var (
	ErrInvalidPrefix = errors.New("apigateway: prefix must start with / and not end with / (except \"/\")")
	ErrEmptyService  = errors.New("apigateway: service name is empty")
)

// RequestIDHeader carries the correlation id across services.
const RequestIDHeader = "X-Request-Id"

// NotFound is what Router.Resolve returns when no route matches.
const NotFound = "404"

// Route maps a path prefix to a service name.
type Route struct {
	Prefix  string
	Service string
}

// Router resolves paths to service names. It is safe for concurrent use.
type Router struct {
	mu     sync.RWMutex
	routes []Route
}

// NewRouter returns an empty router.
func NewRouter() *Router { return &Router{} }

// Add registers a route. Adding the same prefix again replaces its service.
func (r *Router) Add(prefix, service string) error {
	if !strings.HasPrefix(prefix, "/") || (prefix != "/" && strings.HasSuffix(prefix, "/")) {
		return fmt.Errorf("%w: %q", ErrInvalidPrefix, prefix)
	}
	if service == "" {
		return ErrEmptyService
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	for i := range r.routes {
		if r.routes[i].Prefix == prefix {
			r.routes[i].Service = service
			return nil
		}
	}
	r.routes = append(r.routes, Route{Prefix: prefix, Service: service})
	return nil
}

// matches reports whether prefix covers path on a segment boundary.
// The boundary rule is the whole point: a plain strings.HasPrefix would send
// "/usersx" to the "/users" service.
func matches(prefix, path string) bool {
	return prefix == "/" || path == prefix || strings.HasPrefix(path, prefix+"/")
}

// Match returns the service for path and true, or "" and false.
// The longest matching prefix wins, so "/users/admin" beats "/users".
// Cost: O(routes); a trie would make it O(path length) for big tables.
func (r *Router) Match(path string) (string, bool) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	best, bestLen := "", -1
	for _, rt := range r.routes {
		if matches(rt.Prefix, path) && len(rt.Prefix) > bestLen {
			best, bestLen = rt.Service, len(rt.Prefix)
		}
	}
	return best, bestLen >= 0
}

// Resolve is Match with the fixture convention: NotFound ("404") on a miss.
func (r *Router) Resolve(path string) string {
	if s, ok := r.Match(path); ok {
		return s
	}
	return NotFound
}

// Routes returns the routes sorted by prefix (for display and debugging).
func (r *Router) Routes() []Route {
	r.mu.RLock()
	defer r.mu.RUnlock()
	out := append([]Route(nil), r.routes...)
	sort.Slice(out, func(i, j int) bool { return out[i].Prefix < out[j].Prefix })
	return out
}

// Request is the gateway's transport-neutral request.
type Request struct {
	Method  string
	Path    string
	Headers map[string]string
	Body    string
}

// Response is the gateway's transport-neutral response.
type Response struct {
	Status  int
	Headers map[string]string
	Body    string
}

// Handler is a backend service as seen by the gateway. Returning an error
// means "the call failed" (timeout, open breaker, crash). A backend that
// wants to answer 4xx returns a Response with that status and nil error.
type Handler interface {
	Handle(Request) (Response, error)
}

// HandlerFunc adapts a function to Handler (like http.HandlerFunc).
type HandlerFunc func(Request) (Response, error)

// Handle calls f.
func (f HandlerFunc) Handle(r Request) (Response, error) { return f(r) }

// Gateway forwards requests to registered service handlers.
type Gateway struct {
	router   *Router
	mu       sync.RWMutex
	services map[string]Handler
	nextID   func() string
}

// NewGateway returns a gateway using router. nextID generates request ids;
// pass nil to use a counter ("req-1", "req-2", ...).
func NewGateway(router *Router, nextID func() string) *Gateway {
	if nextID == nil {
		var mu sync.Mutex
		n := 0
		nextID = func() string {
			mu.Lock()
			defer mu.Unlock()
			n++
			return fmt.Sprintf("req-%d", n)
		}
	}
	return &Gateway{router: router, services: make(map[string]Handler), nextID: nextID}
}

// Register attaches the handler for a service name.
func (g *Gateway) Register(service string, h Handler) {
	g.mu.Lock()
	defer g.mu.Unlock()
	g.services[service] = h
}

// Handle routes one request:
//   - no route matches            -> 404
//   - route but no handler        -> 502 (gateway misconfigured)
//   - handler returned an error   -> 503 (service unavailable)
//   - otherwise the handler's response, passed through.
//
// Every response carries X-Request-Id. An id sent by the client is kept, so
// one id follows a request through every hop; otherwise a new one is made.
func (g *Gateway) Handle(req Request) Response {
	headers := make(map[string]string, len(req.Headers)+1)
	for k, v := range req.Headers {
		headers[http.CanonicalHeaderKey(k)] = v
	}
	id := headers[RequestIDHeader]
	if id == "" {
		id = g.nextID()
		headers[RequestIDHeader] = id
	}
	req.Headers = headers // never mutate the caller's map

	respond := func(status int, body string) Response {
		return Response{Status: status, Headers: map[string]string{RequestIDHeader: id}, Body: body}
	}
	service, ok := g.router.Match(req.Path)
	if !ok {
		return respond(http.StatusNotFound, "no route for "+req.Path)
	}
	g.mu.RLock()
	h, ok := g.services[service]
	g.mu.RUnlock()
	if !ok {
		return respond(http.StatusBadGateway, "no handler for "+service)
	}
	resp, err := h.Handle(req)
	if err != nil {
		// Not err.Error(): it can name hosts, tables or queries. That belongs in
		// the service's own log, not in an answer to the outside.
		return respond(http.StatusServiceUnavailable, service+" unavailable")
	}
	out := Response{Status: resp.Status, Body: resp.Body, Headers: make(map[string]string, len(resp.Headers)+1)}
	if out.Status == 0 {
		out.Status = http.StatusOK
	}
	for k, v := range resp.Headers {
		out.Headers[http.CanonicalHeaderKey(k)] = v
	}
	out.Headers[RequestIDHeader] = id
	return out
}

// ServeHTTP adapts real HTTP traffic to Handle, so the gateway can sit
// behind net/http.Server (or httptest.Server in tests). Multi-valued headers
// keep only their first value, a simplification of this tutorial.
func (g *Gateway) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	body, err := io.ReadAll(r.Body)
	if err != nil {
		http.Error(w, "cannot read body", http.StatusBadRequest)
		return
	}
	headers := make(map[string]string, len(r.Header))
	for k := range r.Header {
		headers[k] = r.Header.Get(k)
	}
	resp := g.Handle(Request{Method: r.Method, Path: r.URL.Path, Headers: headers, Body: string(body)})
	for k, v := range resp.Headers {
		w.Header().Set(k, v)
	}
	w.WriteHeader(resp.Status)
	io.WriteString(w, resp.Body)
}
