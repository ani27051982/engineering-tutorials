// The HTTP service of the lesson: a key-value API in front of the
// replicated cluster, running at wall-clock time (Cluster.Pump), so commit
// modes, read routing, lag and failover can be tried with curl.
//
//	PUT  /kv/{key}?mode=async|semisync|quorum      body = value; X-Session-LSN in and out
//	GET  /kv/{key}?consistency=strong|session|any  X-Session-LSN in and out
//	GET  /replicas   every node: role, epoch, flushed and applied LSN, lag in bytes and seconds
//	GET  /metrics    Prometheus text
//	GET  /health
//	POST /admin/crash?node=N, /admin/restart?node=N, /admin/partition?node=N, /admin/heal,
//	     /admin/delay?node=N&apply_delay_ms=500, /admin/promote?node=N
//
// Author: Animesh Kumar Dubey

package repl

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

// ServiceConfig configures NewService. Zero values get the defaults shown.
type ServiceConfig struct {
	Replicas      int           // replicas spread over three zones (3)
	Mode          Mode          // default commit mode (async)
	LeaseTTL      time.Duration // leadership lease (2 s)
	LagThreshold  time.Duration // consistency=any and session skip replicas lagging more (1 s)
	CommitTimeout time.Duration // how long PUT waits for its commit (5 s)
	AckTimeout    time.Duration // semisync fallback / quorum failure (1 s)
	WALRetain     uint64        // bytes of WAL each node keeps for replicas that return (DefaultWALRetain)
	Net           NetConfig     // link latencies (DefaultNet)
	Logger        *slog.Logger  // one JSON line per request (discard)
	Seed          uint64        // network jitter (1)
}

// Service is the HTTP service.
type Service struct {
	cfg    ServiceConfig
	c      *Cluster
	rt     *Router
	logger *slog.Logger
	stop   chan struct{}
	done   sync.WaitGroup
	ids    atomic.Uint64

	reg         *Registry
	httpReqs    *CounterVec
	httpLatency *HistogramVec
	commitLat   *HistogramVec
	reads       *CounterVec
	stale       *CounterVec
}

// CommitBuckets are upper bounds in seconds from 0.25 ms to 10 s.
var CommitBuckets = []float64{0.00025, 0.0005, 0.001, 0.002, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10}

// DefaultWALRetain is how much WAL each node of the service keeps: 4 MB, as
// in worked example 4. Without a limit every PUT would stay in memory for
// ever, on every node.
const DefaultWALRetain = 4 << 20

// maxApplyDelay bounds /admin/delay. Much larger numbers would overflow
// time.Duration and turn into no delay at all.
const maxApplyDelay = time.Hour

// maxValueBytes is the largest value PUT accepts.
const maxValueBytes = 64 << 10

// NewService builds the cluster and starts running it at wall-clock time.
func NewService(cfg ServiceConfig) *Service {
	if cfg.Replicas <= 0 {
		cfg.Replicas = 3
	}
	if cfg.LeaseTTL <= 0 {
		cfg.LeaseTTL = 2 * time.Second
	}
	if cfg.LagThreshold <= 0 {
		cfg.LagThreshold = time.Second
	}
	if cfg.CommitTimeout <= 0 {
		cfg.CommitTimeout = 5 * time.Second
	}
	if cfg.AckTimeout <= 0 {
		cfg.AckTimeout = time.Second
	}
	if cfg.WALRetain == 0 {
		cfg.WALRetain = DefaultWALRetain
	}
	if cfg.Logger == nil {
		cfg.Logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	c := New(Config{Replicas: StandardReplicas(cfg.Replicas), Mode: cfg.Mode, LeaseTTL: cfg.LeaseTTL,
		AckTimeout: cfg.AckTimeout, WALRetainBytes: cfg.WALRetain, Net: cfg.Net, Seed: cfg.Seed, Start: time.Now()})
	s := &Service{cfg: cfg, c: c, rt: &Router{LagThreshold: cfg.LagThreshold}, logger: cfg.Logger,
		stop: make(chan struct{})}
	s.initMetrics()
	s.done.Add(1)
	go func() {
		defer s.done.Done()
		c.Pump(s.stop, RealClock())
	}()
	return s
}

// Cluster returns the cluster behind the service.
func (s *Service) Cluster() *Cluster { return s.c }

// Registry returns the metrics registry.
func (s *Service) Registry() *Registry { return s.reg }

// Close stops the cluster's event loop.
func (s *Service) Close() {
	select {
	case <-s.stop:
	default:
		close(s.stop)
	}
	s.done.Wait()
}

func (s *Service) sync() { s.c.RunUntil(time.Now()) }

func (s *Service) initMetrics() {
	r := NewRegistry()
	s.reg = r
	s.httpReqs = r.NewCounterVec("http_requests_total", "HTTP requests by route and status code.", "route", "code")
	s.httpLatency = r.NewHistogramVec("http_request_duration_seconds", "HTTP request latency.", CommitBuckets, "route")
	s.commitLat = r.NewHistogramVec("repl_commit_duration_seconds", "Time from write to acknowledgement, by commit mode.",
		CommitBuckets, "mode")
	s.reads = r.NewCounterVec("repl_reads_total", "Reads by requested consistency and who served them "+
		"(replica, primary, fallback = primary because no replica qualified, error).", "consistency", "served_by")
	s.stale = r.NewCounterVec("repl_stale_reads_total", "Reads that returned an older version than the primary had "+
		"at that moment.", "consistency")
	stats := func(f func(st Stats) map[string]float64) func() map[string]float64 {
		return func() map[string]float64 { return f(s.c.Stats()) }
	}
	r.NewCounterFunc("repl_commits_total", "Writes by commit mode and outcome (committed, committed_degraded, "+
		"timeout, fenced, rejected, unknown_outcome).", []string{"mode", "result"},
		stats(func(st Stats) map[string]float64 {
			out := map[string]float64{}
			for k, v := range st.Commits {
				mode, result := k, ""
				for i := 0; i < len(k); i++ {
					if k[i] == '/' {
						mode, result = k[:i], k[i+1:]
					}
				}
				out[JoinLabelValues(mode, result)] = float64(v)
			}
			return out
		}))
	one := func(f func(st Stats) float64) func() map[string]float64 {
		return stats(func(st Stats) map[string]float64 { return map[string]float64{"": f(st)} })
	}
	r.NewCounterFunc("repl_failovers_total", "Promotions of a replica to primary.", nil,
		one(func(st Stats) float64 { return float64(st.Failovers) }))
	r.NewCounterFunc("repl_fenced_total", "Writes refused by a primary past its lease (write) and WAL batches "+
		"from an old epoch refused by a replica (batch).", []string{"kind"},
		stats(func(st Stats) map[string]float64 {
			return map[string]float64{"write": float64(st.FencedWrites), "batch": float64(st.FencedBatches)}
		}))
	r.NewCounterFunc("repl_semisync_fallbacks_total", "Times semisync gave up waiting and fell back to async.", nil,
		one(func(st Stats) float64 { return float64(st.SemiSyncFallbacks) }))
	r.NewCounterFunc("repl_rewound_records_total", "WAL records undone on a forked node (acked = acknowledged "+
		"writes lost).", []string{"kind"},
		stats(func(st Stats) map[string]float64 {
			return map[string]float64{"all": float64(st.RewoundRecords), "acked": float64(st.RewoundAcked)}
		}))
	r.NewCounterFunc("repl_catchups_total", "Replicas that caught up by streaming WAL or needed a snapshot.",
		[]string{"method"}, stats(func(st Stats) map[string]float64 {
			return map[string]float64{"wal": float64(st.CatchupsWAL), "snapshot": float64(st.CatchupsSnapshot)}
		}))
	r.NewCounterFunc("repl_wal_shipped_bytes_total", "WAL bytes sent to replicas (all hops).", nil,
		one(func(st Stats) float64 { return float64(st.WALBytesShipped) }))
	r.NewGaugeFunc("repl_semisync_degraded", "1 while semisync runs as async after a fallback.", nil,
		func() map[string]float64 { return map[string]float64{"": b2f(s.c.Degraded())} })
	r.NewGaugeFunc("repl_pending_commits", "Commits waiting for replica acknowledgements.", nil,
		func() map[string]float64 { return map[string]float64{"": float64(s.c.PendingCommits())} })
	r.NewGaugeFunc("repl_epoch", "Current epoch (term) of the cluster.", nil,
		func() map[string]float64 { return map[string]float64{"": float64(s.c.Epoch())} })
	node := func(f func(NodeStatus) float64) func() map[string]float64 {
		return func() map[string]float64 {
			s.sync()
			out := map[string]float64{}
			for _, n := range s.c.Status() {
				out[JoinLabelValues(n.ID)] = f(n)
			}
			return out
		}
	}
	r.NewGaugeFunc("repl_lag_bytes", "Bytes of WAL the node has not applied yet (primary's LSN minus the node's).",
		[]string{"node"}, node(func(n NodeStatus) float64 { return float64(n.LagBytes) }))
	r.NewGaugeFunc("repl_lag_seconds", "Age of the oldest commit the node has not applied yet.",
		[]string{"node"}, node(func(n NodeStatus) float64 { return n.LagSeconds }))
	r.NewGaugeFunc("repl_applied_lsn", "Last LSN applied on the node.",
		[]string{"node"}, node(func(n NodeStatus) float64 { return float64(n.Applied) }))
	r.NewGaugeFunc("repl_wal_retained_bytes", "WAL kept on the node for replicas that may need it.",
		[]string{"node"}, node(func(n NodeStatus) float64 { return float64(n.Flushed - n.WALStart) }))
	r.NewGaugeFunc("repl_accepts_writes", "1 if the node takes writes now: the primary, inside its lease. More than "+
		"one is a split brain.", []string{"node"}, node(func(n NodeStatus) float64 { return b2f(n.Writable) }))
	r.NewGaugeFunc("repl_node_up", "1 if the node is up, by role.", []string{"node", "role"},
		func() map[string]float64 {
			out := map[string]float64{}
			for _, n := range s.c.Status() {
				out[JoinLabelValues(n.ID, n.Role)] = b2f(n.Up)
			}
			return out
		})
}

func b2f(b bool) float64 {
	if b {
		return 1
	}
	return 0
}

// Handler returns the HTTP routes.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("PUT /kv/{key}", s.handlePut)
	mux.HandleFunc("GET /kv/{key}", s.handleGet)
	mux.HandleFunc("GET /replicas", s.handleReplicas)
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, r *http.Request) {
		// Into a buffer first: a scraper that reads slowly must not hold
		// the locks that every request needs to count itself.
		var b bytes.Buffer
		s.reg.WritePrometheus(&b)
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		_, _ = w.Write(b.Bytes())
	})
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) { _, _ = io.WriteString(w, "ok\n") })
	mux.HandleFunc("POST /admin/{action}", s.handleAdmin)
	return s.recovered(mux)
}

// recovered turns a panic in a handler into a logged 500 (net/http alone
// would close the connection without an answer).
func (s *Service) recovered(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			if p := recover(); p != nil {
				s.logger.Error("panic", "method", r.Method, "path", r.URL.Path, "panic", fmt.Sprint(p))
				w.Header().Set("Content-Type", "application/json")
				w.WriteHeader(http.StatusInternalServerError)
				_, _ = io.WriteString(w, `{"error":"internal error"}`+"\n")
			}
		}()
		next.ServeHTTP(w, r)
	})
}

func (s *Service) requestID(r *http.Request) string {
	if id := r.Header.Get("X-Request-Id"); id != "" && len(id) <= 64 {
		return id
	}
	return fmt.Sprintf("rr-%08d", s.ids.Add(1))
}

type logFields struct {
	id, route, method, key string
	status                 int
	attrs                  []any
}

func (s *Service) finish(w http.ResponseWriter, start time.Time, f logFields, body any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("X-Request-Id", f.id)
	w.WriteHeader(f.status)
	_ = json.NewEncoder(w).Encode(body)
	d := time.Since(start)
	s.httpReqs.Inc(f.route, strconv.Itoa(f.status))
	s.httpLatency.With(f.route).Observe(d.Seconds())
	attrs := append([]any{"request_id", f.id, "route", f.route, "method", f.method, "key", f.key, "status", f.status,
		"duration_ms", float64(d.Microseconds()) / 1000}, f.attrs...)
	s.logger.Info("request", attrs...)
}

func sessionLSN(r *http.Request) (uint64, error) {
	h := r.Header.Get("X-Session-LSN")
	if h == "" {
		return 0, nil
	}
	return strconv.ParseUint(h, 10, 64)
}

// PutResult is the answer of PUT /kv/{key}.
type PutResult struct {
	Key       string  `json:"key"`
	LSN       uint64  `json:"lsn"`
	Epoch     uint64  `json:"epoch"`
	Mode      string  `json:"mode"`
	Acks      int     `json:"acks"`
	Degraded  bool    `json:"degraded,omitempty"`
	Node      string  `json:"node"`
	LatencyMs float64 `json:"commit_ms"`
}

func (s *Service) handlePut(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	f := logFields{id: s.requestID(r), route: "/kv/{key}", method: "PUT", key: r.PathValue("key")}
	fail := func(code int, msg string, extra map[string]any) {
		f.status = code
		body := map[string]any{"error": msg}
		for k, v := range extra {
			body[k] = v
		}
		s.finish(w, start, f, body)
	}
	mode := s.cfg.Mode
	if m := r.URL.Query().Get("mode"); m != "" {
		var err error
		if mode, err = ParseMode(m); err != nil {
			fail(http.StatusBadRequest, err.Error(), nil)
			return
		}
	}
	token, err := sessionLSN(r)
	if err != nil {
		fail(http.StatusBadRequest, "bad X-Session-LSN", nil)
		return
	}
	value, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxValueBytes))
	if tooBig := (*http.MaxBytesError)(nil); errors.As(err, &tooBig) {
		fail(http.StatusRequestEntityTooLarge, "value larger than 64 KB", nil)
		return
	} else if err != nil {
		fail(http.StatusBadRequest, "the value was cut off", nil)
		return
	}
	s.sync()
	primary := s.c.Primary()
	cm := s.c.WriteTo(primary, f.key, string(value), mode, nil)
	ctx, cancel := context.WithTimeout(r.Context(), s.cfg.CommitTimeout)
	defer cancel()
	select {
	case <-cm.Wait():
	case <-ctx.Done():
		w.Header().Set("Retry-After", "1")
		fail(http.StatusGatewayTimeout, "commit still waiting for replicas; outcome unknown", map[string]any{"outcome": "unknown"})
		return
	}
	f.attrs = []any{"mode", mode.String(), "node", primary, "lsn", cm.LSN}
	switch {
	case cm.Err == nil:
	case errors.Is(cm.Err, ErrNodeDown), errors.Is(cm.Err, ErrNotPrimary), errors.Is(cm.Err, ErrLeaseExpired):
		w.Header().Set("Retry-After", "1")
		fail(http.StatusServiceUnavailable, cm.Err.Error(), map[string]any{"retry": true, "node": primary})
		return
	default:
		fail(http.StatusGatewayTimeout, cm.Err.Error(), map[string]any{"outcome": "unknown", "node": primary})
		return
	}
	s.commitLat.With(mode.String()).Observe(cm.Latency().Seconds())
	w.Header().Set("X-Session-LSN", strconv.FormatUint(max(token, cm.LSN), 10))
	f.status = http.StatusOK
	s.finish(w, start, f, PutResult{Key: f.key, LSN: cm.LSN, Epoch: cm.Epoch, Mode: mode.String(), Acks: cm.Acks,
		Degraded: cm.Degraded, Node: primary, LatencyMs: float64(cm.Latency().Microseconds()) / 1000})
}

// GetResult is the answer of GET /kv/{key}.
type GetResult struct {
	ReadResult
	Consistency string `json:"consistency"`
	Fallback    bool   `json:"fallback,omitempty"`
	Stale       bool   `json:"stale"` // older than the primary's version at that moment
	SessionLSN  uint64 `json:"session_lsn"`
}

var consistencyPolicy = map[string]Policy{"strong": PolicyPrimary, "session": PolicyLSNFloor, "any": PolicyLagAware}

func (s *Service) handleGet(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	f := logFields{id: s.requestID(r), route: "/kv/{key}", method: "GET", key: r.PathValue("key")}
	cons := r.URL.Query().Get("consistency")
	if cons == "" {
		cons = "any"
		if r.Header.Get("X-Session-LSN") != "" {
			cons = "session"
		}
	}
	p, ok := consistencyPolicy[cons]
	token, err := sessionLSN(r)
	if !ok || err != nil {
		f.status = http.StatusBadRequest
		s.finish(w, start, f, map[string]any{"error": "consistency is strong, session or any; X-Session-LSN is a number"})
		return
	}
	s.sync()
	sess := &Session{Floor: token}
	var res ReadResult
	var d Decision
	stale := false
	s.c.Do(func(*Sched) {
		res, d, err = s.rt.ReadLocked(s.c, p, sess, f.key)
		if err == nil {
			if pv, ok := s.c.ValueLocked(s.c.PrimaryLocked(), f.key); ok && res.Version < pv.LSN {
				stale = true
			}
		}
	})
	if err != nil {
		s.reads.Inc(cons, "error")
		if errors.Is(err, ErrSessionAhead) {
			f.status = http.StatusConflict // waiting does not help: the token must go
		} else {
			f.status = http.StatusServiceUnavailable
			w.Header().Set("Retry-After", "1")
		}
		s.finish(w, start, f, map[string]any{"error": err.Error(), "reason": d.Reason})
		return
	}
	served := "replica"
	if res.Role == "primary" {
		served = "primary"
		if d.Fallback {
			served = "fallback"
		}
	}
	s.reads.Inc(cons, served)
	if stale {
		s.stale.Inc(cons)
	}
	f.attrs = []any{"consistency", cons, "node", res.Node, "version_lsn", res.Version, "fallback", d.Fallback}
	w.Header().Set("X-Session-LSN", strconv.FormatUint(sess.Floor, 10))
	w.Header().Set("X-Served-By", res.Node)
	f.status = http.StatusOK
	if !res.Found {
		f.status = http.StatusNotFound
	}
	s.finish(w, start, f, GetResult{ReadResult: res, Consistency: cons, Fallback: d.Fallback, Stale: stale,
		SessionLSN: sess.Floor})
}

// ReplicasResult is the answer of GET /replicas.
type ReplicasResult struct {
	Primary  string       `json:"primary"`
	Epoch    uint64       `json:"epoch"`
	Mode     string       `json:"default_mode"`
	Degraded bool         `json:"semisync_degraded"`
	Nodes    []NodeStatus `json:"nodes"`
}

func (s *Service) handleReplicas(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	s.sync()
	s.finish(w, start, logFields{id: s.requestID(r), route: "/replicas", method: "GET", status: http.StatusOK},
		ReplicasResult{Primary: s.c.Primary(), Epoch: s.c.Epoch(), Mode: s.cfg.Mode.String(), Degraded: s.c.Degraded(),
			Nodes: s.c.Status()})
}

func (s *Service) handleAdmin(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	action := r.PathValue("action")
	node := r.URL.Query().Get("node")
	f := logFields{id: s.requestID(r), route: "/admin/" + action, method: "POST", key: node, status: http.StatusOK}
	s.sync()
	var err error
	switch action {
	case "crash":
		err = s.c.Crash(node)
	case "restart":
		err = s.c.Restart(node)
	case "partition":
		err = s.c.Partition(node)
	case "heal":
		s.c.Heal()
	case "promote":
		err = s.c.Promote(node)
	case "delay":
		ms, perr := strconv.Atoi(r.URL.Query().Get("apply_delay_ms"))
		if perr != nil || ms < 0 || int64(ms) > maxApplyDelay.Milliseconds() {
			err = errors.New("apply_delay_ms must be a number of milliseconds, 3600000 (an hour) at most")
		} else {
			err = s.c.SetApplyDelay(node, time.Duration(ms)*time.Millisecond)
		}
	default:
		f.route, f.status = "/admin/unknown", http.StatusNotFound
		s.finish(w, start, f, map[string]any{"error": "unknown admin action"})
		return
	}
	if err != nil {
		f.status = http.StatusBadRequest
		if errors.Is(err, ErrLeaseHeld) || errors.Is(err, ErrBehind) {
			f.status = http.StatusConflict
		}
		s.finish(w, start, f, map[string]any{"error": err.Error()})
		return
	}
	s.finish(w, start, f, map[string]any{"ok": true, "action": action, "node": node, "primary": s.c.Primary()})
}
