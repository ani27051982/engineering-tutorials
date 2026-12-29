// The HTTP service of the lesson: an ingestion API in front of the
// pipeline (ingest -> enrich -> slow sink). Back-pressure reaches the
// caller in two ways:
//
//   - POST /events answers 429 Too Many Requests with Retry-After when the
//     tenant's own token bucket at the edge is empty (one noisy tenant
//     cannot use up everyone's capacity, as long as the rates that tenants
//     are allowed add up to less than the sink can do: they all share one
//     entry queue);
//   - with the Block policy, POST /events waits up to SubmitWait in all for
//     room in the entry queue and answers 503 with Retry-After when there
//     is none, telling the caller exactly which events to send again.
//
// It also serves GET /metrics (Prometheus text: queue depth per stage,
// credits, the writer's concurrency limit), GET /stats (JSON), GET /health
// and POST /admin/sink to slow the fake sink down on purpose. There is no
// login: the service believes the tenant name a client sends, and anyone
// who can reach the port can use every route.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"bytes"
	"context"
	"crypto/rand"
	"encoding/binary"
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

// Partitions is the number of partitions keys are hashed into.
const Partitions = 64

// Limits on what one client can make the service keep in memory. The queues
// count events, so they only bound memory if one event has a bound too.
const (
	MaxEventBytes      = 4096 // key + payload of one event
	maxNameBytes       = 64   // tenant and request id
	maxTenantsInLabels = 1000 // tenants with their own edge_events_total series
)

// ServiceConfig configures NewService.
type ServiceConfig struct {
	Pipeline PipelineConfig
	// EdgeRate and EdgeBurst are each tenant's events per second and
	// largest burst at the edge; EdgeRate 0 turns the edge limit off.
	EdgeRate, EdgeBurst float64
	// SubmitWait is how long one request may wait for room in a Block
	// entry, for all its events together, before it is answered 503
	// (default 200 ms).
	SubmitWait time.Duration
	// MaxBatch is the most events one request may carry (default 500). The
	// body may have MaxBatch x MaxEventBytes bytes.
	MaxBatch int
	Clock    Clock
	// Logger gets one JSON line per request (default: discard).
	Logger *slog.Logger
}

// ServiceMetrics are the counters and histograms the service records.
// Queue depths, credits and the limit are gauges read at scrape time.
type ServiceMetrics struct {
	Registry *Registry
	Messages *CounterVec // pipeline_messages_total{outcome}
	Edge     *CounterVec // edge_events_total{tenant,decision}
	Requests *CounterVec // http_requests_total{route,code}
	Duration *Histogram  // http_request_duration_seconds
	E2E      *Histogram  // pipeline_e2e_latency_seconds
}

// Service is the HTTP service. Build it with NewService, then Start.
type Service struct {
	cfg      ServiceConfig
	clock    Clock
	pipe     *Pipeline
	edge     *TenantLimiter
	logger   *slog.Logger
	metrics  *ServiceMetrics
	reqSeq   atomic.Int64
	msgSeq   atomic.Uint64 // starts at a random number, see NewService
	partSeqs [Partitions]atomic.Uint64

	labelMu sync.Mutex
	labels  map[string]bool // tenants that have their own metric series
}

// Event is one event in a POST /events body.
type Event struct {
	Tenant  string `json:"tenant,omitempty"`
	Key     string `json:"key"`
	Payload string `json:"payload,omitempty"`
}

// SubmitResponse is the body of a POST /events answer.
type SubmitResponse struct {
	RequestID string `json:"request_id"`
	Accepted  int    `json:"accepted"`
	// Dropped were accepted by the API but lost by the entry policy
	// (drop newest, sample, spill full or a disk error). Evicted counts older queued
	// events that drop-oldest threw away to make room for these.
	Dropped int `json:"dropped"`
	Evicted int `json:"evicted"`
	// Rejected events were not taken at all; send events
	// [FirstRejected:] again after RetryAfterS seconds. A FirstRejected of
	// 0 is left out of the JSON: nothing was taken, send them all again.
	Rejected      int    `json:"rejected"`
	FirstRejected int    `json:"first_rejected,omitempty"`
	RetryAfterS   int    `json:"retry_after_s,omitempty"`
	Error         string `json:"error,omitempty"`
}

// NewService builds the service and its pipeline (not started).
func NewService(cfg ServiceConfig) (*Service, error) {
	if cfg.SubmitWait <= 0 {
		cfg.SubmitWait = 200 * time.Millisecond
	}
	if cfg.MaxBatch <= 0 {
		cfg.MaxBatch = 500
	}
	logger := cfg.Logger
	if logger == nil {
		logger = slog.New(slog.NewJSONHandler(io.Discard, nil))
	}
	clock := clockOrReal(cfg.Clock)
	cfg.Pipeline.Clock = clock
	reg := NewRegistry()
	m := &ServiceMetrics{
		Registry: reg,
		Messages: reg.NewCounterVec("pipeline_messages_total", "Events by outcome: accepted, delivered, dropped_newest, dropped_oldest, sampled, spill_full, disk_error, rejected_full (503), rate_limited (429).", "outcome"),
		Edge:     reg.NewCounterVec("edge_events_total", "Events at the edge rate limit by tenant and decision (allowed or limited; events the full pipeline then refused are not counted).", "tenant", "decision"),
		Requests: reg.NewCounterVec("http_requests_total", "Answers of POST /events, GET /stats and POST /admin/sink by route and status code.", "route", "code"),
		Duration: reg.NewHistogram("http_request_duration_seconds", "Time to answer POST /events (including any wait for room).", nil),
		E2E:      reg.NewHistogram("pipeline_e2e_latency_seconds", "Time from an event's arrival to its write in the sink.", DefaultLatencyBuckets),
	}
	userDelivered, userDropped := cfg.Pipeline.OnDelivered, cfg.Pipeline.OnDropped
	cfg.Pipeline.OnDelivered = func(msg Message, latency time.Duration) {
		m.Messages.Inc("delivered")
		m.E2E.Observe(latency.Seconds())
		if userDelivered != nil {
			userDelivered(msg, latency)
		}
	}
	cfg.Pipeline.OnDropped = func(msg Message, reason string) {
		m.Messages.Inc(reason)
		if userDropped != nil {
			userDropped(msg, reason)
		}
	}
	pipe, err := NewPipeline(cfg.Pipeline)
	if err != nil {
		return nil, err
	}
	s := &Service{cfg: cfg, clock: clock, pipe: pipe, logger: logger, metrics: m, labels: map[string]bool{}}
	// Message ids count up from a random 64-bit number. A sink uses them to
	// recognise a repeated write; counting from 1 in every process, it would
	// take the first events after a restart, or of another instance, for
	// repeats and throw them away.
	var seed [8]byte
	if _, err := rand.Read(seed[:]); err != nil {
		return nil, fmt.Errorf("message ids: %w", err)
	}
	s.msgSeq.Store(binary.BigEndian.Uint64(seed[:]))
	if cfg.EdgeRate > 0 {
		burst := cfg.EdgeBurst
		if burst <= 0 {
			burst = cfg.EdgeRate
		}
		s.edge = NewTenantLimiter(cfg.EdgeRate, burst, clock)
	}

	reg.NewGaugeFunc("pipeline_queue_depth", "Messages waiting in each queue (entry in memory, spill on disk, enrich, sink).", []string{"stage"}, func() map[string]float64 {
		snap := pipe.Snapshot()
		out := map[string]float64{
			JoinLabelValues("entry"):  float64(snap.EntryMemDepth),
			JoinLabelValues("enrich"): float64(snap.EnrichDepth),
			JoinLabelValues("sink"):   float64(snap.SinkQueueDepth),
		}
		if snap.EntryPolicy == "spill" {
			out[JoinLabelValues("spill_disk")] = float64(snap.SpillDiskDepth)
		}
		return out
	})
	reg.NewGaugeFunc("pipeline_queue_capacity", "Capacity of each queue.", []string{"stage"}, func() map[string]float64 {
		out := map[string]float64{
			JoinLabelValues("entry"):  float64(pipe.cfg.EntryCapacity),
			JoinLabelValues("enrich"): float64(pipe.cfg.StageCapacity),
			JoinLabelValues("sink"):   float64(pipe.cfg.StageCapacity),
		}
		if pipe.spill != nil {
			out[JoinLabelValues("spill_disk")] = float64(pipe.cfg.SpillCapacity)
		}
		return out
	})
	reg.NewGaugeFunc("pipeline_credits_available", "Credits the sink stage has granted the enrich stage and not used yet (request(n)).", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.credits.Available())}
	})
	reg.NewGaugeFunc("sink_concurrency_limit", "The writer's current concurrency limit (adaptive or static).", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.limiter.Current())}
	})
	reg.NewGaugeFunc("sink_inflight", "Writes in flight to the sink.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.limiter.Inflight())}
	})
	reg.NewGaugeFunc("sink_waiting", "Writes queued inside the sink behind its busy slots (part of sink_inflight).", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.sink.Stats().Waiting)}
	})
	reg.NewGaugeFunc("pipeline_backlog", "Messages accepted and not yet written or lost.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.Snapshot().Backlog())}
	})
	reg.NewGaugeFunc("pipeline_memory_bytes", "Messages held in memory x 1 KiB: an estimate, the real size of an event is not measured.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.Snapshot().MemoryBytes)}
	})
	reg.NewGaugeFunc("pipeline_write_retries", "Sink writes retried after a timeout (a counter, exposed as a gauge read from the pipeline).", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.retries.Load())}
	})
	return s, nil
}

// Start starts the pipeline.
func (s *Service) Start() { s.pipe.Start() }

// Stop stops the pipeline (queued messages are lost; call Drain first).
func (s *Service) Stop() { s.pipe.Stop() }

// Drain waits until every accepted message is written.
func (s *Service) Drain(ctx context.Context) error { return s.pipe.Drain(ctx) }

// Pipeline returns the pipeline.
func (s *Service) Pipeline() *Pipeline { return s.pipe }

// Metrics returns the metrics.
func (s *Service) Metrics() *ServiceMetrics { return s.metrics }

// Handler returns the HTTP handler.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /events", s.postEvents)
	mux.HandleFunc("GET /stats", func(w http.ResponseWriter, r *http.Request) {
		body := map[string]any{"pipeline": s.pipe.Snapshot()}
		if s.edge != nil {
			body["edge"] = s.edge.Counts()
		}
		writeJSON(w, http.StatusOK, body)
		s.metrics.Requests.Inc("/stats", "200")
	})
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = io.WriteString(w, "ok\n")
	})
	mux.HandleFunc("GET /metrics", func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		s.metrics.Registry.WritePrometheus(w)
	})
	mux.HandleFunc("POST /admin/sink", s.adminSink)
	return mux
}

func writeJSON(w http.ResponseWriter, code int, body any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(body)
}

// errTooLarge marks a body or an event over its size limit (413).
var errTooLarge = errors.New("too large")

// decodeEvents reads one event object or an array of them.
func decodeEvents(w http.ResponseWriter, r *http.Request, max int) ([]Event, error) {
	limit := int64(max) * MaxEventBytes
	data, err := io.ReadAll(http.MaxBytesReader(w, r.Body, limit))
	var over *http.MaxBytesError
	if errors.As(err, &over) {
		return nil, fmt.Errorf("body %w: at most %d bytes", errTooLarge, limit)
	}
	if err != nil {
		return nil, err
	}
	trimmed := bytes.TrimSpace(data)
	var events []Event
	switch {
	case bytes.HasPrefix(trimmed, []byte("[")):
		err = json.Unmarshal(data, &events)
	case bytes.HasPrefix(trimmed, []byte("{")):
		var e Event
		err = json.Unmarshal(data, &e)
		events = []Event{e}
	default:
		err = errors.New("body must be a JSON object or array of events")
	}
	if err != nil {
		return nil, err
	}
	if len(events) == 0 {
		return nil, errors.New("no events")
	}
	if len(events) > max {
		return nil, fmt.Errorf("%d events in one request, at most %d", len(events), max)
	}
	for i, e := range events {
		if n := len(e.Key) + len(e.Payload); n > MaxEventBytes {
			return nil, fmt.Errorf("event %d %w: key and payload have %d bytes, at most %d", i, errTooLarge, n, MaxEventBytes)
		}
	}
	return events, nil
}

// validName reports whether a tenant name or request id from a client is
// short and plain enough to be kept with every message, written to the log
// and used as a metric label.
func validName(s string) bool {
	if s == "" || len(s) > maxNameBytes {
		return false
	}
	for _, c := range []byte(s) {
		switch {
		case c >= 'a' && c <= 'z', c >= 'A' && c <= 'Z', c >= '0' && c <= '9',
			c == '-', c == '_', c == '.', c == ':':
		default:
			return false
		}
	}
	return true
}

// tenantLabel is the tenant as a metric label: its own name for the first
// maxTenantsInLabels tenants, OtherTenants for the rest, because a series
// once made stays in memory (and in Prometheus).
func (s *Service) tenantLabel(tenant string) string {
	s.labelMu.Lock()
	defer s.labelMu.Unlock()
	if !s.labels[tenant] {
		if len(s.labels) >= maxTenantsInLabels {
			return OtherTenants
		}
		s.labels[tenant] = true
	}
	return tenant
}

func (s *Service) postEvents(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	id := r.Header.Get("X-Request-Id")
	if !validName(id) {
		id = fmt.Sprintf("bp-%08d", s.reqSeq.Add(1))
	}
	w.Header().Set("X-Request-Id", id)
	resp := SubmitResponse{RequestID: id}
	code := http.StatusAccepted
	tenant := "" // for the log: empty until it is known to be a valid name
	var events []Event
	defer func() {
		d := time.Since(start)
		s.metrics.Requests.Inc("/events", strconv.Itoa(code))
		s.metrics.Duration.Observe(d.Seconds())
		s.logger.Info("request", "request_id", id, "route", "/events", "tenant", tenant, "events", len(events),
			"status", code, "accepted", resp.Accepted, "dropped", resp.Dropped, "evicted", resp.Evicted,
			"rejected", resp.Rejected, "duration_ms", float64(d.Microseconds())/1000)
	}()

	events, err := decodeEvents(w, r, s.cfg.MaxBatch)
	if err != nil {
		code = http.StatusBadRequest
		if errors.Is(err, errTooLarge) {
			code = http.StatusRequestEntityTooLarge
		}
		resp.Error = err.Error()
		writeJSON(w, code, resp)
		return
	}
	name := r.Header.Get("X-Tenant")
	if name == "" {
		name = events[0].Tenant
	}
	if name == "" {
		name = "default"
	}
	if !validName(name) {
		code = http.StatusBadRequest
		resp.Error = fmt.Sprintf("a tenant name has 1 to %d letters, digits, '-', '_', '.' or ':'", maxNameBytes)
		writeJSON(w, code, resp)
		return
	}
	tenant = name
	if s.edge != nil {
		if len(events) > s.edge.Burst() {
			code = http.StatusRequestEntityTooLarge
			resp.Error = fmt.Sprintf("%d events is more than the tenant's burst of %d; split the batch", len(events), s.edge.Burst())
			writeJSON(w, code, resp)
			return
		}
		ok, wait := s.edge.Allow(tenant, len(events))
		if !ok {
			s.metrics.Edge.Add(float64(len(events)), s.tenantLabel(tenant), "limited")
			s.metrics.Messages.Add(float64(len(events)), "rate_limited")
			code = http.StatusTooManyRequests
			resp.Rejected, resp.RetryAfterS = len(events), RetryAfterSeconds(wait)
			resp.Error = "tenant over its rate limit"
			w.Header().Set("Retry-After", strconv.Itoa(resp.RetryAfterS))
			writeJSON(w, code, resp)
			return
		}
	}

	// One deadline for the whole request: with a wait per event, a batch of
	// 500 could keep the caller hanging for 500 waits.
	ctx, cancel := context.WithTimeout(r.Context(), s.cfg.SubmitWait)
	defer cancel()
	now := s.clock.Now()
	for i, e := range events {
		p := PartitionFor(e.Key, Partitions)
		msg := Message{
			ID: s.msgSeq.Add(1), Tenant: tenant, Key: e.Key, Partition: p, Seq: s.partSeqs[p].Add(1),
			Created: now, Payload: e.Payload, RequestID: id,
		}
		switch res := s.pipe.Submit(ctx, msg, s.cfg.SubmitWait); res {
		case Accepted:
			resp.Accepted++
			s.metrics.Messages.Inc("accepted")
		case AcceptedDroppedOldest:
			resp.Accepted++
			resp.Evicted++
			s.metrics.Messages.Inc("accepted")
		case DroppedNewest, Sampled, DroppedDiskError:
			resp.Dropped++
		default: // Full: the Block entry is full and SubmitWait is over
			resp.Rejected = len(events) - i
			resp.FirstRejected = i
			resp.RetryAfterS = 1
			s.metrics.Messages.Add(float64(resp.Rejected), "rejected_full")
		}
		if resp.Rejected > 0 {
			break
		}
	}
	if s.edge != nil {
		s.edge.Refund(tenant, resp.Rejected)
		s.metrics.Edge.Add(float64(len(events)-resp.Rejected), s.tenantLabel(tenant), "allowed")
	}
	if resp.Rejected > 0 {
		code = http.StatusServiceUnavailable
		resp.Error = "pipeline full; send the rejected events again"
		w.Header().Set("Retry-After", strconv.Itoa(resp.RetryAfterS))
	}
	writeJSON(w, code, resp)
}

// adminSink changes the fake sink: ?slots=N&latency_ms=M&pause=true|false.
// It checks every value before it changes anything.
func (s *Service) adminSink(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	refuse := func(why string) {
		http.Error(w, why, http.StatusBadRequest)
		s.metrics.Requests.Inc("/admin/sink", "400")
	}
	slots, ms, pause := 0, 0.0, q.Get("pause")
	var err error
	if v := q.Get("slots"); v != "" {
		if slots, err = strconv.Atoi(v); err != nil || slots < 1 {
			refuse("slots must be a positive integer")
			return
		}
	}
	if v := q.Get("latency_ms"); v != "" {
		// Written so that NaN, which compares false with everything, fails.
		if ms, err = strconv.ParseFloat(v, 64); err != nil || !(ms >= 0.001 && ms <= 60000) {
			refuse("latency_ms must be a number from 0.001 to 60000")
			return
		}
	}
	if pause != "" && pause != "true" && pause != "false" {
		refuse("pause must be true or false")
		return
	}
	if slots > 0 {
		s.pipe.sink.SetSlots(slots)
	}
	if ms > 0 {
		s.pipe.sink.SetBase(time.Duration(ms * float64(time.Millisecond)))
	}
	switch pause {
	case "true":
		s.pipe.sink.Pause()
	case "false":
		s.pipe.sink.Resume()
	}
	st := s.pipe.sink.Stats()
	s.logger.Warn("sink changed", "slots", st.Slots, "base_ms", st.BaseMs, "paused", st.Paused)
	s.metrics.Requests.Inc("/admin/sink", "200")
	writeJSON(w, http.StatusOK, st)
}
