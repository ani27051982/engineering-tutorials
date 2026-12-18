// One backend instance: it keeps sessions (shopping carts) in memory, a
// warm LRU cache of user data, and the long-lived connections clients open
// to it. It follows the session rules in session.go over HTTP: it pulls a
// moved session from its previous owner, copies every write to the
// secondary the proxy names, and, for a request the proxy spilled to it,
// reads and writes the state at its owner instead of forking it.
//
// Routes (the proxy adds the X-Sticky-* headers):
//
//	GET  /session                    the cart
//	POST /session/items?item=book    add an item
//	GET  /stream?user=alice          upgrade to a long-lived line protocol (Upgrade: sticky-echo)
//	POST /push/{user}                write a line to that user's open connections here
//	GET  /internal/sessions/{sid}    hand a session over (?take=1) for a migration
//	PUT  /internal/sessions/{sid}    store a replica (ignored if not newer)
//	POST /internal/op                run a session operation for a spilled request
//	POST /internal/close-connections close every long-lived connection (end of a drain)
//	GET  /health, GET /metrics
//
// Author: Animesh Kumar Dubey

package sticky

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Headers the proxy sends to a backend.
const (
	HeaderRequestID   = "X-Request-Id"
	HeaderSessionID   = "X-Session-Id"
	HeaderOwner       = "X-Sticky-Owner"
	HeaderSecondary   = "X-Sticky-Secondary"
	HeaderFrom        = "X-Sticky-From"
	HeaderFromReplica = "X-Sticky-From-Replica"
	HeaderExisting    = "X-Sticky-Existing"
	HeaderMigrate     = "X-Sticky-Migrate"
	HeaderReason      = "X-Sticky-Reason"
	HeaderBackend     = "X-Backend"
)

// UpgradeProtocol is the protocol name of the long-lived connections.
const UpgradeProtocol = "sticky-echo"

// BackendConfig configures NewBackend.
type BackendConfig struct {
	ID          string
	Peers       func(id string) string // base URL of another backend ("" if unknown)
	Replication Replication
	AsyncDelay  time.Duration // how far async replication lags (default 50 ms)
	CacheSize   int           // users in the LRU (default 1,000)
	MissDelay   time.Duration // simulated database read on a cache miss (default 0)
	Clock       Clock
	Logger      *slog.Logger
	Client      *http.Client
}

// BackendMetrics are the metrics a backend records.
type BackendMetrics struct {
	Registry    *Registry
	Lookups     *CounterVec // sticky_backend_session_lookups_total{source}
	Cache       *CounterVec // sticky_backend_cache_total{result}
	Replication *CounterVec // sticky_backend_replication_total{mode,outcome}
	Requests    *CounterVec // sticky_backend_requests_total{route,code}
	Duration    *Histogram  // sticky_backend_request_duration_seconds
}

// Backend is one instance. Build it with NewBackend.
type Backend struct {
	cfg     BackendConfig
	clock   Clock
	store   *Store
	cache   *LRU
	logger  *slog.Logger
	client  *http.Client
	metrics *BackendMetrics
	locks   [64]sync.Mutex // one writer per session (striped by session id)

	ctx    context.Context
	cancel context.CancelFunc
	async  sync.WaitGroup

	connMu sync.Mutex
	conns  map[string]*liveConn
	connN  atomic.Int64
}

type liveConn struct {
	id, user string
	mu       sync.Mutex // serialises writes from the echo loop and pushes
	conn     net.Conn
	w        *bufio.Writer
}

func (c *liveConn) writeLine(s string) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if _, err := c.w.WriteString(s + "\n"); err != nil {
		return err
	}
	return c.w.Flush()
}

// NewBackend builds a backend.
func NewBackend(cfg BackendConfig) *Backend {
	if cfg.AsyncDelay <= 0 {
		cfg.AsyncDelay = 50 * time.Millisecond
	}
	if cfg.CacheSize <= 0 {
		cfg.CacheSize = 1000
	}
	if cfg.Replication == "" {
		cfg.Replication = ReplicateSync
	}
	logger := cfg.Logger
	if logger == nil {
		logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	client := cfg.Client
	if client == nil {
		client = &http.Client{Timeout: 2 * time.Second, Transport: &http.Transport{MaxIdleConnsPerHost: 64}}
	}
	reg := NewRegistry()
	m := &BackendMetrics{
		Registry:    reg,
		Lookups:     reg.NewCounterVec("sticky_backend_session_lookups_total", "Where the session of a request was found: local, pulled, replica, new, lost.", "source"),
		Cache:       reg.NewCounterVec("sticky_backend_cache_total", "User-data cache lookups by result.", "result"),
		Replication: reg.NewCounterVec("sticky_backend_replication_total", "Replica copies sent to the secondary by mode and outcome.", "mode", "outcome"),
		Requests:    reg.NewCounterVec("sticky_backend_requests_total", "Requests by route and status code.", "route", "code"),
		Duration:    reg.NewHistogram("sticky_backend_request_duration_seconds", "Time spent in this backend.", nil),
	}
	ctx, cancel := context.WithCancel(context.Background())
	b := &Backend{cfg: cfg, clock: clockOrReal(cfg.Clock), store: NewStore(), cache: NewLRU(cfg.CacheSize), logger: logger,
		client: client, metrics: m, ctx: ctx, cancel: cancel, conns: map[string]*liveConn{}}
	reg.NewGaugeFunc("sticky_backend_sessions", "Sessions held, owned or as a replica.", []string{"kind"}, func() map[string]float64 {
		o, r := b.store.Counts()
		return map[string]float64{"owned": float64(o), "replica": float64(r)}
	})
	reg.NewGaugeFunc("sticky_backend_connections", "Open long-lived connections.", nil, func() map[string]float64 {
		b.connMu.Lock()
		defer b.connMu.Unlock()
		return map[string]float64{"": float64(len(b.conns))}
	})
	return b
}

// ID returns the backend's id.
func (b *Backend) ID() string { return b.cfg.ID }

// Store returns the session store (for tests and the demo).
func (b *Backend) Store() *Store { return b.store }

// Metrics returns the backend's metrics.
func (b *Backend) Metrics() *BackendMetrics { return b.metrics }

// Close stops async replication and closes every long-lived connection.
func (b *Backend) Close() {
	b.cancel()
	b.closeConns("")
	b.async.Wait()
}

// SessionView is the JSON a backend answers with.
type SessionView struct {
	Backend string   `json:"backend"` // served the request
	Owner   string   `json:"owner"`   // holds the state
	Source  Source   `json:"source"`
	Version uint64   `json:"version"`
	Items   []string `json:"items"`
	Cache   string   `json:"cache"`
}

// opRequest is a session operation, run locally or at the owner.
type opRequest struct {
	Lookup    Lookup `json:"lookup"`
	Secondary string `json:"secondary"`
	Item      string `json:"item,omitempty"` // empty: read
}

type opResult struct {
	Session Session `json:"session"`
	Source  Source  `json:"source"`
}

// Handler returns the backend's HTTP handler.
func (b *Backend) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /session", func(w http.ResponseWriter, r *http.Request) { b.session(w, r, "") })
	mux.HandleFunc("POST /session/items", func(w http.ResponseWriter, r *http.Request) {
		item := r.URL.Query().Get("item")
		if item == "" || len(item) > 64 {
			http.Error(w, "item must be 1 to 64 characters", http.StatusBadRequest)
			return
		}
		b.session(w, r, item)
	})
	mux.HandleFunc("GET /stream", b.stream)
	mux.HandleFunc("POST /push/{user}", b.push)
	mux.HandleFunc("GET /internal/sessions/{sid}", func(w http.ResponseWriter, r *http.Request) {
		sid := r.PathValue("sid")
		var s Session
		var ok bool
		if r.URL.Query().Get("take") == "1" {
			s, ok = b.store.Take(sid)
		} else {
			s, ok = b.store.Get(sid)
		}
		if !ok {
			http.NotFound(w, r)
			return
		}
		writeJSON(w, http.StatusOK, s)
	})
	mux.HandleFunc("PUT /internal/sessions/{sid}", func(w http.ResponseWriter, r *http.Request) {
		var s Session
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&s); err != nil || s.ID != r.PathValue("sid") {
			http.Error(w, "bad replica", http.StatusBadRequest)
			return
		}
		applied := b.store.ApplyReplica(s)
		writeJSON(w, http.StatusOK, map[string]bool{"applied": applied})
	})
	mux.HandleFunc("POST /internal/op", func(w http.ResponseWriter, r *http.Request) {
		var op opRequest
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&op); err != nil || op.Lookup.ID == "" {
			http.Error(w, "bad op", http.StatusBadRequest)
			return
		}
		s, src := b.run(op, r.Header.Get(HeaderRequestID))
		writeJSON(w, http.StatusOK, opResult{Session: s, Source: src})
	})
	mux.HandleFunc("POST /internal/close-connections", func(w http.ResponseWriter, r *http.Request) {
		n := b.closeConns("bye: draining")
		writeJSON(w, http.StatusOK, map[string]int{"closed": n})
	})
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, "ok\n") })
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		b.metrics.Registry.WritePrometheus(w)
	})
	return mux
}

// lookupFrom reads the session lookup the proxy encoded in headers.
func lookupFrom(r *http.Request) (Lookup, string, string, error) {
	sid := r.Header.Get(HeaderSessionID)
	if sid == "" {
		if c, err := r.Cookie("sid"); err == nil {
			sid = c.Value
		}
	}
	if sid == "" {
		return Lookup{}, "", "", errors.New("no session id")
	}
	l := Lookup{ID: sid, Existing: r.Header.Get(HeaderExisting) == "1", From: r.Header.Get(HeaderFrom),
		FromReplica: r.Header.Get(HeaderFromReplica), Migrate: r.Header.Get(HeaderMigrate) == "1"}
	return l, r.Header.Get(HeaderOwner), r.Header.Get(HeaderSecondary), nil
}

func (b *Backend) session(w http.ResponseWriter, r *http.Request, item string) {
	start := time.Now()
	route := "/session"
	if item != "" {
		route = "/session/items"
	}
	code := http.StatusOK
	defer func() {
		b.metrics.Requests.Inc(route, strconv.Itoa(code))
		b.metrics.Duration.Observe(time.Since(start).Seconds())
	}()
	rid := r.Header.Get(HeaderRequestID)
	l, owner, secondary, err := lookupFrom(r)
	if err != nil {
		code = http.StatusBadRequest
		http.Error(w, err.Error(), code)
		return
	}
	if owner == "" {
		owner = b.cfg.ID
	}
	op := opRequest{Lookup: l, Secondary: secondary, Item: item}
	var s Session
	var src Source
	if owner == b.cfg.ID {
		s, src = b.run(op, rid)
	} else {
		// A bounded-load spill: the state stays at its owner.
		s, src, err = b.remoteOp(r.Context(), owner, op, rid)
		if err != nil {
			code = http.StatusBadGateway
			http.Error(w, "owner "+owner+" unreachable: "+err.Error(), code)
			return
		}
	}
	cache := "miss"
	if b.cache.Touch(l.ID) {
		cache = "hit"
	} else if b.cfg.MissDelay > 0 {
		time.Sleep(b.cfg.MissDelay)
	}
	b.metrics.Cache.Inc(cache)
	b.logger.Info("session", "request_id", rid, "backend", b.cfg.ID, "owner", owner, "session", ShortHash(l.ID),
		"source", string(src), "version", s.Version, "cache", cache, "write", item != "")
	writeJSON(w, code, SessionView{Backend: b.cfg.ID, Owner: owner, Source: src, Version: s.Version, Items: s.Items, Cache: cache})
}

// run resolves the session here (this backend owns it), applies a write and
// replicates it. One writer per session at a time.
func (b *Backend) run(op opRequest, rid string) (Session, Source) {
	mu := &b.locks[Hash64(op.Lookup.ID)%uint64(len(b.locks))]
	mu.Lock()
	defer mu.Unlock()
	s, src := Resolve(b.store, op.Lookup, b.pull)
	b.metrics.Lookups.Inc(string(src))
	if op.Item != "" {
		s.Add(op.Item, b.clock.Now())
		b.store.Put(s)
	}
	if NeedsReplica(op.Item != "", src) && op.Secondary != "" && op.Secondary != b.cfg.ID {
		b.replicate(s, op.Secondary, rid)
	}
	return s, src
}

func (b *Backend) peer(id string) (string, error) {
	if b.cfg.Peers == nil {
		return "", fmt.Errorf("no peer directory")
	}
	u := b.cfg.Peers(id)
	if u == "" {
		return "", fmt.Errorf("unknown peer %q", id)
	}
	return u, nil
}

// pull asks another backend to hand a session over.
func (b *Backend) pull(node, sid string) (Session, bool, error) {
	base, err := b.peer(node)
	if err != nil {
		return Session{}, false, err
	}
	resp, err := b.client.Get(base + "/internal/sessions/" + url.PathEscape(sid) + "?take=1")
	if err != nil {
		return Session{}, false, err
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusNotFound {
		return Session{}, false, nil
	}
	if resp.StatusCode != http.StatusOK {
		return Session{}, false, fmt.Errorf("pull from %s: %s", node, resp.Status)
	}
	var s Session
	if err := json.NewDecoder(resp.Body).Decode(&s); err != nil {
		return Session{}, false, err
	}
	return s, true, nil
}

func (b *Backend) replicate(s Session, to, rid string) {
	send := func() error {
		base, err := b.peer(to)
		if err != nil {
			return err
		}
		body, _ := json.Marshal(s)
		req, _ := http.NewRequestWithContext(b.ctx, http.MethodPut, base+"/internal/sessions/"+url.PathEscape(s.ID), bytes.NewReader(body))
		req.Header.Set(HeaderRequestID, rid)
		resp, err := b.client.Do(req)
		if err != nil {
			return err
		}
		io.Copy(io.Discard, resp.Body)
		resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			return fmt.Errorf("replica to %s: %s", to, resp.Status)
		}
		return nil
	}
	mode := string(b.cfg.Replication)
	switch b.cfg.Replication {
	case ReplicateSync:
		if err := send(); err != nil {
			b.metrics.Replication.Inc(mode, "failed")
			b.logger.Warn("replication failed", "request_id", rid, "backend", b.cfg.ID, "to", to, "error", err.Error())
			return
		}
		b.metrics.Replication.Inc(mode, "ok")
	case ReplicateAsync:
		b.async.Add(1)
		go func() {
			defer b.async.Done()
			select {
			case <-b.ctx.Done():
				b.metrics.Replication.Inc(mode, "dropped")
				return
			case <-time.After(b.cfg.AsyncDelay):
			}
			if err := send(); err != nil {
				b.metrics.Replication.Inc(mode, "failed")
				return
			}
			b.metrics.Replication.Inc(mode, "ok")
		}()
	}
}

func (b *Backend) remoteOp(ctx context.Context, owner string, op opRequest, rid string) (Session, Source, error) {
	base, err := b.peer(owner)
	if err != nil {
		return Session{}, "", err
	}
	body, _ := json.Marshal(op)
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, base+"/internal/op", bytes.NewReader(body))
	req.Header.Set(HeaderRequestID, rid)
	resp, err := b.client.Do(req)
	if err != nil {
		return Session{}, "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return Session{}, "", fmt.Errorf("%s", resp.Status)
	}
	var res opResult
	if err := json.NewDecoder(resp.Body).Decode(&res); err != nil {
		return Session{}, "", err
	}
	return res.Session, res.Source, nil
}

// stream upgrades the request to a line protocol: every line the client
// sends comes back as "<backend>: <line>", and POST /push/{user} writes
// "push: <message>" to the user's connections.
func (b *Backend) stream(w http.ResponseWriter, r *http.Request) {
	if !headerHasToken(r.Header, "Connection", "upgrade") || !strings.EqualFold(r.Header.Get("Upgrade"), UpgradeProtocol) {
		http.Error(w, "this endpoint needs Connection: Upgrade and Upgrade: "+UpgradeProtocol, http.StatusUpgradeRequired)
		return
	}
	user := r.URL.Query().Get("user")
	if user == "" {
		http.Error(w, "user is required", http.StatusBadRequest)
		return
	}
	conn, brw, err := http.NewResponseController(w).Hijack()
	if err != nil {
		http.Error(w, "cannot hijack", http.StatusInternalServerError)
		return
	}
	lc := &liveConn{id: fmt.Sprintf("%s-c%d", b.cfg.ID, b.connN.Add(1)), user: user, conn: conn, w: brw.Writer}
	lc.mu.Lock()
	fmt.Fprintf(brw, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: %s\r\nConnection: Upgrade\r\nX-Backend: %s\r\n\r\n", UpgradeProtocol, b.cfg.ID)
	brw.Flush()
	lc.mu.Unlock()
	b.connMu.Lock()
	b.conns[lc.id] = lc
	b.connMu.Unlock()
	b.logger.Info("connection open", "request_id", r.Header.Get(HeaderRequestID), "backend", b.cfg.ID, "user", user, "conn", lc.id)
	defer func() {
		b.connMu.Lock()
		delete(b.conns, lc.id)
		b.connMu.Unlock()
		conn.Close()
	}()
	sc := bufio.NewScanner(brw.Reader)
	for sc.Scan() {
		if err := lc.writeLine(b.cfg.ID + ": " + sc.Text()); err != nil {
			return
		}
	}
}

func (b *Backend) push(w http.ResponseWriter, r *http.Request) {
	user := r.PathValue("user")
	msg, _ := io.ReadAll(io.LimitReader(r.Body, 4096))
	b.connMu.Lock()
	var targets []*liveConn
	for _, c := range b.conns {
		if c.user == user {
			targets = append(targets, c)
		}
	}
	b.connMu.Unlock()
	if len(targets) == 0 {
		http.Error(w, "no connection for "+user+" on "+b.cfg.ID, http.StatusNotFound)
		return
	}
	sent := 0
	for _, c := range targets {
		if c.writeLine("push: "+strings.TrimSpace(string(msg))) == nil {
			sent++
		}
	}
	writeJSON(w, http.StatusOK, map[string]any{"backend": b.cfg.ID, "delivered": sent})
}

// closeConns writes a goodbye line (if any) and closes every connection.
func (b *Backend) closeConns(bye string) int {
	b.connMu.Lock()
	all := make([]*liveConn, 0, len(b.conns))
	for _, c := range b.conns {
		all = append(all, c)
	}
	b.connMu.Unlock()
	for _, c := range all {
		if bye != "" {
			_ = c.writeLine(bye)
		}
		c.conn.Close()
	}
	return len(all)
}

// Connections returns the number of open long-lived connections.
func (b *Backend) Connections() int {
	b.connMu.Lock()
	defer b.connMu.Unlock()
	return len(b.conns)
}

func headerHasToken(h http.Header, name, token string) bool {
	for _, v := range h.Values(name) {
		for _, t := range strings.Split(v, ",") {
			if strings.EqualFold(strings.TrimSpace(t), token) {
				return true
			}
		}
	}
	return false
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

// ShortHash is how logs name a session: the session id is a bearer
// credential and never goes into a log line.
func ShortHash(sid string) string { return fmt.Sprintf("%012x", Hash64("log/"+sid)>>16) }
