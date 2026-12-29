// Cache node combining a store with an HTTP API, the NodeAPI interface, a
// failure switch, and the HTTPNode client for remote nodes.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// ErrNodeDown is returned by a node that is down (in-process failure
// switch) and wraps every transport error or 5xx from a remote node. The
// client treats it as "try the next replica".
var ErrNodeDown = errors.New("dcache: node down")

// errNoAnswer marks the transport errors after which the node may still
// have received the request: it was sent, or may have been, and no answer
// came back. A refused connection is not one of them.
var errNoAnswer = errors.New("no answer")

// ErrBadKey is returned by HTTPNode for the keys "", "." and "..", which
// cannot be the last part of a URL path: the server would redirect them.
var ErrBadKey = errors.New("dcache: this key cannot be sent over HTTP")

// Status is the outcome of a Get on one node.
type Status int

const (
	// Miss: the node has no live value for the key.
	Miss Status = iota
	// Hit: the node returned a value.
	Hit
	// NotModified: the caller's version is still current (HTTP 304), so
	// no value was sent.
	NotModified
)

// String implements fmt.Stringer.
func (s Status) String() string {
	return [...]string{"miss", "hit", "not-modified"}[s]
}

// GetResult is what one node answered to a Get.
type GetResult struct {
	Status  Status
	Value   string
	Version uint64
}

// NodeAPI is how the client talks to one cache node. *Node implements it
// in process (fast, for unit tests and the golden scenarios) and *HTTPNode
// over HTTP (for the real cluster), so the client code is identical.
type NodeAPI interface {
	// Get reads key. If ifVersion is non-zero and equals the stored
	// version, the node answers NotModified without the value: a cheap
	// revalidation, like an HTTP conditional GET with If-None-Match.
	Get(key string, ifVersion uint64) (GetResult, error)
	// Set writes key at version for ttl; applied is false for a stale write.
	Set(key, value string, version uint64, ttl time.Duration) (applied bool, err error)
	// Delete writes a tombstone at version; applied is false if stale.
	Delete(key string, version uint64) (applied bool, err error)
}

// Node is one cache server: a Store plus an HTTP API. It has no
// authentication: whoever reaches the port can read, write and, with the
// /cluster/ calls, empty the node or have it send its entries elsewhere.
// Keep it on a private network.
//
//	GET    /cache/{key}                     200 value (ETag "v<version>"), 404, 304
//	PUT    /cache/{key}?version=V&ttl_ms=T  204 stored, 409 stale version
//	DELETE /cache/{key}?version=V           204 tombstoned, 409 stale version
//	GET    /stats                           store counters as JSON
//	GET    /healthz                         200 ok (503 while down)
//	GET    /metrics                         Prometheus text format
//
// and, in cluster mode (replication.go):
//
//	PUT    /cache/{key}?version=V&ttl_ms=T&epoch=E   primary write, replicated
//	DELETE /cache/{key}?version=V&epoch=E            primary delete, replicated
//	POST   /cluster/replicate                        replicated entries (X-Dcache-Epoch header)
//	PUT    /cluster/map?lease_ms=L                   new map from the coordinator, lease renewal
//	GET    /cluster/map                              the node's current map
//	POST   /cluster/handoff?to=NAME&limit=N          warm a joining node (body: the next map)
type Node struct {
	// Name identifies the node on the client's hash ring.
	Name string

	store        *Store
	tombstoneTTL time.Duration
	down         atomic.Bool
	mux          *http.ServeMux
	cluster      clusterState
	metrics      *NodeMetrics
	logger       atomic.Pointer[slog.Logger]
	reqSeq       atomic.Uint64

	mu   sync.Mutex
	srv  *http.Server
	addr string
}

// DefaultTombstoneTTL is how long a delete is remembered. It must outlive
// the longest time a replica write can be in flight, or a delayed older
// write could resurrect a deleted key.
const DefaultTombstoneTTL = time.Minute

// NewNode creates a node whose store holds capacity entries.
func NewNode(name string, capacity int, clock Clock) *Node {
	return NewNodeWithStore(name, NewStore(capacity, clock))
}

// NewNodeWithStore creates a node around a store, for example a
// memory-bounded one from NewMemoryStore.
func NewNodeWithStore(name string, store *Store) *Node {
	n := &Node{Name: name, store: store, tombstoneTTL: DefaultTombstoneTTL, mux: http.NewServeMux()}
	n.metrics = newNodeMetrics(n)
	n.mux.HandleFunc("GET /cache/{key}", n.handleGet)
	n.mux.HandleFunc("PUT /cache/{key}", n.handlePut)
	n.mux.HandleFunc("DELETE /cache/{key}", n.handleDelete)
	n.mux.HandleFunc("GET /stats", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(n.store.Stats())
	})
	n.mux.HandleFunc("GET /healthz", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = io.WriteString(w, "ok\n")
	})
	n.mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		n.metrics.Registry.WritePrometheus(w)
	})
	n.mux.HandleFunc("POST /cluster/replicate", n.handleReplicate)
	n.mux.HandleFunc("PUT /cluster/map", n.handlePutMap)
	n.mux.HandleFunc("GET /cluster/map", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(w).Encode(n.Map())
	})
	n.mux.HandleFunc("POST /cluster/handoff", n.handleHandOff)
	return n
}

// Metrics returns the node's metrics (served at GET /metrics).
func (n *Node) Metrics() *NodeMetrics { return n.metrics }

// SetLogger turns on one structured log line per HTTP request (nil turns
// it off again).
func (n *Node) SetLogger(l *slog.Logger) { n.logger.Store(l) }

// Store exposes the node's store (for tests and stats).
func (n *Node) Store() *Store { return n.store }

// SetDown turns the node's failure switch on or off. A down node fails
// every in-process call with ErrNodeDown and every HTTP request with 503
// (only GET /metrics still answers, so that dcache_up can show the 0),
// without losing its data: a network partition or a long GC pause, not a
// crash. Use Stop (and Store().Wipe()) for a crash.
func (n *Node) SetDown(down bool) { n.down.Store(down) }

// Get implements NodeAPI in process.
func (n *Node) Get(key string, ifVersion uint64) (GetResult, error) {
	if n.down.Load() {
		return GetResult{}, ErrNodeDown
	}
	e, ok := n.store.Get(key)
	switch {
	case !ok:
		n.countOp("get", "miss")
		return GetResult{Status: Miss}, nil
	case ifVersion != 0 && ifVersion == e.Version:
		n.countOp("get", "not_modified")
		return GetResult{Status: NotModified, Version: e.Version}, nil
	}
	n.countOp("get", "hit")
	return GetResult{Status: Hit, Value: e.Value, Version: e.Version}, nil
}

// Set implements NodeAPI in process.
func (n *Node) Set(key, value string, version uint64, ttl time.Duration) (bool, error) {
	if n.down.Load() {
		return false, ErrNodeDown
	}
	err := n.set(key, value, version, ttl)
	n.countOp("set", errorLabel(err))
	switch {
	case err == nil:
		return true, nil
	case errors.Is(err, ErrStaleVersion):
		return false, nil
	}
	return false, err
}

func (n *Node) set(key, value string, version uint64, ttl time.Duration) error {
	switch {
	case n.inCluster():
		return ErrEpochRequired
	case len(value) > MaxValueBytes:
		return n.store.refuse(key, version, fmt.Errorf("%w: value over %d bytes", ErrTooLarge, MaxValueBytes))
	}
	return n.store.Put(key, value, version, ttl)
}

// inCluster reports whether the node has a cluster map. From then on it
// refuses the basic writes: they carry no epoch, so they would skip the
// primary check, the lease and the replication.
func (n *Node) inCluster() bool {
	n.cluster.mu.Lock()
	defer n.cluster.mu.Unlock()
	return n.cluster.route != nil
}

// Delete implements NodeAPI in process.
func (n *Node) Delete(key string, version uint64) (bool, error) {
	if n.down.Load() {
		return false, ErrNodeDown
	}
	err := ErrEpochRequired
	if !n.inCluster() {
		err = n.store.write(key, Entry{Version: version, Deleted: true}, n.tombstoneTTL)
	}
	n.countOp("delete", errorLabel(err))
	switch {
	case err == nil:
		return true, nil
	case errors.Is(err, ErrStaleVersion):
		return false, nil
	}
	return false, err
}

// ServeHTTP implements http.Handler. Every request gets a request id
// (the caller's X-Request-Id, or a new one), echoed in the response,
// counted in the metrics and written to the structured log. A handler
// that panics is answered with 500 and logged.
func (n *Node) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	id := r.Header.Get("X-Request-Id")
	if !goodRequestID(id) {
		id = fmt.Sprintf("%s-%08d", n.Name, n.reqSeq.Add(1))
	}
	w.Header().Set("X-Request-Id", id)
	rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
	defer func() {
		if p := recover(); p != nil {
			n.logPanic(p, id)
			http.Error(rec, "internal error", http.StatusInternalServerError)
		}
		n.observeHTTP(r, rec.status, time.Since(start), id)
	}()
	if n.down.Load() && r.URL.Path != "/metrics" {
		rec.Header().Set(errorHeader, "down")
		http.Error(rec, "node down", http.StatusServiceUnavailable)
		return
	}
	n.mux.ServeHTTP(rec, r)
}

// goodRequestID accepts a caller's id of up to 128 printable characters.
// It is echoed and logged, so it must not be as long as a header can be.
func goodRequestID(id string) bool {
	if id == "" || len(id) > 128 {
		return false
	}
	for _, c := range []byte(id) {
		if c <= ' ' || c > '~' {
			return false
		}
	}
	return true
}

func etag(version uint64) string { return `"v` + strconv.FormatUint(version, 10) + `"` }

// parseETag turns `"v12"` back into 12 (0 if malformed).
func parseETag(s string) uint64 {
	s = strings.TrimPrefix(strings.Trim(s, `"`), "v")
	v, _ := strconv.ParseUint(s, 10, 64)
	return v
}

func (n *Node) handleGet(w http.ResponseWriter, r *http.Request) {
	res, err := n.Get(r.PathValue("key"), parseETag(r.Header.Get("If-None-Match")))
	if err != nil {
		writeError(w, err)
		return
	}
	switch res.Status {
	case Miss:
		http.NotFound(w, r)
	case NotModified:
		w.Header().Set("ETag", etag(res.Version))
		w.WriteHeader(http.StatusNotModified)
	default:
		w.Header().Set("ETag", etag(res.Version))
		_, _ = io.WriteString(w, res.Value)
	}
}

func versionParam(w http.ResponseWriter, r *http.Request) (uint64, bool) {
	v, err := strconv.ParseUint(r.URL.Query().Get("version"), 10, 64)
	if err != nil || v == 0 {
		// Every write must say which version it is; an unversioned write
		// could silently overwrite a newer value.
		http.Error(w, "version must be a positive integer", http.StatusBadRequest)
		return 0, false
	}
	return v, true
}

// MaxValueBytes caps the size of one value a node accepts.
const MaxValueBytes = 1 << 20

// maxMillis is the most milliseconds a time.Duration can hold. More would
// overflow into a negative or a tiny duration.
const maxMillis = math.MaxInt64 / int64(time.Millisecond)

// millisParam reads a parameter given as whole milliseconds, or answers 400.
func millisParam(w http.ResponseWriter, r *http.Request, name string) (time.Duration, bool) {
	ms, err := strconv.ParseInt(r.URL.Query().Get(name), 10, 64)
	switch {
	case errors.Is(err, strconv.ErrRange) || ms > maxMillis:
		http.Error(w, fmt.Sprintf("%s is over the limit of %d", name, maxMillis), http.StatusBadRequest)
	case err != nil || ms < 0:
		http.Error(w, name+" must be a non-negative integer", http.StatusBadRequest)
	default:
		return time.Duration(ms) * time.Millisecond, true
	}
	return 0, false
}

// formatMillis writes a positive TTL as milliseconds, rounded up:
// truncating a 500 µs TTL to "0" would mean "never expires", the opposite
// of what the caller asked for.
func formatMillis(ttl time.Duration) string {
	ms := int64(ttl / time.Millisecond)
	if ttl%time.Millisecond > 0 && ms < maxMillis {
		ms++
	}
	return strconv.FormatInt(ms, 10)
}

// writeStale answers a write that is older than what the node holds.
func writeStale(w http.ResponseWriter) {
	w.Header().Set(errorHeader, errorLabel(ErrStaleVersion))
	http.Error(w, "stale version", http.StatusConflict)
}

func (n *Node) handlePut(w http.ResponseWriter, r *http.Request) {
	version, ok := versionParam(w, r)
	if !ok {
		return
	}
	epoch, clustered, ok := epochParam(w, r)
	if !ok {
		return
	}
	var ttl time.Duration
	if r.URL.Query().Get("ttl_ms") != "" {
		if ttl, ok = millisParam(w, r, "ttl_ms"); !ok {
			return
		}
	}
	// One byte over the limit is read on purpose: the write then goes on
	// and is refused where every other too large value is, which also takes
	// the older copy out of service and counts the refusal.
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, MaxValueBytes+1))
	if tooBig := (*http.MaxBytesError)(nil); err != nil && !errors.As(err, &tooBig) {
		http.Error(w, "the body ended early: "+err.Error(), http.StatusBadRequest)
		return
	}
	if clustered {
		if err := n.ClusterSet(r.PathValue("key"), string(body), version, ttl, epoch); err != nil {
			writeError(w, err)
			return
		}
		w.WriteHeader(http.StatusNoContent)
		return
	}
	applied, err := n.Set(r.PathValue("key"), string(body), version, ttl)
	if err != nil {
		writeError(w, err)
		return
	}
	if !applied {
		writeStale(w)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (n *Node) handleDelete(w http.ResponseWriter, r *http.Request) {
	version, ok := versionParam(w, r)
	if !ok {
		return
	}
	epoch, clustered, ok := epochParam(w, r)
	if !ok {
		return
	}
	if clustered {
		if err := n.ClusterDelete(r.PathValue("key"), version, epoch); err != nil {
			writeError(w, err)
			return
		}
		w.WriteHeader(http.StatusNoContent)
		return
	}
	applied, err := n.Delete(r.PathValue("key"), version)
	if err != nil {
		writeError(w, err)
		return
	}
	if !applied {
		writeStale(w)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

// Start serves the node's HTTP API on addr ("" means 127.0.0.1 on a port
// the OS picks) and returns the base URL. Starting again after Stop with
// the old address brings the node back where clients expect it.
func (n *Node) Start(addr string) (string, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.srv != nil {
		return "", fmt.Errorf("dcache: node %s already started", n.Name)
	}
	if addr == "" {
		addr = "127.0.0.1:0"
	}
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		return "", err
	}
	n.addr = ln.Addr().String()
	// Without these a client that stops sending or reading in the middle
	// of a request holds a goroutine and a connection for ever.
	n.srv = &http.Server{Handler: n, ReadHeaderTimeout: 5 * time.Second, ReadTimeout: 10 * time.Second,
		WriteTimeout: 30 * time.Second, IdleTimeout: 2 * time.Minute}
	go func(s *http.Server) { _ = s.Serve(ln) }(n.srv)
	return "http://" + n.addr, nil
}

// Addr returns the address the node last listened on.
func (n *Node) Addr() string {
	n.mu.Lock()
	defer n.mu.Unlock()
	return n.addr
}

// Stop closes the listener and every connection: to clients the node is
// gone (connection refused). The store keeps its data; call Store().Wipe()
// as well to simulate a crash that loses memory.
func (n *Node) Stop() error {
	n.mu.Lock()
	defer n.mu.Unlock()
	if n.srv == nil {
		return nil
	}
	err := n.srv.Close()
	n.srv = nil
	return err
}

// sharedTransport keeps more idle connections per node than Go's default
// of 2, so concurrent clients reuse connections instead of opening (and
// leaving in TIME_WAIT) a new one for most requests.
var sharedTransport = func() *http.Transport {
	t := http.DefaultTransport.(*http.Transport).Clone()
	t.MaxIdleConns = 256
	t.MaxIdleConnsPerHost = 64
	return t
}()

// HTTPNode is the client side of a remote Node.
type HTTPNode struct {
	base   string
	client *http.Client
}

// NewHTTPNode talks to the node at baseURL (for example
// "http://127.0.0.1:41234"). A nil client gets one with a 2 s timeout: a
// cache call that hangs is worse than a miss, because the caller could
// have gone to the database instead. Pass a client with a shorter timeout
// where that matters: on a data path 50 ms is plenty, and a coordinator's
// calls must fail well within the lease they renew.
func NewHTTPNode(addr string, client *http.Client) *HTTPNode {
	if client == nil {
		client = &http.Client{Timeout: 2 * time.Second, Transport: sharedTransport}
	}
	return &HTTPNode{base: baseURL(addr), client: client}
}

func baseURL(addr string) string { return strings.TrimRight(addr, "/") }

// request builds a request for a key.
func (h *HTTPNode) request(method, key string, q url.Values, body io.Reader) (*http.Request, error) {
	if key == "" || key == "." || key == ".." {
		return nil, fmt.Errorf("%w: %q", ErrBadKey, key)
	}
	return http.NewRequest(method, h.url(key, q), body)
}

func (h *HTTPNode) url(key string, q url.Values) string {
	u := h.base + "/cache/" + url.PathEscape(key)
	if len(q) > 0 {
		u += "?" + q.Encode()
	}
	return u
}

// do sends a request and maps transport errors and 5xx to ErrNodeDown.
func (h *HTTPNode) do(req *http.Request) (*http.Response, []byte, error) {
	resp, err := h.client.Do(req)
	if err != nil {
		if op := (*net.OpError)(nil); errors.As(err, &op) && op.Op == "dial" {
			return nil, nil, fmt.Errorf("%w: %v", ErrNodeDown, err)
		}
		return nil, nil, fmt.Errorf("%w: %w: %v", ErrNodeDown, errNoAnswer, err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, nil, fmt.Errorf("%w: %w: %v", ErrNodeDown, errNoAnswer, err)
	}
	if label := resp.Header.Get(errorHeader); label != "" {
		return resp, body, fmt.Errorf("%w (HTTP %d: %s)", labelError(label), resp.StatusCode, strings.TrimSpace(string(body)))
	}
	if resp.StatusCode >= 500 {
		return nil, nil, fmt.Errorf("%w: status %d", ErrNodeDown, resp.StatusCode)
	}
	return resp, body, nil
}

// Get implements NodeAPI over HTTP.
func (h *HTTPNode) Get(key string, ifVersion uint64) (GetResult, error) {
	req, err := h.request(http.MethodGet, key, nil, nil)
	if err != nil {
		return GetResult{}, err
	}
	if ifVersion != 0 {
		req.Header.Set("If-None-Match", etag(ifVersion))
	}
	resp, body, err := h.do(req)
	if err != nil {
		return GetResult{}, err
	}
	switch resp.StatusCode {
	case http.StatusOK:
		return GetResult{Status: Hit, Value: string(body), Version: parseETag(resp.Header.Get("ETag"))}, nil
	case http.StatusNotModified:
		return GetResult{Status: NotModified, Version: parseETag(resp.Header.Get("ETag"))}, nil
	case http.StatusNotFound:
		return GetResult{Status: Miss}, nil
	}
	return GetResult{}, fmt.Errorf("dcache: GET %s: status %d", key, resp.StatusCode)
}

func (h *HTTPNode) write(method, key, value string, q url.Values) (bool, error) {
	req, err := h.request(method, key, q, strings.NewReader(value))
	if err != nil {
		return false, err
	}
	resp, _, err := h.do(req)
	if errors.Is(err, ErrStaleVersion) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	switch resp.StatusCode {
	case http.StatusNoContent:
		return true, nil
	case http.StatusConflict:
		return false, nil
	}
	return false, fmt.Errorf("dcache: %s %s: status %d", method, key, resp.StatusCode)
}

// Set implements NodeAPI over HTTP.
func (h *HTTPNode) Set(key, value string, version uint64, ttl time.Duration) (bool, error) {
	if ttl < 0 {
		return false, ErrBadTTL
	}
	q := url.Values{"version": {strconv.FormatUint(version, 10)}}
	if ttl > 0 {
		q.Set("ttl_ms", formatMillis(ttl))
	}
	return h.write(http.MethodPut, key, value, q)
}

// Delete implements NodeAPI over HTTP.
func (h *HTTPNode) Delete(key string, version uint64) (bool, error) {
	return h.write(http.MethodDelete, key, "", url.Values{"version": {strconv.FormatUint(version, 10)}})
}
