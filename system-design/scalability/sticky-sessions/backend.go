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
//	GET  /internal/sessions/{sid}    hand a session over (?take=1, with X-Sticky-Epoch) for a migration
//	PUT  /internal/sessions/{sid}    store a replica (ignored if not newer)
//	POST /internal/op                run a session operation for a spilled request
//	POST /internal/close-connections close every long-lived connection (end of a drain)
//	GET  /health, GET /metrics
//
// The /internal routes trust their caller. The proxy never forwards them;
// a real backend serves them on a private listener or asks for a secret.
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

	HeaderSecondaryRun = "X-Sticky-Secondary-Run" // goes up when the secondary restarted
	HeaderAlso         = "X-Sticky-Also"          // more nodes that may hold a copy, comma separated
	HeaderWant         = "X-Sticky-Want"          // epoch.version last answered to the user
	HeaderEpoch        = "X-Sticky-Epoch"         // the epoch granted to the owner

	// Headers a backend answers with, for the proxy only.
	HeaderState     = "X-Sticky-State"      // epoch.version.copy held now, or "none" if the session was not used
	HeaderOwnerDown = "X-Sticky-Owner-Down" // a spill found this owner refusing connections
	HeaderInstance  = "X-Sticky-Instance"   // on /health: a new value after every start
)

// stateNone in HeaderState: the backend answered without using the session.
const stateNone = "none"

// writeTimeout is how long a long-lived connection may take to accept a line.
// A client that does not read is closed: it must not hold up a drain or the
// messages for others.
const writeTimeout = time.Second

// maxItem is the longest item name, in bytes.
const maxItem = 64

// maxPush is the longest message POST /push/{user} takes, in bytes.
const maxPush = 4096

// UpgradeProtocol is the protocol name of the long-lived connections.
const UpgradeProtocol = "sticky-echo"

// BackendConfig configures NewBackend.
type BackendConfig struct {
	ID          string
	Peers       func(id string) string // base URL of another backend ("" if unknown)
	Replication Replication
	AsyncDelay  time.Duration // how far async replication lags (default 50 ms)
	CacheSize   int           // users in the LRU (default 1,000)
	SessionTTL  time.Duration // a session nobody uses for this long is forgotten (default SessionTTL, 24 h)
	MaxSessions int           // sessions and replicas held; beyond it no new cart starts here (default 1,000,000)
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
	cfg      BackendConfig
	clock    Clock
	store    *Store
	cache    *LRU
	logger   *slog.Logger
	client   *http.Client
	metrics  *BackendMetrics
	instance string         // names this process, for HeaderInstance
	locks    [64]sync.Mutex // one writer per session (striped by session id)

	ctx    context.Context
	cancel context.CancelFunc
	async  sync.WaitGroup

	closing sync.Mutex // no copy may start while Close waits for the last ones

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
	_ = c.conn.SetWriteDeadline(time.Now().Add(writeTimeout))
	_, err := c.w.WriteString(s + "\n")
	if err == nil {
		err = c.w.Flush()
	}
	if err != nil {
		c.conn.Close() // half a line may be out: the connection is of no use any more
	}
	return err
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
		client = &http.Client{Timeout: 2 * time.Second, Transport: &http.Transport{MaxIdleConnsPerHost: 64,
			// Shorter than Timeout, so that a machine that is gone (no answer
			// to a connection attempt) is told from one that is slow.
			DialContext: (&net.Dialer{Timeout: time.Second}).DialContext}}
	}
	if cfg.SessionTTL <= 0 {
		cfg.SessionTTL = SessionTTL
	}
	if cfg.MaxSessions <= 0 {
		cfg.MaxSessions = 1_000_000
	}
	reg := NewRegistry()
	m := &BackendMetrics{
		Registry:    reg,
		Lookups:     reg.NewCounterVec("sticky_backend_session_lookups_total", "Where the session of a request was found: local, pulled, replica, new, lost, or unavailable (a node that may hold it did not answer).", "source"),
		Cache:       reg.NewCounterVec("sticky_backend_cache_total", "User-data cache lookups by result.", "result"),
		Replication: reg.NewCounterVec("sticky_backend_replication_total", "Replica copies sent to the secondary by mode and outcome.", "mode", "outcome"),
		Requests:    reg.NewCounterVec("sticky_backend_requests_total", "Requests by route and status code.", "route", "code"),
		Duration:    reg.NewHistogram("sticky_backend_request_duration_seconds", "Time spent in this backend.", nil),
	}
	ctx, cancel := context.WithCancel(context.Background())
	b := &Backend{cfg: cfg, clock: clockOrReal(cfg.Clock), store: NewBoundedStore(cfg.Clock, cfg.SessionTTL, cfg.MaxSessions), cache: NewLRU(cfg.CacheSize), logger: logger,
		client: client, metrics: m, ctx: ctx, cancel: cancel, conns: map[string]*liveConn{}, instance: randomID(8)}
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
	b.closing.Lock()
	b.cancel()
	b.closing.Unlock()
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
	Lookup       Lookup `json:"lookup"`
	Secondary    string `json:"secondary"`
	SecondaryRun string `json:"secondary_run,omitempty"`
	Item         string `json:"item,omitempty"` // empty: read
}

type opResult struct {
	Session Session `json:"session"`
	Source  Source  `json:"source"`
	State   string  `json:"state"` // for HeaderState
}

// Reasons the owner refuses an operation. The first two are answered with 503
// and Retry-After, and nothing was changed. After the third the write may
// still be somewhere.
var (
	errUnavailable = errors.New("the session cannot be used at the moment")
	errFull        = errors.New("this backend holds as many sessions as it can")
	errClosing     = errors.New("this backend is closing")
)

// unavailableError is errUnavailable with the highest epoch that was found.
// The proxy goes on from there: if its clock was set back, the epochs it
// grants would otherwise be too low for ever.
type unavailableError struct{ epoch uint64 }

func (unavailableError) Error() string {
	return "a backend that may hold this session does not answer, or the session has moved on; try again"
}
func (unavailableError) Is(target error) bool { return target == errUnavailable }

func tellEpoch(w http.ResponseWriter, err error) {
	var u unavailableError
	if errors.As(err, &u) && u.epoch > 0 {
		w.Header().Set(HeaderEpoch, strconv.FormatUint(u.epoch, 10))
	}
}

// Handler returns the backend's HTTP handler.
func (b *Backend) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /session", func(w http.ResponseWriter, r *http.Request) { b.session(w, r, "") })
	mux.HandleFunc("POST /session/items", func(w http.ResponseWriter, r *http.Request) {
		item := r.URL.Query().Get("item")
		if item == "" || len(item) > maxItem {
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
			epoch, _ := strconv.ParseUint(r.Header.Get(HeaderEpoch), 10, 64)
			s, ok = b.store.TakeFor(sid, epoch)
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
		writeJSON(w, http.StatusOK, replicaResult{Applied: applied, Held: applied || b.store.Holds(s.ID, s.Stamp())})
	})
	mux.HandleFunc("POST /internal/op", func(w http.ResponseWriter, r *http.Request) {
		var op opRequest
		if err := json.NewDecoder(io.LimitReader(r.Body, 1<<20)).Decode(&op); err != nil || op.Lookup.ID == "" {
			http.Error(w, "bad op", http.StatusBadRequest)
			return
		}
		if len(op.Item) > maxItem {
			http.Error(w, "item too long", http.StatusBadRequest)
			return
		}
		res, err := b.run(op, r.Header.Get(HeaderRequestID))
		if errors.Is(err, errClosing) {
			http.Error(w, err.Error(), http.StatusInternalServerError)
			return
		}
		if err != nil {
			tellEpoch(w, err)
			http.Error(w, err.Error(), http.StatusServiceUnavailable)
			return
		}
		writeJSON(w, http.StatusOK, res)
	})
	mux.HandleFunc("POST /internal/close-connections", func(w http.ResponseWriter, r *http.Request) {
		n := b.closeConns("bye: draining")
		writeJSON(w, http.StatusOK, map[string]int{"closed": n})
	})
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set(HeaderInstance, b.instance)
		io.WriteString(w, "ok\n")
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		b.metrics.Registry.WritePrometheus(w)
	})
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// Unless session() says otherwise, this answer did not use the
		// session, so the proxy must not take it as moved here.
		w.Header().Set(HeaderState, stateNone)
		mux.ServeHTTP(w, r)
	})
}

type replicaResult struct {
	Applied bool `json:"applied"`
	Held    bool `json:"held"` // this very state is here, applied now or before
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
	l := Lookup{ID: sid, Known: r.Header.Get(HeaderExisting) == "1", From: r.Header.Get(HeaderFrom),
		FromReplica: r.Header.Get(HeaderFromReplica), Migrate: r.Header.Get(HeaderMigrate) == "1"}
	if also := r.Header.Get(HeaderAlso); also != "" {
		l.Also = strings.Split(also, ",")
	}
	l.Want, _, _ = parseState(r.Header.Get(HeaderWant))
	l.Existing = l.Want.Version > 0
	l.Epoch, _ = strconv.ParseUint(r.Header.Get(HeaderEpoch), 10, 64)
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
	op := opRequest{Lookup: l, Secondary: secondary, SecondaryRun: r.Header.Get(HeaderSecondaryRun), Item: item}
	var res opResult
	if owner == b.cfg.ID {
		res, err = b.run(op, rid)
	} else {
		// A bounded-load spill: the state stays at its owner.
		res, err = b.remoteOp(r.Context(), owner, op, rid)
	}
	switch {
	case errors.Is(err, errUnavailable) || errors.Is(err, errFull):
		code = http.StatusServiceUnavailable
		tellEpoch(w, err)
		w.Header().Set("Retry-After", "1")
		http.Error(w, err.Error(), code)
		return
	case err != nil:
		if isRefused(err) {
			w.Header().Set(HeaderOwnerDown, owner)
		} else {
			w.Header().Del(HeaderState) // the owner may have carried it out
		}
		code = http.StatusBadGateway
		if owner == b.cfg.ID {
			http.Error(w, err.Error(), code)
		} else {
			http.Error(w, "owner "+owner+" unreachable: "+err.Error(), code)
		}
		return
	}
	s, src := res.Session, res.Source
	w.Header().Set(HeaderState, res.State)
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
func (b *Backend) run(op opRequest, rid string) (opResult, error) {
	mu := &b.locks[Hash64(op.Lookup.ID)%uint64(len(b.locks))]
	mu.Lock()
	defer mu.Unlock()
	s, src := Resolve(b.store, op.Lookup, func(node, sid string) (Session, bool, error) { return b.pull(node, sid, op.Lookup.Epoch) })
	b.metrics.Lookups.Inc(string(src))
	if src == SourceUnavailable {
		return opResult{}, unavailableError{s.Epoch}
	}
	now := b.clock.Now()
	if op.Item != "" {
		if s.Version == 0 && b.store.Full() {
			return opResult{}, errFull
		}
		s.Add(op.Item, now)
		b.store.Put(s)
	}
	// A copy is known by the secondary and its run: the same node after a
	// restart is a new, empty secondary.
	to := op.Secondary + "." + op.SecondaryRun
	if b.cfg.Replication != ReplicateNone && op.Secondary != "" && op.Secondary != b.cfg.ID &&
		NeedsCopy(s, op.Item != "", src, to, now, b.cfg.SessionTTL) {
		if name, _, _ := strings.Cut(s.CopyAt, "."); name == op.Secondary && s.CopyAt != to {
			s.CopyAt = "" // that copy went with the restart
		}
		if b.replicate(s, op.Secondary, to, rid) {
			s.CopyAt, s.CopyDue = to, b.cfg.Replication == ReplicateAsync
		} else if b.ctx.Err() != nil {
			// This backend is closing and its memory goes with it: a write
			// that only it has must not be acknowledged.
			return opResult{}, errClosing
		}
	}
	copyAt := s.CopyHolder()
	if b.cfg.Replication == ReplicateNone || s.Version == 0 {
		copyAt = b.cfg.ID // no copy is wanted: there is nothing to wait for
	}
	return opResult{Session: s, Source: src, State: formatState(s.Stamp(), copyAt)}, nil
}

// formatState writes a session's state for a header: epoch.version.copy.
func formatState(s Stamp, copyAt string) string {
	return fmt.Sprintf("%d.%d.%s", s.Epoch, s.Version, copyAt)
}

// parseState reads what formatState wrote. ok is false for anything else.
func parseState(v string) (s Stamp, copyAt string, ok bool) {
	parts := strings.SplitN(v, ".", 3)
	if len(parts) < 2 {
		return Stamp{}, "", false
	}
	epoch, err1 := strconv.ParseUint(parts[0], 10, 64)
	version, err2 := strconv.ParseUint(parts[1], 10, 64)
	if err1 != nil || err2 != nil {
		return Stamp{}, "", false
	}
	if len(parts) == 3 {
		copyAt = parts[2]
	}
	return Stamp{epoch, version}, copyAt, true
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

// pull asks another backend to hand a session over. An error that wraps
// ErrPeerUnsure means that the backend may still have it.
func (b *Backend) pull(node, sid string, epoch uint64) (Session, bool, error) {
	base, err := b.peer(node)
	if err != nil {
		return Session{}, false, err
	}
	req, err := http.NewRequest(http.MethodGet, base+"/internal/sessions/"+url.PathEscape(sid)+"?take=1", nil)
	if err != nil {
		return Session{}, false, err
	}
	req.Header.Set(HeaderEpoch, strconv.FormatUint(epoch, 10))
	resp, err := b.client.Do(req)
	if isRefused(err) {
		return Session{}, false, err // nobody is there, so its memory is gone
	}
	if err != nil {
		return Session{}, false, fmt.Errorf("pull from %s: %w: %w", node, ErrPeerUnsure, err)
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusNotFound {
		return Session{}, false, nil
	}
	if resp.StatusCode != http.StatusOK {
		return Session{}, false, fmt.Errorf("pull from %s: %w: %s", node, ErrPeerUnsure, resp.Status)
	}
	var s Session
	if err := json.NewDecoder(resp.Body).Decode(&s); err != nil {
		return Session{}, false, fmt.Errorf("pull from %s: %w: %w", node, ErrPeerUnsure, err)
	}
	return s, true, nil
}

// startAsync counts one more copy for Close to wait for. It reports false once
// the backend is closing.
func (b *Backend) startAsync() bool {
	b.closing.Lock()
	defer b.closing.Unlock()
	if b.ctx.Err() != nil {
		return false
	}
	b.async.Add(1)
	return true
}

// errRefusedCopy: the secondary holds something newer and did not take the copy.
var errRefusedCopy = errors.New("the secondary holds a newer state")

// replicate copies s to node to and notes the copy under the name mark. It
// reports whether the owner may count on the copy (async: whether it is on
// its way; if it then fails, the note is taken back and the next request
// sends it again).
func (b *Backend) replicate(s Session, to, mark, rid string) bool {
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
		defer resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			return fmt.Errorf("replica to %s: %s", to, resp.Status)
		}
		var res replicaResult
		if err := json.NewDecoder(resp.Body).Decode(&res); err != nil {
			return fmt.Errorf("replica to %s: %w", to, err)
		}
		if !res.Held {
			return errRefusedCopy
		}
		return nil
	}
	outcome := func(err error) string {
		if errors.Is(err, errRefusedCopy) {
			return "refused"
		}
		return "failed"
	}
	mode := string(b.cfg.Replication)
	switch b.cfg.Replication {
	case ReplicateSync:
		if err := send(); err != nil {
			b.metrics.Replication.Inc(mode, outcome(err))
			b.logger.Warn("replication failed", "request_id", rid, "backend", b.cfg.ID, "to", to, "error", err.Error())
			return false
		}
		b.store.Copied(s.ID, s.Stamp(), mark, b.clock.Now())
		b.metrics.Replication.Inc(mode, "ok")
	case ReplicateAsync:
		if !b.startAsync() {
			b.metrics.Replication.Inc(mode, "dropped")
			return false
		}
		b.store.Copying(s.ID, s.Stamp(), mark, b.clock.Now())
		go func() {
			defer b.async.Done()
			select {
			case <-b.ctx.Done():
				b.metrics.Replication.Inc(mode, "dropped")
				return
			case <-time.After(b.cfg.AsyncDelay):
			}
			if err := send(); err != nil {
				b.store.Copied(s.ID, s.Stamp(), "", b.clock.Now())
				b.metrics.Replication.Inc(mode, outcome(err))
				return
			}
			b.store.Copied(s.ID, s.Stamp(), mark, b.clock.Now())
			b.metrics.Replication.Inc(mode, "ok")
		}()
	}
	return true
}

func (b *Backend) remoteOp(ctx context.Context, owner string, op opRequest, rid string) (opResult, error) {
	base, err := b.peer(owner)
	if err != nil {
		return opResult{}, err
	}
	body, _ := json.Marshal(op)
	req, _ := http.NewRequestWithContext(ctx, http.MethodPost, base+"/internal/op", bytes.NewReader(body))
	req.Header.Set(HeaderRequestID, rid)
	resp, err := b.client.Do(req)
	if err != nil {
		return opResult{}, err
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusServiceUnavailable {
		epoch, _ := strconv.ParseUint(resp.Header.Get(HeaderEpoch), 10, 64)
		return opResult{}, unavailableError{epoch}
	}
	if resp.StatusCode != http.StatusOK {
		return opResult{}, fmt.Errorf("%s", resp.Status)
	}
	var res opResult
	if err := json.NewDecoder(resp.Body).Decode(&res); err != nil {
		return opResult{}, err
	}
	return res, nil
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
	if user == "" || len(user) > 128 {
		http.Error(w, "user must be 1 to 128 characters", http.StatusBadRequest)
		return
	}
	conn, brw, err := http.NewResponseController(w).Hijack()
	if err != nil {
		http.Error(w, "cannot hijack", http.StatusInternalServerError)
		return
	}
	lc := &liveConn{id: fmt.Sprintf("%s-c%d", b.cfg.ID, b.connN.Add(1)), user: user, conn: conn, w: brw.Writer}
	// Listed before the client gets its answer, so a push or a drain right
	// after that finds the connection. Holding lc.mu keeps them behind the 101.
	lc.mu.Lock()
	b.connMu.Lock()
	b.conns[lc.id] = lc
	b.connMu.Unlock()
	_ = conn.SetWriteDeadline(time.Now().Add(writeTimeout))
	fmt.Fprintf(brw, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: %s\r\nConnection: Upgrade\r\nX-Backend: %s\r\n\r\n", UpgradeProtocol, b.cfg.ID)
	brw.Flush()
	lc.mu.Unlock()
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
	msg, code, err := readPush(r.Body)
	if err != nil {
		http.Error(w, err.Error(), code)
		return
	}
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
	sent := writeAll(targets, "push: "+msg, false)
	writeJSON(w, http.StatusOK, pushResult{Backend: b.cfg.ID, Delivered: sent})
}

type pushResult struct {
	Backend   string `json:"backend"`
	Delivered int    `json:"delivered"` // connections that took the message
}

// readPush reads a pushed message. It is one line of the protocol, so a line
// break inside it is refused: the rest would pass for a line of its own.
func readPush(body io.Reader) (msg string, code int, err error) {
	raw, err := io.ReadAll(io.LimitReader(body, maxPush+1))
	if err != nil {
		return "", http.StatusBadRequest, errors.New("cannot read the message")
	}
	if len(raw) > maxPush {
		return "", http.StatusRequestEntityTooLarge, fmt.Errorf("a message has at most %d bytes", maxPush)
	}
	msg = strings.TrimSpace(string(raw))
	if strings.ContainsAny(msg, "\r\n") {
		return "", http.StatusBadRequest, errors.New("a message is a single line")
	}
	return msg, 0, nil
}

// writeAll writes a line ("" for none) to every connection at the same time,
// so one client that does not read delays nobody else, and returns how many
// took it. With last it closes them afterwards.
func writeAll(conns []*liveConn, line string, last bool) int {
	var sent atomic.Int64
	var wg sync.WaitGroup
	for _, c := range conns {
		wg.Add(1)
		go func(c *liveConn) {
			defer wg.Done()
			if line != "" && c.writeLine(line) == nil {
				sent.Add(1)
			}
			if last {
				c.conn.Close()
			}
		}(c)
	}
	wg.Wait()
	return int(sent.Load())
}

// closeConns writes a goodbye line (if any) and closes every connection.
func (b *Backend) closeConns(bye string) int {
	b.connMu.Lock()
	all := make([]*liveConn, 0, len(b.conns))
	for _, c := range b.conns {
		all = append(all, c)
	}
	b.connMu.Unlock()
	writeAll(all, bye, true)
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
