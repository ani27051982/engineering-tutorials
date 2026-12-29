// The HTTP API. One front door (the router) in front of the document
// servers: every request for a document goes to that document's owner
// (sticky by document id), found through the lease table.
//
// Clients follow a document with a long-poll (GET /docs/{id}/ops?since=N
// &wait_ms=M) or with server-sent events (GET /docs/{id}/events); both
// return the server's ordered stream, the client's own operations included
// (that is how a client learns its operation was acknowledged in order).
// Viewers read GET /docs/{id}/view, which is served by the relay cache and
// never touches the owner.
//
// Users are identified by the X-User header, which stands in for real
// authentication (a signed session token checked at the edge).
//
// Author: Animesh Kumar Dubey
package collab

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"net/http"
	"os"
	"runtime/debug"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

const (
	// MaxWait caps a long-poll and the life of one SSE stream (the client
	// connects again and goes on where it stopped).
	MaxWait = 25 * time.Second
	// MaxBodyTime is how long a request may take to send its body. Without
	// it, a client that sends one byte a minute holds a connection for ever.
	MaxBodyTime = 10 * time.Second
	// MaxNameLen is the longest document, user or client id, in bytes. They
	// become map keys and log entries.
	MaxNameLen = 128
)

// Server serves the API for a cluster.
type Server struct {
	c        *Cluster
	m        *Metrics
	log      *slog.Logger
	crdt     *crdtRelay
	seq      atomic.Int64
	bodyTime time.Duration
	stopping chan struct{}
	stopOnce sync.Once
}

// NewServer creates the API server. The cluster must have been created
// with the same Metrics (or nil metrics, which gets a fresh registry).
func NewServer(c *Cluster, logger *slog.Logger) *Server {
	if c.Metrics == nil {
		c.Metrics = NewMetrics()
	}
	if logger == nil {
		logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	s := &Server{c: c, m: c.Metrics, log: logger, crdt: &crdtRelay{docs: map[string]*crdtLog{}},
		bodyTime: MaxBodyTime, stopping: make(chan struct{})}
	s.m.Reg.NewGaugeFunc("collab_docs_open", "Documents open on each document server.", []string{"node"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, n := range c.Nodes() {
			out[JoinLabelValues(n.ID)] = float64(n.DocsOpen())
		}
		return out
	})
	s.m.Reg.NewGaugeFunc("collab_node_up", "1 if the document server is running.", []string{"node"}, func() map[string]float64 {
		out := map[string]float64{}
		for _, n := range c.Nodes() {
			v := 0.0
			if n.Alive() {
				v = 1
			}
			out[JoinLabelValues(n.ID)] = v
		}
		return out
	})
	return s
}

// Metrics returns the server's metrics.
func (s *Server) Metrics() *Metrics { return s.m }

// Run calls the cluster's Tick every interval until ctx is done (flushes,
// lease renewals, relay publishing, presence batches).
func (s *Server) Run(ctx context.Context, interval time.Duration) {
	t := time.NewTicker(interval)
	defer t.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-t.C:
			s.c.Tick()
		}
	}
}

// Stop makes every waiting long-poll and stream answer with what it has, so
// that http.Server.Shutdown does not have to wait for them.
func (s *Server) Stop() { s.stopOnce.Do(func() { close(s.stopping) }) }

// over reports whether a long-poll or stream should end now.
func (s *Server) over(deadline time.Time) bool {
	select {
	case <-s.stopping:
		return true
	default:
		return !time.Now().Before(deadline)
	}
}

// wait blocks until changed is closed, d has passed or the server stops. It
// returns false if the client has gone away.
func (s *Server) wait(r *http.Request, changed <-chan struct{}, d time.Duration) bool {
	timer := time.NewTimer(d)
	defer timer.Stop()
	select {
	case <-changed:
	case <-timer.C:
	case <-s.stopping:
	case <-r.Context().Done():
		return false
	}
	return true
}

type reqInfo struct {
	id, doc, node, user string
}

type ctxKey struct{}

type statusWriter struct {
	http.ResponseWriter
	code int
}

func (w *statusWriter) WriteHeader(code int) {
	if w.code == 0 {
		w.code = code
	}
	w.ResponseWriter.WriteHeader(code)
}

func (w *statusWriter) Write(b []byte) (int, error) {
	if w.code == 0 {
		w.code = http.StatusOK
	}
	return w.ResponseWriter.Write(b)
}

func (w *statusWriter) Flush() {
	if f, ok := w.ResponseWriter.(http.Flusher); ok {
		f.Flush()
	}
}

// Unwrap lets http.ResponseController reach the connection's deadlines.
func (w *statusWriter) Unwrap() http.ResponseWriter { return w.ResponseWriter }

// Handler returns the API.
func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	h := func(pattern, route string, fn http.HandlerFunc) { mux.Handle(pattern, s.wrap(route, fn)) }
	h("GET /health", "health", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, map[string]any{"status": "ok", "nodes": len(s.c.Nodes())})
	})
	h("GET /metrics", "metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		s.m.Reg.WritePrometheus(w)
	})
	h("PUT /docs/{id}", "create", s.create)
	h("GET /docs/{id}", "read", s.read)
	h("POST /docs/{id}/ops", "submit", s.submit)
	h("GET /docs/{id}/ops", "poll", s.poll)
	h("GET /docs/{id}/events", "events", s.events)
	h("POST /docs/{id}/presence", "presence", s.presence)
	h("GET /docs/{id}/presence", "presence_read", s.presenceRead)
	h("POST /docs/{id}/comments", "comment", s.comment)
	h("GET /docs/{id}/comments", "comments", s.comments)
	h("PUT /docs/{id}/acl", "acl", s.acl)
	h("GET /docs/{id}/history", "history", s.history)
	h("POST /docs/{id}/restore", "restore", s.restore)
	h("GET /docs/{id}/view", "view", s.view)
	h("POST /crdt/{id}/ops", "crdt_push", s.crdtPush)
	h("GET /crdt/{id}/ops", "crdt_pull", s.crdtPull)
	h("GET /admin/placement", "admin", func(w http.ResponseWriter, r *http.Request) {
		writeJSON(w, 200, map[string]any{"docs": s.c.Placements()})
	})
	h("POST /admin/crash", "admin", func(w http.ResponseWriter, r *http.Request) {
		lost, err := s.c.Crash(r.URL.Query().Get("node"))
		if err != nil {
			writeErr(w, 404, err)
			return
		}
		writeJSON(w, 200, map[string]any{"crashed": r.URL.Query().Get("node"), "lost_acked_ops": len(lost)})
	})
	h("POST /admin/restart", "admin", func(w http.ResponseWriter, r *http.Request) {
		if err := s.c.Restart(r.URL.Query().Get("node")); err != nil {
			writeErr(w, 404, err)
			return
		}
		writeJSON(w, 200, map[string]any{"restarted": r.URL.Query().Get("node")})
	})
	h("POST /admin/move", "admin", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		if err := s.c.Move(q.Get("doc"), q.Get("node")); err != nil {
			s.fail(w, r, err)
			return
		}
		writeJSON(w, 200, map[string]any{"doc": q.Get("doc"), "node": q.Get("node")})
	})
	return mux
}

func (s *Server) wrap(route string, fn http.HandlerFunc) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		info := &reqInfo{id: r.Header.Get("X-Request-Id"), user: r.Header.Get("X-User"), doc: r.PathValue("id")}
		if info.id == "" || len(info.id) > 64 {
			info.id = fmt.Sprintf("req-%06d", s.seq.Add(1))
		}
		w.Header().Set("X-Request-Id", info.id)
		sw := &statusWriter{ResponseWriter: w}
		if r.ContentLength != 0 {
			_ = http.NewResponseController(w).SetReadDeadline(start.Add(s.bodyTime))
		}
		if len(info.user) > MaxNameLen || len(info.doc) > MaxNameLen {
			writeErr(sw, 400, fmt.Errorf("a document or user id may have at most %d bytes", MaxNameLen))
		} else {
			s.serve(sw, r.WithContext(context.WithValue(r.Context(), ctxKey{}, info)), fn)
		}
		if sw.code == 0 {
			sw.code = http.StatusOK
		}
		s.m.Requests.Inc(route, strconv.Itoa(sw.code))
		if route == "metrics" || route == "health" {
			return
		}
		s.log.Info("request", "request_id", info.id, "method", r.Method, "route", route, "path", r.URL.Path,
			"doc", info.doc, "user", info.user, "node", info.node, "status", sw.code,
			"duration_ms", math.Round(float64(time.Since(start).Microseconds()))/1000)
	})
}

// serve runs a handler and turns a panic into a logged 500. (net/http would
// close the connection without an answer.)
func (s *Server) serve(sw *statusWriter, r *http.Request, fn http.HandlerFunc) {
	defer func() {
		p := recover()
		if p == nil {
			return
		}
		s.log.Error("panic", "request_id", info(r).id, "path", r.URL.Path, "panic", fmt.Sprint(p), "stack", string(debug.Stack()))
		if sw.code == 0 {
			writeErr(sw, 500, errors.New("internal error"))
		}
	}()
	fn(sw, r)
}

func info(r *http.Request) *reqInfo { return r.Context().Value(ctxKey{}).(*reqInfo) }

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func writeErr(w http.ResponseWriter, code int, err error) {
	writeJSON(w, code, map[string]any{"error": err.Error()})
}

// decode reads a JSON body of at most limit bytes into v. A body that is too
// long, cut short or slow is an error, never a shorter request.
func decode(w http.ResponseWriter, r *http.Request, limit int64, v any) error {
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, limit))
	if err := dec.Decode(v); err != nil {
		return err
	}
	if _, err := dec.Token(); err != io.EOF {
		if err == nil {
			err = errors.New("more than one JSON value in the body")
		}
		return err
	}
	return nil
}

// bodyErr answers a request whose body decode refused.
func bodyErr(w http.ResponseWriter, err error) {
	var big *http.MaxBytesError
	switch {
	case errors.As(err, &big):
		writeErr(w, 413, fmt.Errorf("the body may have at most %d bytes", big.Limit))
	case errors.Is(err, os.ErrDeadlineExceeded):
		writeErr(w, 408, errors.New("the body did not arrive in time"))
	default:
		writeErr(w, 400, err)
	}
}

// fail maps an error to a status code.
func (s *Server) fail(w http.ResponseWriter, r *http.Request, err error) {
	var un *ErrUnavailable
	switch {
	case errors.As(err, &un):
		secs := int(math.Ceil(un.RetryAfter.Seconds()))
		w.Header().Set("Retry-After", strconv.Itoa(max(secs, 1)))
		writeJSON(w, 503, map[string]any{"error": err.Error(), "retry_after_ms": un.RetryAfter.Milliseconds()})
	case errors.Is(err, ErrNotFound), errors.Is(err, ErrNoNode):
		writeErr(w, 404, err)
	case errors.Is(err, ErrForbidden):
		writeErr(w, 403, err)
	case errors.Is(err, ErrTooOld):
		writeErr(w, 410, err)
	case errors.Is(err, ErrFuture), errors.Is(err, ErrExists):
		writeErr(w, 409, err)
	case errors.Is(err, ErrSeqReused):
		writeErr(w, 422, err)
	case errors.Is(err, ErrBadOp):
		writeErr(w, 400, err)
	case errors.Is(err, ErrNotOwner), errors.Is(err, ErrNodeDown), errors.Is(err, ErrFenced),
		errors.Is(err, ErrConflict), errors.Is(err, ErrStoreDown):
		w.Header().Set("Retry-After", "1")
		writeErr(w, 503, err)
	default:
		writeErr(w, 500, err)
	}
}

// owner routes to the document's owner and checks the user's role.
func (s *Server) owner(r *http.Request, a Action) (*Node, error) {
	in := info(r)
	n, err := s.c.Owner(in.doc)
	if err != nil {
		return nil, err
	}
	in.node = n.ID
	if err := n.Authorize(in.doc, in.user, a); err != nil {
		return nil, err
	}
	return n, nil
}

// retryable reports errors after which routing again may succeed at once
// (the owner changed under us).
func retryable(err error) bool {
	return errors.Is(err, ErrNotOwner) || errors.Is(err, ErrNodeDown) || errors.Is(err, ErrFenced) || errors.Is(err, ErrConflict)
}

// onOwner runs fn on the document's owner after checking the user's role. If
// the owner changed between routing and the call, it routes once more: a
// planned move should not show up as an error.
func (s *Server) onOwner(r *http.Request, a Action, fn func(n *Node) error) error {
	var err error
	for attempt := 0; attempt < 2; attempt++ {
		var n *Node
		if n, err = s.owner(r, a); err != nil {
			return err
		}
		if err = fn(n); err == nil || !retryable(err) {
			return err
		}
	}
	return err
}

func (s *Server) create(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	if in.user == "" {
		writeErr(w, 401, errors.New("X-User header required"))
		return
	}
	var body struct {
		Text string `json:"text"`
	}
	if r.ContentLength != 0 {
		if err := decode(w, r, 1<<20, &body); err != nil {
			bodyErr(w, err)
			return
		}
	}
	if err := s.c.Create(in.doc, in.user, body.Text); err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 201, map[string]any{"id": in.doc, "rev": 0, "owner": in.user})
}

func (s *Server) read(w http.ResponseWriter, r *http.Request) {
	var rev int
	var text string
	err := s.onOwner(r, ActRead, func(n *Node) (err error) {
		rev, text, err = n.Read(info(r).doc)
		return err
	})
	if err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"id": info(r).doc, "rev": rev, "text": text, "role": s.c.Store.RoleOf(info(r).doc, info(r).user)})
}

func (s *Server) submit(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	// Strangers are refused before their body is read.
	if _, err := s.owner(r, ActRead); err != nil {
		if errors.Is(err, ErrForbidden) {
			s.m.Ops.Inc("forbidden")
		}
		s.fail(w, r, err)
		return
	}
	var o struct { // an Outgoing whose operation is held to the limits
		Client  string      `json:"client"`
		Seq     int         `json:"seq"`
		BaseRev int         `json:"rev"`
		Op      submittedOp `json:"op"`
	}
	if err := decode(w, r, 4<<20, &o); err != nil {
		bodyErr(w, err)
		return
	}
	if o.Client == "" || len(o.Client) > MaxNameLen || o.Seq <= 0 {
		writeErr(w, 400, fmt.Errorf("client and seq > 0 are required (client at most %d bytes)", MaxNameLen))
		return
	}
	var e Entry
	var dup bool
	err := s.onOwner(r, ActRead, func(n *Node) (err error) {
		// Node.Submit checks edit access itself, on every operation.
		e, dup, err = n.Submit(in.doc, in.user, o.Client, o.Seq, o.BaseRev, Op(o.Op))
		return err
	})
	if err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"rev": e.Rev, "dup": dup, "node": in.node})
}

type wireEntry struct {
	Rev    int    `json:"rev"`
	Client string `json:"client"`
	Seq    int    `json:"seq"`
	User   string `json:"user,omitempty"`
	Op     Op     `json:"op"`
}

func wire(es []Entry) []wireEntry {
	out := make([]wireEntry, len(es))
	for i, e := range es {
		out[i] = wireEntry{Rev: e.Rev, Client: e.Client, Seq: e.Seq, User: e.User, Op: e.Op}
	}
	return out
}

func waitParam(r *http.Request) time.Duration {
	ms, _ := strconv.Atoi(r.URL.Query().Get("wait_ms"))
	return time.Duration(min(max(ms, 0), int(MaxWait/time.Millisecond))) * time.Millisecond
}

// poll is the long-poll: it answers at once if there are entries after
// since, otherwise waits up to wait_ms for the next commit.
func (s *Server) poll(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	since, err := strconv.Atoi(r.URL.Query().Get("since"))
	if err != nil || since < 0 {
		writeErr(w, 400, errors.New("since must be a revision >= 0"))
		return
	}
	deadline := time.Now().Add(waitParam(r))
	moved := 0
	for {
		n, err := s.owner(r, ActRead)
		if err != nil {
			s.fail(w, r, err)
			return
		}
		es, rev, changed, err := n.Since(in.doc, since)
		if err == nil {
			// Check again after reading: an operation committed after the user
			// lost access must not go out with an older check.
			err = n.Authorize(in.doc, in.user, ActRead)
		}
		if err != nil && !retryable(err) {
			s.fail(w, r, err)
			return
		}
		if err == nil && (len(es) > 0 || s.over(deadline)) {
			writeJSON(w, 200, map[string]any{"rev": rev, "ops": wire(es)})
			return
		}
		if err != nil { // the owner changed under us: route again
			if moved++; moved < 3 {
				continue
			}
			if s.over(deadline) {
				s.fail(w, r, err)
				return
			}
			changed = nil // still changing: try again shortly
		}
		if !s.wait(r, changed, min(time.Until(deadline), 250*time.Millisecond)) {
			return
		}
	}
}

// events streams the ordered operations and presence batches as
// server-sent events. Reconnect with Last-Event-ID (or since) to resume.
//
// The role is checked in every round, not only when the stream opens. The
// last event says what to do next: "reconnect" (the document moved: connect
// again), "reload" (the history from this revision on is gone: connecting
// again would fail for ever) or "forbidden" (access was removed).
func (s *Server) events(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	since, err := strconv.Atoi(r.URL.Query().Get("since"))
	if v := r.Header.Get("Last-Event-ID"); v != "" {
		since, err = strconv.Atoi(v)
	}
	if err != nil || since < 0 {
		writeErr(w, 400, errors.New("since must be a revision >= 0"))
		return
	}
	end := time.Now().Add(MaxWait)
	if maxMs, _ := strconv.Atoi(r.URL.Query().Get("max_ms")); maxMs > 0 && maxMs < int(MaxWait/time.Millisecond) {
		end = time.Now().Add(time.Duration(maxMs) * time.Millisecond)
	}
	n, err := s.owner(r, ActRead)
	if err == nil {
		// While an error status is still possible: a revision that is too old
		// or too new gets the same 410 or 409 as a long-poll.
		_, _, _, err = n.Since(in.doc, since)
	}
	if err != nil {
		s.fail(w, r, err)
		return
	}
	w.Header().Set("Content-Type", "text/event-stream")
	w.Header().Set("Cache-Control", "no-cache")
	w.WriteHeader(200)
	flush := func() {
		if f, ok := w.(http.Flusher); ok {
			f.Flush()
		}
	}
	seen := 0 // presence: the first round sends everybody's current cursor
	for first := true; first || !s.over(end); first = false {
		es, _, changed, err := n.Since(in.doc, since)
		cursors, seq := n.PresenceSince(in.doc, seen)
		if err == nil {
			// After reading, so that nothing written after the user lost access
			// goes out with an older check.
			err = n.Authorize(in.doc, in.user, ActRead)
		}
		if err != nil {
			event := "reconnect"
			switch {
			case errors.Is(err, ErrForbidden):
				event = "forbidden"
			case errors.Is(err, ErrTooOld), errors.Is(err, ErrFuture):
				event = "reload"
			}
			data, _ := json.Marshal(map[string]string{"error": err.Error()})
			fmt.Fprintf(w, "event: %s\ndata: %s\n\n", event, data)
			flush()
			return
		}
		for _, e := range wire(es) {
			data, _ := json.Marshal(e)
			fmt.Fprintf(w, "event: op\nid: %d\ndata: %s\n\n", e.Rev, data)
			since = e.Rev
		}
		if len(cursors) > 0 {
			data, _ := json.Marshal(cursors)
			fmt.Fprintf(w, "event: presence\ndata: %s\n\n", data)
		}
		seen = seq
		flush()
		if !s.wait(r, changed, min(time.Until(end), time.Second)) {
			return
		}
	}
}

func (s *Server) presence(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	var body struct {
		Client string `json:"client"`
		Rev    int    `json:"rev"`
		Pos    int    `json:"pos"`
	}
	if err := decode(w, r, 1<<16, &body); err != nil {
		bodyErr(w, err)
		return
	}
	if body.Client == "" || len(body.Client) > MaxNameLen {
		writeErr(w, 400, fmt.Errorf("want {client, rev, pos}, client at most %d bytes", MaxNameLen))
		return
	}
	var sent bool
	var c Cursor
	err := s.onOwner(r, ActRead, func(n *Node) (err error) {
		sent, c, err = n.UpdateCursor(in.doc, in.user, body.Client, body.Rev, body.Pos)
		return err
	})
	if err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"broadcast": sent, "pos": c.Pos})
}

func (s *Server) presenceRead(w http.ResponseWriter, r *http.Request) {
	var cs []Cursor
	var seq int
	err := s.onOwner(r, ActRead, func(n *Node) (err error) {
		cs, seq, err = n.Cursors(info(r).doc)
		return err
	})
	if err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"cursors": cs, "seq": seq})
}

func (s *Server) comment(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	var body struct {
		Rev  int    `json:"rev"`
		Pos  int    `json:"pos"`
		Text string `json:"text"`
	}
	if err := decode(w, r, 1<<16, &body); err != nil {
		bodyErr(w, err)
		return
	}
	if body.Text == "" {
		writeErr(w, 400, errors.New("want {rev, pos, text}"))
		return
	}
	var c Comment
	err := s.onOwner(r, ActRead, func(n *Node) (err error) {
		c, err = n.AddComment(in.doc, in.user, body.Rev, body.Pos, body.Text)
		return err
	})
	if err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 201, c)
}

func (s *Server) comments(w http.ResponseWriter, r *http.Request) {
	var cs []Comment
	err := s.onOwner(r, ActRead, func(n *Node) (err error) {
		cs, err = n.Comments(info(r).doc)
		return err
	})
	if err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"comments": append([]Comment{}, cs...)}) // [] when there are none, not null
}

func (s *Server) acl(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	var body struct {
		User string `json:"user"`
		Role string `json:"role"`
	}
	if err := decode(w, r, 1<<16, &body); err != nil {
		bodyErr(w, err)
		return
	}
	if body.User == "" || len(body.User) > MaxNameLen {
		writeErr(w, 400, fmt.Errorf("want {user, role}, user at most %d bytes", MaxNameLen))
		return
	}
	role, err := ParseRole(body.Role)
	if err != nil {
		writeErr(w, 400, err)
		return
	}
	if _, err := s.owner(r, ActShare); err != nil {
		s.fail(w, r, err)
		return
	}
	if err := s.c.Store.SetRole(in.doc, body.User, role); err != nil {
		s.fail(w, r, err)
		return
	}
	s.c.InvalidateRoles(in.doc)
	writeJSON(w, 200, map[string]any{"user": body.User, "role": role})
}

func (s *Server) history(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	if _, err := s.owner(r, ActRead); err != nil {
		s.fail(w, r, err)
		return
	}
	type version struct {
		Rev   int    `json:"rev"`
		Chars int    `json:"chars"`
		At    string `json:"at"`
	}
	var vs []version
	for _, sn := range s.c.Store.Snapshots(in.doc) {
		vs = append(vs, version{Rev: sn.Rev, Chars: len([]rune(sn.Text)), At: sn.At.UTC().Format(time.RFC3339)})
	}
	kept, trimmed := s.c.Store.LogStats(in.doc)
	writeJSON(w, 200, map[string]any{"snapshots": vs, "log_entries_kept": kept, "log_starts_after": trimmed,
		"restorable": "any snapshot revision, or any revision from restorable_from on", "restorable_from": s.c.Store.RestorableFrom(in.doc)})
}

func (s *Server) restore(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	rev, err := strconv.Atoi(r.URL.Query().Get("rev"))
	if err != nil {
		writeErr(w, 400, errors.New("rev required"))
		return
	}
	var e Entry
	err = s.onOwner(r, ActEdit, func(n *Node) (err error) {
		e, err = n.Restore(in.doc, in.user, rev)
		return err
	})
	if err != nil {
		s.fail(w, r, err)
		return
	}
	writeJSON(w, 200, map[string]any{"rev": e.Rev, "restored_from": rev})
}

// view serves viewers from the relay cache: no owner involved, possibly a
// tick behind, still answering while the owner fails over. The role is
// checked against the ACL store (a viewer token would be checked at the
// relay edge in production).
func (s *Server) view(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	since, _ := strconv.Atoi(r.URL.Query().Get("since"))
	deadline := time.Now().Add(waitParam(r))
	for {
		if !s.c.Store.Exists(in.doc) {
			s.fail(w, r, ErrNotFound)
			return
		}
		v, changed := s.c.Relay.Get(in.doc)
		// In every round, after reading: access may have ended while waiting.
		if err := Check(s.c.Store.RoleOf(in.doc, in.user), ActRead); err != nil {
			s.fail(w, r, err)
			return
		}
		if v.Rev > since || s.over(deadline) {
			writeJSON(w, 200, map[string]any{"rev": v.Rev, "text": v.Text})
			return
		}
		if !s.wait(r, changed, time.Until(deadline)) {
			return
		}
	}
}

// crdtRelay is the CRDT path: a dumb relay that appends whatever replicas
// send and hands it to everyone else. It never orders, transforms or
// checks operations (that is the point of a CRDT), so it could be any pub
// /sub or even peer-to-peer. It keeps every operation in memory for as long
// as the process runs: no snapshot, no compaction, no limit.
type crdtRelay struct {
	mu   sync.Mutex
	docs map[string]*crdtLog
}

type crdtLog struct {
	ops     []json.RawMessage
	changed chan struct{}
}

func (c *crdtRelay) get(doc string) *crdtLog {
	l, ok := c.docs[doc]
	if !ok {
		l = &crdtLog{changed: make(chan struct{})}
		c.docs[doc] = l
	}
	return l
}

func (s *Server) crdtPush(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	if err := Check(s.c.Store.RoleOf(in.doc, in.user), ActEdit); err != nil {
		s.fail(w, r, err)
		return
	}
	var body struct {
		Ops []json.RawMessage `json:"ops"`
	}
	if err := decode(w, r, 4<<20, &body); err != nil {
		bodyErr(w, err)
		return
	}
	s.crdt.mu.Lock()
	l := s.crdt.get(in.doc)
	l.ops = append(l.ops, body.Ops...)
	next := len(l.ops)
	close(l.changed)
	l.changed = make(chan struct{})
	s.crdt.mu.Unlock()
	s.m.CRDTOps.Add(float64(len(body.Ops)), "relayed")
	writeJSON(w, 200, map[string]any{"next": next})
}

func (s *Server) crdtPull(w http.ResponseWriter, r *http.Request) {
	in := info(r)
	since, _ := strconv.Atoi(r.URL.Query().Get("since"))
	deadline := time.Now().Add(waitParam(r))
	if err := Check(s.c.Store.RoleOf(in.doc, in.user), ActRead); err != nil {
		s.fail(w, r, err)
		return
	}
	for {
		s.crdt.mu.Lock()
		l := s.crdt.get(in.doc)
		ops := []json.RawMessage{} // [] when there is nothing, not null
		if since < len(l.ops) {
			ops = append(ops, l.ops[max(since, 0):]...)
		}
		next, changed := len(l.ops), l.changed
		s.crdt.mu.Unlock()
		// In every round, after reading: access may have ended while waiting.
		if err := Check(s.c.Store.RoleOf(in.doc, in.user), ActRead); err != nil {
			s.fail(w, r, err)
			return
		}
		if len(ops) > 0 || s.over(deadline) {
			writeJSON(w, 200, map[string]any{"next": next, "ops": ops})
			return
		}
		if !s.wait(r, changed, time.Until(deadline)) {
			return
		}
	}
}
