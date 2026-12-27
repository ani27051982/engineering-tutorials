// Package sidecar shows the Sidecar pattern: cross-cutting concerns live in a
// proxy deployed next to the application, not in it.
//
// The application handler knows only its business. A Sidecar receives every
// request first and adds what every service needs: a credential from its
// configuration, a request id, one retry of a failed GET, and per-route
// metrics. Because those concerns live outside the app, Reconfigure changes
// them while the very same app keeps serving. In Kubernetes the sidecar is a
// second container in the pod (Envoy, the Linkerd proxy); here it is a value
// wrapping an apigateway.Handler.
//
// Behaviour matches fixtures/regression/sidecar.json.
//
// Author: Animesh Kumar Dubey
package sidecar

import (
	"fmt"
	"net/http"
	"sort"
	"strings"
	"sync"
	"unicode"

	"tutorials/designpatterns/microservices/apigateway"
	"tutorials/designpatterns/microservices/correlationid"
)

// AuthorizationHeader carries the platform credential.
const AuthorizationHeader = "Authorization"

// SidecarConfig is what the platform controls, separately from the app.
// It is a plain value: Reconfigure swaps the whole thing at once.
type SidecarConfig struct {
	// AuthToken is sent as "Authorization: Bearer <token>"; "" sends none.
	AuthToken string
	// RetryIdempotent retries a failed GET exactly once.
	RetryIdempotent bool
}

// RouteMetrics counts requests and final 5xx answers for "<METHOD> <path>".
type RouteMetrics struct {
	Route  string
	Count  int
	Errors int
}

// Sidecar is a proxy that adds auth, request ids, one GET retry and metrics
// to an application. It is safe for concurrent use and implements
// apigateway.Handler, so it can stand wherever the app stood.
type Sidecar struct {
	app    apigateway.Handler
	nextID func() string

	mu      sync.Mutex
	config  SidecarConfig
	metrics map[string]*RouteMetrics
	log     []string
}

// New wraps app. nextID makes ids for requests that arrive without one; pass
// nil for a counter ("req-1", "req-2", ...).
func New(app apigateway.Handler, config SidecarConfig, nextID func() string) *Sidecar {
	if nextID == nil {
		n := 0 // guarded by s.mu: nextID is only called with the lock held
		nextID = func() string {
			n++
			return fmt.Sprintf("req-%d", n)
		}
	}
	return &Sidecar{app: app, nextID: nextID, config: config, metrics: make(map[string]*RouteMetrics)}
}

// Config returns the configuration in force.
func (s *Sidecar) Config() SidecarConfig {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.config
}

// Reconfigure replaces the configuration for later requests; the app is untouched.
func (s *Sidecar) Reconfigure(config SidecarConfig) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.config = config
}

// Handle forwards req to the app with the configured concerns. It never
// returns an error: an app error becomes "502 app error: <message>", because
// the proxy must always answer.
func (s *Sidecar) Handle(req apigateway.Request) (apigateway.Response, error) {
	method := req.Method
	if method == "" {
		method = http.MethodGet
	}
	s.mu.Lock()
	// Read the config once so one request never sees half of a reconfigure.
	config := s.config
	id := lookup(req.Headers, apigateway.RequestIDHeader)
	if !correlationid.IsValidCorrelationID(id) {
		id = s.nextID()
	}
	s.mu.Unlock()

	headers := without(req.Headers, apigateway.RequestIDHeader)
	headers[apigateway.RequestIDHeader] = id
	if config.AuthToken != "" {
		// The platform owns the credential, so it replaces whatever the caller sent.
		headers = without(headers, AuthorizationHeader)
		headers[AuthorizationHeader] = "Bearer " + config.AuthToken
	}
	forwarded := apigateway.Request{Method: method, Path: req.Path, Headers: headers, Body: req.Body}

	// Only GET is retried: retrying a POST that failed after the app acted would do it twice.
	maxAttempts := 1
	if config.RetryIdempotent && method == http.MethodGet {
		maxAttempts = 2
	}
	var resp apigateway.Response
	attempts := 0
	for {
		attempts++
		resp = s.callApp(forwarded)
		if resp.Status < 500 || attempts >= maxAttempts {
			break
		}
	}

	route := method + " " + req.Path
	s.mu.Lock()
	m := s.metrics[route]
	if m == nil {
		m = &RouteMetrics{Route: route}
		s.metrics[route] = m
	}
	m.Count++ // once per request, however many attempts it took
	if resp.Status >= 500 {
		m.Errors++
	}
	s.log = append(s.log, fmt.Sprintf("%s %s %s -> %d attempts=%d", id, logSafe(method), logSafe(req.Path), resp.Status, attempts))
	s.mu.Unlock()

	out := apigateway.Response{Status: resp.Status, Body: resp.Body, Headers: without(resp.Headers, apigateway.RequestIDHeader)}
	out.Headers[apigateway.RequestIDHeader] = id
	return out, nil
}

// callApp turns an app error into a 502 so that the retry rule treats it
// like any other failure.
func (s *Sidecar) callApp(req apigateway.Request) apigateway.Response {
	resp, err := s.app.Handle(req)
	if err != nil {
		return apigateway.Response{Status: http.StatusBadGateway, Body: "app error: " + err.Error()}
	}
	if resp.Status == 0 {
		resp.Status = http.StatusOK
	}
	return resp
}

// Metrics returns a copy of the counters, sorted by route.
func (s *Sidecar) Metrics() []RouteMetrics {
	s.mu.Lock()
	defer s.mu.Unlock()
	out := make([]RouteMetrics, 0, len(s.metrics))
	for _, m := range s.metrics {
		out = append(out, *m)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].Route < out[j].Route })
	return out
}

// Log returns a copy of the log: one line per request,
// "<id> <METHOD> <path> -> <status> attempts=<n>".
func (s *Sidecar) Log() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]string(nil), s.log...)
}

// logSafe writes spaces, control characters and the Unicode line separators as
// %XX. The caller chooses the path; written raw, "/x\nreq-9 GET /admin -> 200"
// would add a line to the log that no request ever made.
func logSafe(text string) string {
	var b strings.Builder
	for _, r := range text {
		if r == ' ' || unicode.IsControl(r) || r == '\u2028' || r == '\u2029' {
			for _, c := range []byte(string(r)) {
				fmt.Fprintf(&b, "%%%02X", c)
			}
		} else {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// lookup finds a header case-insensitively: a client may send "x-request-id".
func lookup(headers map[string]string, name string) string {
	for k, v := range headers {
		if strings.EqualFold(k, name) {
			return v
		}
	}
	return ""
}

// without copies headers, dropping name in any spelling, so that setting the
// canonical spelling afterwards can never leave two copies.
func without(headers map[string]string, name string) map[string]string {
	out := make(map[string]string, len(headers)+1)
	for k, v := range headers {
		if !strings.EqualFold(k, name) {
			out[k] = v
		}
	}
	return out
}
