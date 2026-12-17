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

// Node is one cache server: a Store plus an HTTP API.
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
		if n.down.Load() {
			http.Error(w, "down", http.StatusServiceUnavailable)
			return
		}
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
// every in-process call with ErrNodeDown and every HTTP request with 503,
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
	err := n.store.Put(key, value, version, ttl)
	n.countOp("set", errorLabel(err))
	switch {
	case err == nil:
		return true, nil
	case errors.Is(err, ErrStaleVersion):
		return false, nil
	}
	return false, err
}

// Delete implements NodeAPI in process.
func (n *Node) Delete(key string, version uint64) (bool, error) {
	if n.down.Load() {
		return false, ErrNodeDown
	}
	ok := n.store.Delete(key, version, n.tombstoneTTL)
	if ok {
		n.countOp("delete", "ok")
	} else {
		n.countOp("delete", "stale")
	}
	return ok, nil
}

// ServeHTTP implements http.Handler. Every request gets a request id
// (the caller's X-Request-Id, or a new one), echoed in the response,
// counted in the metrics and written to the structured log.
func (n *Node) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	id := r.Header.Get("X-Request-Id")
	if id == "" {
		id = fmt.Sprintf("%s-%08d", n.Name, n.reqSeq.Add(1))
	}
	w.Header().Set("X-Request-Id", id)
	rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
	if n.down.Load() {
		http.Error(rec, "node down", http.StatusServiceUnavailable)
	} else {
		n.mux.ServeHTTP(rec, r)
	}
	n.observeHTTP(r, rec.status, time.Since(start), id)
}

func etag(version uint64) string { return `"v` + strconv.FormatUint(version, 10) + `"` }

// parseETag turns `"v12"` back into 12 (0 if malformed).
func parseETag(s string) uint64 {
	s = strings.TrimPrefix(strings.Trim(s, `"`), "v")
	v, _ := strconv.ParseUint(s, 10, 64)
	return v
}

func (n *Node) handleGet(w http.ResponseWriter, r *http.Request) {
	res, _ := n.Get(r.PathValue("key"), parseETag(r.Header.Get("If-None-Match")))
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

// MaxValueBytes caps the size of one value a node accepts over HTTP.
const MaxValueBytes = 1 << 20

func (n *Node) handlePut(w http.ResponseWriter, r *http.Request) {
	version, ok := versionParam(w, r)
	if !ok {
		return
	}
	var ttl time.Duration
	if s := r.URL.Query().Get("ttl_ms"); s != "" {
		ms, err := strconv.ParseInt(s, 10, 64)
		if err != nil || ms < 0 {
			http.Error(w, "ttl_ms must be a non-negative integer", http.StatusBadRequest)
			return
		}
		ttl = time.Duration(ms) * time.Millisecond
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, MaxValueBytes))
	if err != nil {
		writeError(w, fmt.Errorf("%w: body over %d bytes", ErrTooLarge, MaxValueBytes))
		return
	}
	if epoch, ok := epochParam(r); ok {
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
		http.Error(w, "stale version", http.StatusConflict)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (n *Node) handleDelete(w http.ResponseWriter, r *http.Request) {
	version, ok := versionParam(w, r)
	if !ok {
		return
	}
	if epoch, ok := epochParam(r); ok {
		if err := n.ClusterDelete(r.PathValue("key"), version, epoch); err != nil {
			writeError(w, err)
			return
		}
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if applied, _ := n.Delete(r.PathValue("key"), version); !applied {
		http.Error(w, "stale version", http.StatusConflict)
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
	n.srv = &http.Server{Handler: n, ReadHeaderTimeout: 5 * time.Second}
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
// have gone to the database instead.
func NewHTTPNode(baseURL string, client *http.Client) *HTTPNode {
	if client == nil {
		client = &http.Client{Timeout: 2 * time.Second, Transport: sharedTransport}
	}
	return &HTTPNode{base: strings.TrimRight(baseURL, "/"), client: client}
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
		return nil, nil, fmt.Errorf("%w: %v", ErrNodeDown, err)
	}
	defer resp.Body.Close()
	body, err := io.ReadAll(resp.Body)
	if err != nil {
		return nil, nil, fmt.Errorf("%w: %v", ErrNodeDown, err)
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
	req, _ := http.NewRequest(http.MethodGet, h.url(key, nil), nil)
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
	req, _ := http.NewRequest(method, h.url(key, q), strings.NewReader(value))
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
	q := url.Values{"version": {strconv.FormatUint(version, 10)}}
	if ttl > 0 {
		// Round up: truncating a 500 µs TTL to "0" would mean "never
		// expires", the opposite of what the caller asked for.
		ms := (ttl + time.Millisecond - 1) / time.Millisecond
		q.Set("ttl_ms", strconv.FormatInt(int64(ms), 10))
	}
	return h.write(http.MethodPut, key, value, q)
}

// Delete implements NodeAPI over HTTP.
func (h *HTTPNode) Delete(key string, version uint64) (bool, error) {
	return h.write(http.MethodDelete, key, "", url.Values{"version": {strconv.FormatUint(version, 10)}})
}
