// Observability of a cache node: the metrics served at GET /metrics, one
// structured log line per HTTP request with its request id, and the
// mapping between errors and HTTP answers.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"errors"
	"fmt"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"time"
)

// NodeMetrics are the metrics a node records. Counters that the store
// already keeps (hits, evictions...) are read from it at scrape time, so
// the two can never disagree.
type NodeMetrics struct {
	Registry *Registry
	// Ops counts in-process and HTTP operations by op and result:
	// get{hit,miss,not_modified}, set/delete{ok,stale,too_large,...},
	// cluster_write{ok,stale_epoch,not_primary,lease_expired,fenced,...},
	// replicate{ok,stale_epoch}.
	Ops *CounterVec
	// HTTP counts HTTP requests by route and status code.
	HTTP *CounterVec
	// Duration is the time spent handling HTTP requests.
	Duration *Histogram
}

func newNodeMetrics(n *Node) *NodeMetrics {
	r := NewRegistry()
	m := &NodeMetrics{
		Registry: r,
		Ops:      r.NewCounterVec("dcache_ops_total", "Cache operations by op and result.", "op", "result"),
		HTTP:     r.NewCounterVec("dcache_http_requests_total", "HTTP requests by route and status code.", "route", "code"),
		Duration: r.NewHistogram("dcache_http_request_duration_seconds", "Time spent handling HTTP requests.", nil),
	}
	node := []string{"node"}
	one := func(v float64) map[string]float64 { return map[string]float64{JoinLabelValues(n.Name): v} }
	store := func(f func(StoreStats) float64) func() map[string]float64 {
		return func() map[string]float64 { return one(f(n.store.Stats())) }
	}
	repl := func(f func(ReplicationStats) float64) func() map[string]float64 {
		return func() map[string]float64 { return one(f(n.ReplStats())) }
	}
	r.NewCounterFunc("dcache_hits_total", "Reads that found a live value.", node, store(func(s StoreStats) float64 { return float64(s.Hits) }))
	r.NewCounterFunc("dcache_misses_total", "Reads that found nothing (absent, expired or deleted).", node, store(func(s StoreStats) float64 { return float64(s.Misses) }))
	r.NewCounterFunc("dcache_evictions_total", "Entries evicted to make room.", node, store(func(s StoreStats) float64 { return float64(s.Evictions) }))
	r.NewCounterFunc("dcache_expirations_total", "Entries dropped because their TTL ended.", node, store(func(s StoreStats) float64 { return float64(s.Expirations) }))
	r.NewCounterFunc("dcache_rejected_items_total", "Writes refused as too large or out of memory.", node, store(func(s StoreStats) float64 { return float64(s.Rejected) }))
	r.NewGaugeFunc("dcache_keys", "Entries held, tombstones included.", node, store(func(s StoreStats) float64 { return float64(s.Keys) }))
	r.NewGaugeFunc("dcache_memory_max_bytes", "Memory limit (0 for an entry-count store).", node, store(func(s StoreStats) float64 { return float64(s.MaxBytes) }))
	r.NewGaugeFunc("dcache_memory_used_bytes", "Memory held by item chunks.", node, store(func(s StoreStats) float64 { return float64(s.ChunkBytes) }))
	r.NewGaugeFunc("dcache_memory_item_bytes", "Bytes the items need before rounding to chunks.", node, store(func(s StoreStats) float64 { return float64(s.ItemBytes) }))
	r.NewGaugeFunc("dcache_cluster_epoch", "Epoch of the cluster map the node holds.", node, repl(func(s ReplicationStats) float64 { return float64(s.Epoch) }))
	r.NewGaugeFunc("dcache_replication_outbox", "Writes waiting to be shipped to replicas (replication lag).", node, repl(func(s ReplicationStats) float64 { return float64(s.Outbox) }))
	r.NewGaugeFunc("dcache_replication_outbox_bytes", "Memory held by the writes waiting to be shipped, on top of the store.", node, repl(func(s ReplicationStats) float64 { return float64(s.OutboxBytes) }))
	r.NewCounterFunc("dcache_replication_ops_shipped_total", "Replicated entries delivered to replicas.", node, repl(func(s ReplicationStats) float64 { return float64(s.OpsShipped) }))
	r.NewCounterFunc("dcache_replication_ops_dropped_total", "Writes dropped because the outbox was full.", node, repl(func(s ReplicationStats) float64 { return float64(s.OutboxDropped) }))
	r.NewGaugeFunc("dcache_up", "1 unless the node's failure switch is on.", node, func() map[string]float64 {
		if n.down.Load() {
			return one(0)
		}
		return one(1)
	})
	return m
}

// countOp records one operation.
func (n *Node) countOp(op, result string) { n.metrics.Ops.Inc(op, result) }

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (s *statusRecorder) WriteHeader(code int) {
	s.status = code
	s.ResponseWriter.WriteHeader(code)
}

// Unwrap lets http.ResponseController reach the connection's deadlines.
func (s *statusRecorder) Unwrap() http.ResponseWriter { return s.ResponseWriter }

// route turns a request into a low-cardinality label from a fixed set:
// never the key, nor any other path or method the caller made up, or every
// new one would add a metric series that is kept for ever.
func route(r *http.Request) string {
	method := "OTHER"
	switch r.Method {
	case http.MethodGet, http.MethodHead, http.MethodPut, http.MethodPost, http.MethodDelete:
		method = r.Method
	}
	switch p := r.URL.Path; {
	case strings.HasPrefix(p, "/cache/"):
		return method + " /cache/{key}"
	case p == "/cluster/map", p == "/cluster/replicate", p == "/cluster/handoff",
		p == "/stats", p == "/healthz", p == "/metrics":
		return method + " " + p
	}
	return method + " other"
}

// logPanic writes a handler's panic to the node's log, or to the default
// one: a panic must be seen even with request logs off.
func (n *Node) logPanic(p any, id string) {
	l := n.logger.Load()
	if l == nil {
		l = slog.Default()
	}
	l.Error("panic", "request_id", id, "node", n.Name, "error", fmt.Sprint(p))
}

func (n *Node) observeHTTP(r *http.Request, status int, d time.Duration, id string) {
	rt := route(r)
	n.metrics.HTTP.Inc(rt, strconv.Itoa(status))
	n.metrics.Duration.Observe(d.Seconds())
	if l := n.logger.Load(); l != nil {
		l.Info("request", "request_id", id, "node", n.Name, "method", r.Method, "route", rt,
			"path", r.URL.Path, "status", status, "duration_ms", float64(d.Microseconds())/1000)
	}
}

// errorHeader carries the machine-readable reason for a refused request,
// so HTTPNode can return the same sentinel error the in-process node does.
const errorHeader = "X-Dcache-Error"

var errorStatus = map[string]int{
	"stale":               http.StatusConflict,
	"stale_epoch":         http.StatusPreconditionFailed,
	"lease_expired":       http.StatusPreconditionFailed,
	"fenced":              http.StatusPreconditionFailed,
	"not_primary":         http.StatusMisdirectedRequest,
	"replica_unavailable": http.StatusFailedDependency,
	"too_large":           http.StatusRequestEntityTooLarge,
	"out_of_memory":       http.StatusInsufficientStorage,
	"down":                http.StatusServiceUnavailable,
	"epoch_required":      http.StatusBadRequest,
	"bad_ttl":             http.StatusBadRequest,
}

var labelErrors = map[string]error{
	"stale":               ErrStaleVersion,
	"stale_epoch":         ErrStaleEpoch,
	"lease_expired":       ErrLeaseExpired,
	"fenced":              ErrFenced,
	"not_primary":         ErrNotPrimary,
	"replica_unavailable": ErrReplicaUnavailable,
	"too_large":           ErrTooLarge,
	"out_of_memory":       ErrOutOfMemory,
	"down":                ErrNodeDown,
	"epoch_required":      ErrEpochRequired,
	"bad_ttl":             ErrBadTTL,
}

// writeError answers with the status for err and the X-Dcache-Error label.
func writeError(w http.ResponseWriter, err error) {
	label := errorLabel(err)
	code, ok := errorStatus[label]
	if !ok {
		code = http.StatusInternalServerError
	}
	w.Header().Set(errorHeader, label)
	http.Error(w, err.Error(), code)
}

// labelError maps an X-Dcache-Error label back to its sentinel error.
func labelError(label string) error {
	if err, ok := labelErrors[label]; ok {
		return err
	}
	return errors.New("dcache: " + label)
}
