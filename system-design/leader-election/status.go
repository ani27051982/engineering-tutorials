// HTTP handlers: a node's view of the election as JSON, a health check,
// Prometheus metrics, and a key-value API that writes through Raft.
//
// Author: Animesh Kumar Dubey

package election

import (
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strconv"
	"sync/atomic"
	"time"
)

// StatusHandler serves one node's view of the election as JSON:
//
//	GET /status   -> the value returned by status (NodeStatus or LeaseStatus)
//	GET /healthz  -> 200 ok
//
// Each node of a real cluster exposes an endpoint like this (etcd's
// /health and endpoint status, Consul's /v1/status/leader) so operators
// and load balancers can find the leader. Every node answers with its own
// belief, which during a partition may disagree with the others': a
// client that must reach the true leader should prefer the highest term.
func StatusHandler(status func() any) http.Handler { return statusMux(status) }

func statusMux(status func() any) *http.ServeMux {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /status", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		// No caching: a leader can change between two requests.
		w.Header().Set("Cache-Control", "no-store")
		_ = json.NewEncoder(w).Encode(status())
	})
	mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("ok\n"))
	})
	return mux
}

// RaftStatusHandler serves node id of cluster c: GET /status, GET /healthz
// and GET /metrics (Prometheus text: term, role, commit index, elections,
// append round trip and commit latency).
func RaftStatusHandler(c *Cluster, id int) http.Handler {
	mux := statusMux(func() any { return c.Status(id) })
	reg := NewRaftMetrics(c, id)
	mux.Handle("GET /metrics", metricsHandler(reg))
	return mux
}

func metricsHandler(reg *Registry) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		reg.WritePrometheus(w)
	})
}

// LeaseStatusHandler serves lease node n.
func LeaseStatusHandler(n *LeaseNode) http.Handler {
	return StatusHandler(func() any { return n.Status() })
}

// NodeServerOptions configure NewNodeServer.
type NodeServerOptions struct {
	// Timeout bounds how long a request waits for a commit or a read
	// round (default 2 s).
	Timeout time.Duration
	// Logger receives one JSON line per request (nil: no logging).
	Logger *slog.Logger
}

// NewNodeServer serves node id of c with everything RaftStatusHandler
// serves plus a key-value API that goes through the Raft log:
//
//	PUT    /kv/{key}   body = value   -> 200 {"index","term","duplicate"}
//	DELETE /kv/{key}                  -> 200 {"index","term","duplicate"}
//	GET    /kv/{key}?consistency=linearizable|lease|leader-local|follower
//	                                  -> 200 {"value",...} or 404
//
// A write or leader read on a follower answers 421 with the leader's ID
// in X-Raft-Leader. Headers X-Client-Id and X-Seq make a write idempotent
// across retries. Every response carries X-Request-Id (the client's, or a
// generated one), which is also in the log line. Someone must be ticking
// the cluster (a real-time loop) for writes and linearizable reads to
// finish.
func NewNodeServer(c *Cluster, id int, opts NodeServerOptions) http.Handler {
	if opts.Timeout <= 0 {
		opts.Timeout = 2 * time.Second
	}
	if opts.Logger == nil {
		opts.Logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	mux := statusMux(func() any { return c.Status(id) })
	reg := NewRaftMetrics(c, id)
	requests := reg.NewCounterVec("raft_kv_requests_total", "Key-value API requests by operation and status code.", "op", "code")
	duration := reg.NewHistogram("raft_kv_request_duration_seconds", "Key-value API latency, waiting for commit included.", nil)
	mux.Handle("GET /metrics", metricsHandler(reg))
	s := &nodeServer{c: c, id: id, opts: opts, requests: requests, duration: duration}
	mux.HandleFunc("PUT /kv/{key}", s.write("put"))
	mux.HandleFunc("DELETE /kv/{key}", s.write("delete"))
	mux.HandleFunc("GET /kv/{key}", s.read)
	return mux
}

type nodeServer struct {
	c        *Cluster
	id       int
	opts     NodeServerOptions
	seq      atomic.Uint64
	requests *CounterVec
	duration *Histogram
}

// reply writes a JSON response and records the request's metrics and log
// line. fields are extra log attributes.
func (s *nodeServer) reply(w http.ResponseWriter, r *http.Request, start time.Time, op string, code int, body any, fields ...any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(body)
	elapsed := time.Since(start)
	s.requests.Inc(op, strconv.Itoa(code))
	s.duration.Observe(elapsed.Seconds())
	attrs := append([]any{"request_id", w.Header().Get("X-Request-Id"), "node", s.id, "op", op,
		"key", r.PathValue("key"), "status", code, "duration_ms", float64(elapsed.Microseconds()) / 1000}, fields...)
	s.opts.Logger.Info("kv", attrs...)
}

func (s *nodeServer) requestID(w http.ResponseWriter, r *http.Request) {
	rid := r.Header.Get("X-Request-Id")
	if rid == "" {
		rid = fmt.Sprintf("n%d-%08d", s.id, s.seq.Add(1))
	}
	w.Header().Set("X-Request-Id", rid)
}

// refuse maps a Propose or Read error to a status code.
func (s *nodeServer) refuse(w http.ResponseWriter, r *http.Request, start time.Time, op string, err error) {
	if leader, ok := IsNotLeader(err); ok {
		w.Header().Set("X-Raft-Leader", strconv.Itoa(leader))
		s.reply(w, r, start, op, http.StatusMisdirectedRequest, map[string]any{"error": err.Error(), "leader": leader})
		return
	}
	s.reply(w, r, start, op, http.StatusServiceUnavailable, map[string]any{"error": err.Error()})
}

func (s *nodeServer) write(kind string) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		s.requestID(w, r)
		body, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
		if err != nil {
			s.reply(w, r, start, kind, http.StatusBadRequest, map[string]any{"error": err.Error()})
			return
		}
		cmd := Command{Kind: kind, Key: r.PathValue("key"), Value: string(body), Client: r.Header.Get("X-Client-Id")}
		if seq := r.Header.Get("X-Seq"); seq != "" {
			if cmd.Seq, err = strconv.ParseUint(seq, 10, 64); err != nil || cmd.Client == "" {
				s.reply(w, r, start, kind, http.StatusBadRequest, map[string]any{"error": "X-Seq needs a number and X-Client-Id"})
				return
			}
		}
		p, err := s.c.Propose(s.id, cmd)
		if err != nil {
			s.refuse(w, r, start, kind, err)
			return
		}
		if !s.c.WaitUntil(s.opts.Timeout, func() bool { d, _ := p.Result(); return d }) {
			s.reply(w, r, start, kind, http.StatusGatewayTimeout, map[string]any{"error": "not committed in time", "index": p.Index},
				"index", p.Index, "term", p.Term)
			return
		}
		if _, err := p.Result(); err != nil {
			s.reply(w, r, start, kind, http.StatusServiceUnavailable, map[string]any{"error": err.Error(), "index": p.Index},
				"index", p.Index, "term", p.Term)
			return
		}
		s.reply(w, r, start, kind, http.StatusOK, map[string]any{"index": p.Index, "term": p.Term, "duplicate": p.Duplicate()},
			"index", p.Index, "term", p.Term)
	}
}

func (s *nodeServer) read(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	s.requestID(w, r)
	mode := ReadMode(r.URL.Query().Get("consistency"))
	if mode == "" {
		mode = ReadLinearizable
	}
	op := "get_" + string(mode)
	rd, err := s.c.Read(s.id, r.PathValue("key"), mode)
	if err != nil {
		s.refuse(w, r, start, op, err)
		return
	}
	if !s.c.WaitUntil(s.opts.Timeout, func() bool { _, d := rd.Result(); return d }) {
		s.reply(w, r, start, op, http.StatusGatewayTimeout, map[string]any{"error": "read not confirmed in time"})
		return
	}
	res, _ := rd.Result()
	if err := res.Error(); err != nil {
		s.refuse(w, r, start, op, err)
		return
	}
	code := http.StatusOK
	if !res.Found {
		code = http.StatusNotFound
	}
	s.reply(w, r, start, op, code, res, "applied_index", res.AppliedIndex)
}

// StartTicker ticks c every d in a goroutine (a real-time cluster for the
// demo and HTTP tests) and sets the tick duration /metrics uses. Call the
// returned function to stop it.
func (c *Cluster) StartTicker(d time.Duration) (stop func()) {
	c.SetTickDuration(d)
	done := make(chan struct{})
	finished := make(chan struct{})
	go func() {
		defer close(finished)
		t := time.NewTicker(d)
		defer t.Stop()
		for {
			select {
			case <-done:
				return
			case <-t.C:
				c.Tick()
			}
		}
	}()
	return func() {
		close(done)
		<-finished
	}
}
