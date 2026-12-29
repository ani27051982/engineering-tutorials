// Small HTTP JSON service in front of a ring that routes keys to nodes and lets
// operators list, add and remove nodes, with Prometheus metrics, JSON request
// logs carrying a request id, a ring version on every answer and a hot-key
// table.
//
// Author: Animesh Kumar Dubey

package chash

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"runtime/debug"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

// Router is a small HTTP service in front of a Ring. Clients that cannot
// embed the ring (a shell script, a service in another language) ask it
// where a key lives; operators add and remove nodes through it.
//
//	GET    /route/{key}?replicas=N&spread=zone -> {"key","hash","node","replicas"}
//	GET    /nodes                   -> {"nodes","vnodes","share_ppm"} (+ "weights", "zones", "racks" when set)
//	POST   /nodes  {"name":"e"}     -> 201 {"nodes": [...]}, 409 if present or the ring is full
//	                                   (optional "weight", "zone", "rack")
//	DELETE /nodes/{name}            -> 204, 404 if absent
//	GET    /hotkeys?n=10            -> the most looked-up keys (Space-Saving)
//	GET    /metrics                 -> Prometheus text format
//	GET    /healthz                 -> 200 ok
//
// Every answer carries X-Ring-Version (the ring's membership version) and
// X-Request-Id (the client's, or a generated one). A client that caches the
// ring compares X-Ring-Version with its own and refreshes from GET /nodes
// when they differ; a request sent with an older X-Ring-Version is counted
// in chash_stale_client_views_total. The version counts the changes of this
// router's own ring and starts at 1 with the process, so it means nothing to
// a second router, or to the same one after a restart. In production the
// number has to come from the membership service.
//
// The ring is a plain Ring: a node added here owns its keys, reads included,
// from the next lookup on. Joining without read misses needs the states of
// Membership (membership.go) and somebody to move the data (cluster.go).
//
// Errors are JSON objects {"error": "..."}: 400 for bad input, 404 for an
// unknown node or path, 405 for a wrong method, 409 for a duplicate node or
// a full ring, 413 for a body over 4 KiB, 503 when the ring is empty (the
// caller can retry later; nothing is wrong with its request).
//
// There is no login. Whoever can reach the port can change the ring, so in
// production the membership calls belong on a separate, protected port.
type Router struct {
	ring     *Ring
	replicas int
	mux      *http.ServeMux
	metrics  *RouterMetrics
	log      *slog.Logger
	hot      *TopK
	nextID   atomic.Uint64
	max      int // points on the ring
}

// RouterConfig configures NewRouterWith.
type RouterConfig struct {
	// Replicas is the default preference-list length (values below 1 become 1).
	Replicas int
	// Metrics receives the router's metrics; nil creates a fresh set.
	Metrics *RouterMetrics
	// Logger gets one JSON line per request; nil logs nothing.
	Logger *slog.Logger
	// HotKeyCounters is the size of the Space-Saving table behind
	// /hotkeys (0 means 64).
	HotKeyCounters int
	// MaxPoints limits the virtual nodes on the ring (0 means
	// DefaultMaxPoints). Every add sorts all points while lookups wait, so
	// without a limit anyone who can add nodes can stall the router.
	MaxPoints int
}

// DefaultMaxPoints is room for 625 nodes of weight 1 with 160 virtual nodes.
const DefaultMaxPoints = 100_000

// maxRequestID is the longest X-Request-Id taken over from a client.
const maxRequestID = 128

// RouterMetrics are the router's Prometheus metrics.
type RouterMetrics struct {
	Registry *Registry
	// Requests counts HTTP requests by handler and status code.
	Requests *CounterVec
	// Duration is the time spent answering, all handlers.
	Duration *Histogram
	// Lookups counts route lookups by owner node: a node far above the
	// others is a hot node (a hot key or an unlucky arc).
	Lookups *CounterVec
	// Changes counts membership changes by operation (add, remove).
	Changes *CounterVec
	// StaleViews counts requests that carried an older X-Ring-Version.
	StaleViews *CounterVec
}

// RouterLatencyBuckets suit lookups that take microseconds.
var RouterLatencyBuckets = []float64{0.00005, 0.0001, 0.00025, 0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.1, 1}

// NewRouterMetrics creates the metrics in a new registry.
func NewRouterMetrics() *RouterMetrics {
	r := NewRegistry()
	return &RouterMetrics{
		Registry:   r,
		Requests:   r.NewCounterVec("chash_http_requests_total", "HTTP requests by handler and status code.", "handler", "code"),
		Duration:   r.NewHistogram("chash_http_request_duration_seconds", "Time to answer a request, all handlers.", RouterLatencyBuckets),
		Lookups:    r.NewCounterVec("chash_route_lookups_total", "Route lookups by owner node.", "node"),
		Changes:    r.NewCounterVec("chash_membership_changes_total", "Membership changes by operation.", "op"),
		StaleViews: r.NewCounterVec("chash_stale_client_views_total", "Requests sent with an older ring version.", "handler"),
	}
}

// NewRouter serves ring. defaultReplicas is the preference-list length
// returned when a request does not ask for one (values below 1 become 1).
func NewRouter(ring *Ring, defaultReplicas int) *Router {
	return NewRouterWith(ring, RouterConfig{Replicas: defaultReplicas})
}

// NewRouterWith serves ring with metrics, logs and the hot-key table.
func NewRouterWith(ring *Ring, cfg RouterConfig) *Router {
	if cfg.Replicas < 1 {
		cfg.Replicas = 1
	}
	if cfg.Metrics == nil {
		cfg.Metrics = NewRouterMetrics()
	}
	if cfg.HotKeyCounters <= 0 {
		cfg.HotKeyCounters = 64
	}
	if cfg.MaxPoints <= 0 {
		cfg.MaxPoints = DefaultMaxPoints
	}
	rt := &Router{ring: ring, replicas: cfg.Replicas, mux: http.NewServeMux(), metrics: cfg.Metrics,
		log: cfg.Logger, hot: NewTopK(cfg.HotKeyCounters), max: cfg.MaxPoints}
	m := rt.metrics.Registry
	m.NewGaugeFunc("chash_ring_version", "Membership version of the ring.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(ring.Version())}
	})
	m.NewGaugeFunc("chash_ring_nodes", "Physical nodes on the ring.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(ring.Len())}
	})
	m.NewGaugeFunc("chash_ring_share_ppm", "Share of the hash space owned by each node, parts per million.", []string{"node"}, func() map[string]float64 {
		out := map[string]float64{}
		for n, v := range ring.SharesPPM() {
			out[JoinLabelValues(n)] = float64(v)
		}
		return out
	})
	rt.handle("GET /route/{key}", "route", rt.route)
	rt.handle("GET /nodes", "nodes_list", rt.listNodes)
	rt.handle("POST /nodes", "nodes_add", rt.addNode)
	rt.handle("DELETE /nodes/{name}", "nodes_remove", rt.removeNode)
	rt.handle("GET /hotkeys", "hotkeys", rt.hotKeys)
	rt.handle("GET /metrics", "metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		rt.dropLookupsOfRemovedNodes()
		rt.metrics.Registry.WritePrometheus(w)
	})
	rt.handle("GET /healthz", "healthz", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("ok\n"))
	})
	rt.handle("/", "other", rt.notFound)
	return rt
}

// dropLookupsOfRemovedNodes keeps chash_route_lookups_total to the nodes on
// the ring. A series that stays at its last value forever pulls down every
// average over nodes, and one is left behind per name ever added. It runs
// before each scrape too, because a lookup that began before a removal can
// be counted just after it.
func (rt *Router) dropLookupsOfRemovedNodes() {
	rt.metrics.Lookups.Retain(func(labels []string) bool { return rt.ring.Has(labels[0]) })
}

// Metrics returns the router's metrics.
func (rt *Router) Metrics() *RouterMetrics { return rt.metrics }

// statusWriter remembers the status code for metrics and logs.
type statusWriter struct {
	http.ResponseWriter
	code int
}

func (s *statusWriter) WriteHeader(code int) {
	if s.code == 0 {
		s.code = code
	}
	s.ResponseWriter.WriteHeader(code)
}

func (s *statusWriter) Write(b []byte) (int, error) {
	if s.code == 0 {
		s.code = http.StatusOK
	}
	return s.ResponseWriter.Write(b)
}

// handle registers h under pattern, wrapped by observe.
func (rt *Router) handle(pattern, name string, h http.HandlerFunc) {
	rt.mux.HandleFunc(pattern, rt.observe(name, h))
}

// observe wraps h with the request id, the ring version header, metrics, the
// log line and a 500 answer if h panics. Everything per request lives in
// locals of this closure, never in shared state. name is one of a fixed set,
// never a path, because it becomes a metric label.
func (rt *Router) observe(name string, h http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		id := r.Header.Get("X-Request-Id")
		if id == "" || len(id) > maxRequestID {
			id = fmt.Sprintf("ch-%08d", rt.nextID.Add(1))
		}
		before := rt.ring.Version()
		if v := r.Header.Get(RingVersionHeader); v != "" {
			if cv, err := strconv.ParseUint(v, 10, 64); err == nil && cv < before {
				rt.metrics.StaleViews.Inc(name)
			}
		}
		w.Header().Set("X-Request-Id", id)
		w.Header().Set(RingVersionHeader, strconv.FormatUint(before, 10))
		sw := &statusWriter{ResponseWriter: w}
		rt.callRecovered(sw, r, id, h)
		if sw.code == 0 {
			sw.code = http.StatusOK
		}
		elapsed := time.Since(start)
		rt.metrics.Requests.Inc(name, strconv.Itoa(sw.code))
		rt.metrics.Duration.Observe(elapsed.Seconds())
		if rt.log != nil {
			rt.log.Info("request", "request_id", id, "method", r.Method, "path", r.URL.Path, "handler", name,
				"status", sw.code, "ring_version", rt.ring.Version(), "duration_ms", float64(elapsed.Microseconds())/1000)
		}
	}
}

// callRecovered runs h and turns a panic into a logged 500, so the client
// gets an answer and the request is still counted.
func (rt *Router) callRecovered(sw *statusWriter, r *http.Request, id string, h http.HandlerFunc) {
	defer func() {
		p := recover()
		if p == nil {
			return
		}
		if rt.log != nil {
			rt.log.Error("panic", "request_id", id, "error", fmt.Sprint(p), "stack", string(debug.Stack()))
		}
		if sw.code == 0 {
			writeError(sw, http.StatusInternalServerError, "internal error")
		}
	}()
	h(sw, r)
}

// ServeHTTP implements http.Handler.
func (rt *Router) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	// ServeMux would redirect /route//x to /route/x, and a client that
	// follows gets the owner of "x" for the key "/x".
	if !canonicalPath(r.URL.EscapedPath()) {
		rt.observe("other", func(w http.ResponseWriter, _ *http.Request) {
			writeError(w, http.StatusBadRequest, "empty or dot path segment: percent-encode the key (/ is %2F)")
		})(w, r)
		return
	}
	rt.mux.ServeHTTP(w, r)
}

// canonicalPath reports whether ServeMux serves path as it is, without a
// redirect: no empty segment except after a trailing slash, no "." or "..".
func canonicalPath(path string) bool {
	rest, ok := strings.CutPrefix(path, "/")
	for ok {
		var seg string
		seg, rest, ok = strings.Cut(rest, "/")
		if seg == "." || seg == ".." || (seg == "" && ok) {
			return false
		}
	}
	return true
}

// notFound answers every request that matches no route: 405 with the
// methods the path does have, else 404.
func (rt *Router) notFound(w http.ResponseWriter, r *http.Request) {
	var allow []string
	for _, m := range []string{http.MethodDelete, http.MethodGet, http.MethodPost} {
		try := &http.Request{Method: m, URL: r.URL, Host: r.Host}
		if _, pattern := rt.mux.Handler(try); pattern != "/" {
			allow = append(allow, m)
		}
	}
	if len(allow) > 0 {
		w.Header().Set("Allow", strings.Join(allow, ", "))
		writeError(w, http.StatusMethodNotAllowed, "method not allowed: use "+strings.Join(allow, " or "))
		return
	}
	writeError(w, http.StatusNotFound, "no such path (a / inside a key is written %2F)")
}

// RouteResponse is the body of GET /route/{key}.
type RouteResponse struct {
	Key      string   `json:"key"`
	Hash     uint32   `json:"hash"`
	Node     string   `json:"node"`
	Replicas []string `json:"replicas"`
}

// NodesResponse is the body of GET /nodes and POST /nodes. Weights, Zones
// and Racks appear only when some node has a weight other than 1, a zone or
// a rack. Together they are all a client needs to build the same ring.
type NodesResponse struct {
	Nodes    []string          `json:"nodes"`
	VNodes   int               `json:"vnodes"`
	SharePPM map[string]int    `json:"share_ppm"`
	Weights  map[string]int    `json:"weights,omitempty"`
	Zones    map[string]string `json:"zones,omitempty"`
	Racks    map[string]string `json:"racks,omitempty"`
}

func (rt *Router) route(w http.ResponseWriter, r *http.Request) {
	key := r.PathValue("key")
	n := 0 // not asked for
	if s := r.URL.Query().Get("replicas"); s != "" {
		v, err := strconv.Atoi(s)
		if err != nil || v < 1 {
			writeError(w, http.StatusBadRequest, "replicas must be a positive integer")
			return
		}
		n = v
	}
	level, ok := ParseLevel(r.URL.Query().Get("spread"))
	if !ok {
		writeError(w, http.StatusBadRequest, "spread must be node, rack or zone")
		return
	}
	// Asking for more copies than the ring can place is a client error, but
	// the default must still work on a cluster that shrank below it.
	place := rt.ring.ReplicasAcross
	if n == 0 {
		n, place = rt.replicas, rt.ring.replicasUpTo
	}
	reps, err := place(key, n, level)
	switch {
	case errors.Is(err, ErrEmptyRing):
		writeError(w, http.StatusServiceUnavailable, err.Error())
		return
	case errors.Is(err, ErrTooFewNodes), errors.Is(err, ErrTooFewDomains):
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	rt.metrics.Lookups.Inc(reps[0])
	rt.hot.Observe(key)
	writeJSON(w, http.StatusOK, RouteResponse{Key: key, Hash: Hash32(key), Node: reps[0], Replicas: reps})
}

// writeNodes answers with the membership, all of it from one snapshot, and
// the version it belongs to.
func (rt *Router) writeNodes(w http.ResponseWriter, status int) {
	specs, shares, version := rt.ring.snapshot()
	out := NodesResponse{Nodes: make([]string, 0, len(specs)), VNodes: rt.ring.VNodes(), SharePPM: shares}
	set := func(m *map[string]string, node, v string) {
		if v == "" {
			return
		}
		if *m == nil {
			*m = map[string]string{}
		}
		(*m)[node] = v
	}
	for _, s := range specs {
		out.Nodes = append(out.Nodes, s.Name)
		if s.Weight > 1 {
			if out.Weights == nil {
				out.Weights = map[string]int{}
			}
			out.Weights[s.Name] = s.Weight
		}
		set(&out.Zones, s.Name, s.Zone)
		set(&out.Racks, s.Name, s.Rack)
	}
	w.Header().Set(RingVersionHeader, strconv.FormatUint(version, 10))
	writeJSON(w, status, out)
}

func (rt *Router) listNodes(w http.ResponseWriter, _ *http.Request) {
	rt.writeNodes(w, http.StatusOK)
}

func (rt *Router) addNode(w http.ResponseWriter, r *http.Request) {
	var body Node
	// Cap the body: a router is infrastructure and must not be the thing
	// that runs out of memory because a client sent a huge request.
	if status := decodeBody(w, r, 4096, &body); status != 0 || body.Name == "" {
		writeBodyError(w, status, `body must be {"name": "<node>"}`)
		return
	}
	switch err := rt.ring.addNodeWithin(body, rt.max); {
	case errors.Is(err, ErrDuplicateNode):
		writeError(w, http.StatusConflict, "node already present: "+body.Name)
		return
	case errors.Is(err, ErrRingFull):
		writeError(w, http.StatusConflict, err.Error())
		return
	case err != nil:
		writeError(w, http.StatusBadRequest, err.Error())
		return
	}
	rt.metrics.Changes.Inc("add")
	rt.writeNodes(w, http.StatusCreated)
}

func (rt *Router) removeNode(w http.ResponseWriter, r *http.Request) {
	if !rt.ring.Remove(r.PathValue("name")) {
		writeError(w, http.StatusNotFound, "no such node: "+r.PathValue("name"))
		return
	}
	rt.dropLookupsOfRemovedNodes()
	rt.metrics.Changes.Inc("remove")
	w.Header().Set(RingVersionHeader, strconv.FormatUint(rt.ring.Version(), 10))
	w.WriteHeader(http.StatusNoContent)
}

// HotKeysResponse is the body of GET /hotkeys.
type HotKeysResponse struct {
	Lookups uint64     `json:"lookups"`
	Top     []KeyCount `json:"top"`
}

func (rt *Router) hotKeys(w http.ResponseWriter, r *http.Request) {
	n := 10
	if s := r.URL.Query().Get("n"); s != "" {
		v, err := strconv.Atoi(s)
		if err != nil || v < 1 {
			writeError(w, http.StatusBadRequest, "n must be a positive integer")
			return
		}
		n = v
	}
	writeJSON(w, http.StatusOK, HotKeysResponse{Lookups: rt.hot.Total(), Top: rt.hot.Top(n)})
}

// decodeBody reads one JSON value of at most limit bytes into v. It returns
// 0, or the status to answer with: 413 for a body over the limit, 400 for
// one that is broken, cut short or followed by something else.
func decodeBody(w http.ResponseWriter, r *http.Request, limit int64, v any) int {
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, limit))
	err := dec.Decode(v)
	if err == nil {
		if _, err = dec.Token(); err == io.EOF {
			return 0
		}
	}
	var tooBig *http.MaxBytesError
	if errors.As(err, &tooBig) {
		return http.StatusRequestEntityTooLarge
	}
	return http.StatusBadRequest
}

// writeBodyError answers a request whose body decodeBody refused, or whose
// content is not what want describes (status 0).
func writeBodyError(w http.ResponseWriter, status int, want string) {
	if status == http.StatusRequestEntityTooLarge {
		writeError(w, status, "body too large")
		return
	}
	writeError(w, http.StatusBadRequest, want)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}
