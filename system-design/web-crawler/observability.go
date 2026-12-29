// Observability of a crawl: the metrics a crawler exports, a request id
// carried from the coordinator to the fetcher (and sent as X-Request-Id),
// structured log lines, and a small status server with GET /metrics.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"log/slog"
	"net/http"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

// CrawlMetrics are the metrics Crawl records when Config.Metrics is set.
// One CrawlMetrics can serve several crawls in a row (the counters add up,
// the gauges show the crawl that is running).
type CrawlMetrics struct {
	Registry *Registry
	// Fetches counts page fetches by status class: 2xx, 3xx, 4xx, 5xx,
	// error (timeout, refused, DNS).
	Fetches *CounterVec
	// RobotsFetches counts robots.txt downloads, by status class.
	RobotsFetches *CounterVec
	// Skipped counts URLs found but not fetched, by reason.
	Skipped *CounterVec
	// Duplicates counts pages recognised as copies: exact, near, redirect.
	Duplicates *CounterVec
	// Bytes counts body bytes downloaded.
	Bytes *CounterVec
	// Retries counts URLs re-queued after 429, 503 or an error.
	Retries *CounterVec
	// FetchDuration is the time one fetch took (wall clock).
	FetchDuration *Histogram

	frontierURLs, frontierHosts, inFlight, seenURLs, running atomic.Int64
}

// NewCrawlMetrics registers the crawler metrics in a new registry.
func NewCrawlMetrics() *CrawlMetrics {
	r := NewRegistry()
	m := &CrawlMetrics{
		Registry:      r,
		Fetches:       r.NewCounterVec("crawler_fetches_total", "Page fetches by HTTP status class.", "status"),
		RobotsFetches: r.NewCounterVec("crawler_robots_fetches_total", "robots.txt fetches by HTTP status class.", "status"),
		Skipped:       r.NewCounterVec("crawler_urls_skipped_total", "URLs found but not fetched, by reason.", "reason"),
		Duplicates:    r.NewCounterVec("crawler_duplicates_total", "Fetched pages that were copies, by kind.", "kind"),
		Bytes:         r.NewCounterVec("crawler_bytes_downloaded_total", "Body bytes downloaded.", "kind"),
		Retries:       r.NewCounterVec("crawler_retries_total", "URLs re-queued after an overload answer or an error.", "status"),
		FetchDuration: r.NewHistogram("crawler_fetch_duration_seconds", "Time one fetch took.", nil),
	}
	// The sizes are copies the coordinator stores around every batch: the
	// frontier and the seen set belong to its goroutine.
	gauge := func(name, help string, v *atomic.Int64) {
		r.NewGaugeFunc(name, help, nil, func() map[string]float64 {
			return map[string]float64{JoinLabelValues(): float64(v.Load())}
		})
	}
	gauge("crawler_frontier_urls", "URLs waiting in the frontier.", &m.frontierURLs)
	gauge("crawler_frontier_hosts", "Hosts the frontier has seen.", &m.frontierHosts)
	gauge("crawler_in_flight_fetches", "Fetches in progress.", &m.inFlight)
	gauge("crawler_seen_urls", "Distinct URLs in the seen set.", &m.seenURLs)
	gauge("crawler_crawls_running", "Crawls in progress.", &m.running)
	return m
}

// StatusClass turns an HTTP status into the label used by the metrics.
func StatusClass(status int, err error) string {
	if err != nil || status == 0 {
		return "error"
	}
	return strconv.Itoa(status/100) + "xx"
}

type requestIDKey struct{}

// WithRequestID attaches a request id to ctx; HTTPFetcher sends it as the
// X-Request-Id header, so the site's logs and the crawler's logs can be
// joined on it.
func WithRequestID(ctx context.Context, id string) context.Context {
	return context.WithValue(ctx, requestIDKey{}, id)
}

// RequestID returns the id WithRequestID attached ("" if none).
func RequestID(ctx context.Context) string {
	id, _ := ctx.Value(requestIDKey{}).(string)
	return id
}

// NewRequestID returns a random 16-hex-digit id.
func NewRequestID() string {
	var b [8]byte
	_, _ = rand.Read(b[:])
	return hex.EncodeToString(b[:])
}

// StatusServer serves a crawler's status: GET /metrics (Prometheus text),
// GET /status (the last crawl's stats as JSON) and GET /healthz. Each
// request is logged as one JSON line with its request id.
type StatusServer struct {
	Metrics *CrawlMetrics
	Logger  *slog.Logger // nil: no request logs
	mu      sync.Mutex
	crawls  int
	last    *Stats
	http    *CounterVec
}

// NewStatusServer serves m.
func NewStatusServer(m *CrawlMetrics, logger *slog.Logger) *StatusServer {
	return &StatusServer{Metrics: m, Logger: logger,
		http: m.Registry.NewCounterVec("crawler_status_http_requests_total", "Requests to the status server.", "route", "code")}
}

// Record stores the stats of a finished crawl for GET /status.
func (s *StatusServer) Record(st Stats) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.crawls++
	s.last = &st
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

// maxRequestIDLen bounds the client's X-Request-Id, which goes into the log.
const maxRequestIDLen = 64

// ServeHTTP implements http.Handler.
func (s *StatusServer) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	id := r.Header.Get("X-Request-Id")
	if id == "" || len(id) > maxRequestIDLen {
		id = NewRequestID()
	}
	w.Header().Set("X-Request-Id", id)
	rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
	route := r.Method + " " + r.URL.Path
	switch {
	case r.Method != http.MethodGet:
		route = "other" // not the method: any token is one, and each new label lives for ever
		http.Error(rec, "method not allowed", http.StatusMethodNotAllowed)
	case r.URL.Path == "/metrics":
		rec.Header().Set("Content-Type", "text/plain; version=0.0.4; charset=utf-8")
		// Render first, then write: WritePrometheus holds a metric's lock
		// while it writes, so a slow reader would stop the crawl's counters.
		_, _ = rec.Write([]byte(s.Metrics.Registry.String()))
	case r.URL.Path == "/healthz":
		_, _ = rec.Write([]byte("ok\n"))
	case r.URL.Path == "/status":
		s.mu.Lock()
		body := map[string]any{"crawls_finished": s.crawls, "crawls_running": s.Metrics.running.Load(), "last": s.last}
		s.mu.Unlock()
		rec.Header().Set("Content-Type", "application/json")
		_ = json.NewEncoder(rec).Encode(body)
	default:
		route = "GET other"
		http.NotFound(rec, r)
	}
	s.http.Inc(route, strconv.Itoa(rec.status))
	if s.Logger != nil {
		s.Logger.Info("request", "request_id", id, "method", r.Method, "route", route, "status", rec.status,
			"duration_ms", float64(time.Since(start).Microseconds())/1000)
	}
}
