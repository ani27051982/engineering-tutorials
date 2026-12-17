// Package stranglerfig shows the Strangler Fig pattern: replace a legacy
// system one route at a time, with a router in front of both.
//
// Each routed path prefix has a mode:
//
//   - none: the legacy system answers (the default for everything);
//   - Migrated: the modern service answers;
//   - Shadow: legacy answers, but GETs are also sent to the modern service
//     and differences are logged, so new code meets real traffic before
//     anyone depends on it.
//
// Prefixes match on path-segment boundaries and the longest one wins,
// exactly like the API gateway's router. Rollback removes a prefix: legacy is
// back at once. Behaviour matches fixtures/regression/stranglerfig.json.
//
// Author: Animesh Kumar Dubey
package stranglerfig

import (
	"errors"
	"fmt"
	"net/http"
	"sort"
	"strings"
	"sync"

	"tutorials/designpatterns/microservices/apigateway"
)

// Names returned by StranglerRouter.Route.
const (
	Legacy = "legacy"
	Modern = "modern"
)

// RouteMode is how a routed prefix is served.
type RouteMode string

// The two modes (the fixture spelling).
const (
	Shadow   RouteMode = "shadow"
	Migrated RouteMode = "migrated"
)

// Sentinel errors.
var (
	ErrInvalidPrefix = errors.New("stranglerfig: prefix must start with / and not end with / (except \"/\")")
	ErrAlreadyRouted = errors.New("stranglerfig: prefix is already routed in that mode")
	ErrNotRouted     = errors.New("stranglerfig: prefix is not migrated or shadowed")
)

// StranglerRouter routes each request to the legacy system or the modern
// service. It is safe for concurrent use and implements apigateway.Handler.
type StranglerRouter struct {
	legacy, modern apigateway.Handler

	mu         sync.Mutex
	modes      map[string]RouteMode
	mismatches []string
}

// New returns a router that sends everything to legacy.
func New(legacy, modern apigateway.Handler) *StranglerRouter {
	return &StranglerRouter{legacy: legacy, modern: modern, modes: make(map[string]RouteMode)}
}

func check(prefix string) error {
	if !strings.HasPrefix(prefix, "/") || (prefix != "/" && strings.HasSuffix(prefix, "/")) {
		return fmt.Errorf("%w: %q", ErrInvalidPrefix, prefix)
	}
	return nil
}

// Shadow starts shadowing a prefix that is not routed yet.
func (r *StranglerRouter) Shadow(prefix string) error {
	if err := check(prefix); err != nil {
		return err
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if mode, ok := r.modes[prefix]; ok {
		return fmt.Errorf("%w: %s is %s", ErrAlreadyRouted, prefix, mode)
	}
	r.modes[prefix] = Shadow
	return nil
}

// Migrate sends a prefix to the modern service (from nothing or from Shadow).
func (r *StranglerRouter) Migrate(prefix string) error {
	if err := check(prefix); err != nil {
		return err
	}
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.modes[prefix] == Migrated {
		return fmt.Errorf("%w: %s is migrated", ErrAlreadyRouted, prefix)
	}
	r.modes[prefix] = Migrated
	return nil
}

// Rollback forgets a prefix so that legacy (or a shorter prefix) serves it again.
func (r *StranglerRouter) Rollback(prefix string) error {
	r.mu.Lock()
	defer r.mu.Unlock()
	if _, ok := r.modes[prefix]; !ok {
		return fmt.Errorf("%w: %q", ErrNotRouted, prefix)
	}
	delete(r.modes, prefix)
	return nil
}

// modeFor returns the mode of the longest matching prefix, or "".
func (r *StranglerRouter) modeFor(path string) RouteMode {
	r.mu.Lock()
	defer r.mu.Unlock()
	var best RouteMode
	bestLen := -1
	for prefix, mode := range r.modes {
		// Whole segments only: "/orders" must not capture "/ordersx".
		if matches(prefix, path) && len(prefix) > bestLen {
			best, bestLen = mode, len(prefix)
		}
	}
	return best
}

func matches(prefix, path string) bool {
	return prefix == "/" || path == prefix || strings.HasPrefix(path, prefix+"/")
}

// Route reports who answers path: Modern or Legacy (shadowed paths are
// answered by legacy).
func (r *StranglerRouter) Route(path string) string {
	if r.modeFor(path) == Migrated {
		return Modern
	}
	return Legacy
}

// Handle serves req. In shadow mode a GET is also sent to the modern service
// and compared; the caller always gets legacy's answer. Errors from the
// answering system are returned unchanged.
func (r *StranglerRouter) Handle(req apigateway.Request) (apigateway.Response, error) {
	mode := r.modeFor(req.Path)
	if mode == Migrated {
		return r.modern.Handle(req)
	}
	resp, err := r.legacy.Handle(req)
	if err != nil {
		return resp, err
	}
	method := req.Method
	if method == "" {
		method = http.MethodGet
	}
	// Shadowing a write would perform it twice (two orders, two charges).
	if mode == Shadow && method == http.MethodGet {
		r.compare(method, req, resp)
	}
	return resp, nil
}

func (r *StranglerRouter) compare(method string, req apigateway.Request, legacy apigateway.Response) {
	modern, err := r.modern.Handle(req)
	var modernText string
	if err != nil {
		// A broken shadow must never affect the user: log it and move on.
		modernText = "error"
	} else if modern.Status == legacy.Status && modern.Body == legacy.Body {
		return
	} else {
		modernText = fmt.Sprintf("%d:%s", modern.Status, modern.Body)
	}
	line := fmt.Sprintf("%s %s legacy=%d:%s modern=%s", method, req.Path, legacy.Status, legacy.Body, modernText)
	r.mu.Lock()
	r.mismatches = append(r.mismatches, line)
	r.mu.Unlock()
}

// Mismatches returns a copy of the shadow differences, oldest first.
func (r *StranglerRouter) Mismatches() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	return append([]string(nil), r.mismatches...)
}

// Routes returns "<prefix>=<mode>" for every routed prefix, sorted by prefix.
func (r *StranglerRouter) Routes() []string {
	r.mu.Lock()
	defer r.mu.Unlock()
	out := make([]string, 0, len(r.modes))
	for prefix, mode := range r.modes {
		out = append(out, fmt.Sprintf("%s=%s", prefix, mode))
	}
	// Sorting "<prefix>=<mode>" strings could differ from sorting prefixes
	// ("/a/b=" vs "/a="), so sort by the prefix part.
	sort.Slice(out, func(i, j int) bool {
		return out[i][:strings.LastIndex(out[i], "=")] < out[j][:strings.LastIndex(out[j], "=")]
	})
	return out
}
