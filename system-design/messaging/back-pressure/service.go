// The HTTP service of the lesson: an ingestion API in front of the
// pipeline (ingest -> enrich -> slow sink). Back-pressure reaches the
// caller in two ways:
//
//   - POST /events answers 429 Too Many Requests with Retry-After when the
//     tenant's own token bucket at the edge is empty (one noisy tenant
//     cannot use up everyone's capacity);
//   - with the Block policy, POST /events waits up to SubmitWait for room
//     in the entry queue and answers 503 with Retry-After when there is
//     none, telling the caller exactly which events to send again.
//
// It also serves GET /metrics (Prometheus text: queue depth per stage,
// credits, the writer's concurrency limit), GET /stats (JSON), GET /health
// and POST /admin/sink to slow the fake sink down on purpose.
//
// Author: Animesh Kumar Dubey

package backpressure

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

// Partitions is the number of partitions keys are hashed into.
const Partitions = 64

// ServiceConfig configures NewService.
type ServiceConfig struct {
	Pipeline PipelineConfig
	// EdgeRate and EdgeBurst are each tenant's events per second and
	// largest burst at the edge; EdgeRate 0 turns the edge limit off.
	EdgeRate, EdgeBurst float64
	// SubmitWait is how long a Block entry waits for room per event
	// before the request is answered 503 (default 200 ms).
	SubmitWait time.Duration
	// MaxBatch is the most events one request may carry (default 500).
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
	msgSeq   atomic.Uint64
	partSeqs [Partitions]atomic.Uint64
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
	// (drop newest, sample, or spill full). Evicted counts older queued
	// events that drop-oldest threw away to make room for these.
	Dropped int `json:"dropped"`
	Evicted int `json:"evicted"`
	// Rejected events were not taken at all; send events
	// [FirstRejected:] again after RetryAfterS seconds.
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
		Messages: reg.NewCounterVec("pipeline_messages_total", "Events by outcome: accepted, delivered, dropped_newest, dropped_oldest, sampled, spill_full, rejected_full (503), rate_limited (429).", "outcome"),
		Edge:     reg.NewCounterVec("edge_events_total", "Events at the edge rate limit by tenant and decision (allowed or limited).", "tenant", "decision"),
		Requests: reg.NewCounterVec("http_requests_total", "HTTP responses by route and status code.", "route", "code"),
		Duration: reg.NewHistogram("http_request_duration_seconds", "Time to answer an HTTP request (including any wait for room).", nil),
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
	s := &Service{cfg: cfg, clock: clock, pipe: pipe, logger: logger, metrics: m}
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
		return map[string]float64{
			JoinLabelValues("entry"):  float64(pipe.cfg.EntryCapacity),
			JoinLabelValues("enrich"): float64(pipe.cfg.StageCapacity),
			JoinLabelValues("sink"):   float64(pipe.cfg.StageCapacity),
		}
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
	reg.NewGaugeFunc("sink_waiting", "Writes queued inside the sink behind its busy slots.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.sink.Stats().Waiting)}
	})
	reg.NewGaugeFunc("pipeline_backlog", "Messages accepted and not yet written or evicted.", nil, func() map[string]float64 {
		return map[string]float64{"": float64(pipe.Snapshot().Backlog())}
	})
	reg.NewGaugeFunc("pipeline_memory_bytes", "Estimated bytes of messages held in memory (1 KiB each).", nil, func() map[string]float64 {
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

// decodeEvents reads one event object or an array of them.
func decodeEvents(r io.Reader, max int) ([]Event, error) {
	data, err := io.ReadAll(io.LimitReader(r, int64(max)*4096+1))
	if err != nil {
		return nil, err
	}
	trimmed := strings.TrimSpace(string(data))
	var events []Event
	switch {
	case strings.HasPrefix(trimmed, "["):
		err = json.Unmarshal(data, &events)
	case strings.HasPrefix(trimmed, "{"):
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
	return events, nil
}

func (s *Service) postEvents(w http.ResponseWriter, r *http.Request) {
	start := time.Now()
	id := r.Header.Get("X-Request-Id")
	if id == "" {
		id = fmt.Sprintf("bp-%08d", s.reqSeq.Add(1))
	}
	w.Header().Set("X-Request-Id", id)
	resp := SubmitResponse{RequestID: id}
	code := http.StatusAccepted
	tenant := r.Header.Get("X-Tenant")
	var events []Event
	defer func() {
		d := time.Since(start)
		s.metrics.Requests.Inc("/events", strconv.Itoa(code))
		s.metrics.Duration.Observe(d.Seconds())
		s.logger.Info("request", "request_id", id, "route", "/events", "tenant", tenant, "events", len(events),
			"status", code, "accepted", resp.Accepted, "dropped", resp.Dropped, "evicted", resp.Evicted,
			"rejected", resp.Rejected, "duration_ms", float64(d.Microseconds())/1000)
	}()

	events, err := decodeEvents(r.Body, s.cfg.MaxBatch)
	if err != nil {
		code = http.StatusBadRequest
		resp.Error = err.Error()
		writeJSON(w, code, resp)
		return
	}
	if tenant == "" {
		tenant = events[0].Tenant
	}
	if tenant == "" {
		tenant = "default"
	}
	if s.edge != nil {
		if len(events) > s.edge.Burst() {
			code = http.StatusRequestEntityTooLarge
			resp.Error = fmt.Sprintf("%d events is more than the tenant's burst of %d; split the batch", len(events), s.edge.Burst())
			writeJSON(w, code, resp)
			return
		}
		ok, wait := s.edge.Allow(tenant, len(events))
		if !ok {
			s.metrics.Edge.Add(float64(len(events)), tenant, "limited")
			s.metrics.Messages.Add(float64(len(events)), "rate_limited")
			code = http.StatusTooManyRequests
			resp.Rejected, resp.RetryAfterS = len(events), RetryAfterSeconds(wait)
			resp.Error = "tenant over its rate limit"
			w.Header().Set("Retry-After", strconv.Itoa(resp.RetryAfterS))
			writeJSON(w, code, resp)
			return
		}
		s.metrics.Edge.Add(float64(len(events)), tenant, "allowed")
	}

	now := s.clock.Now()
	for i, e := range events {
		p := PartitionFor(e.Key, Partitions)
		msg := Message{
			ID: s.msgSeq.Add(1), Tenant: tenant, Key: e.Key, Partition: p, Seq: s.partSeqs[p].Add(1),
			Created: now, Payload: e.Payload, RequestID: id,
		}
		switch res := s.pipe.Submit(r.Context(), msg, s.cfg.SubmitWait); res {
		case Accepted:
			resp.Accepted++
			s.metrics.Messages.Inc("accepted")
		case AcceptedDroppedOldest:
			resp.Accepted++
			resp.Evicted++
			s.metrics.Messages.Inc("accepted")
		case DroppedNewest, Sampled:
			resp.Dropped++
		default: // Full: the Block entry stayed full for SubmitWait
			resp.Rejected = len(events) - i
			resp.FirstRejected = i
			resp.RetryAfterS = 1
			s.metrics.Messages.Add(float64(resp.Rejected), "rejected_full")
		}
		if resp.Rejected > 0 {
			break
		}
	}
	if resp.Rejected > 0 {
		code = http.StatusServiceUnavailable
		resp.Error = "pipeline full; send the rejected events again"
		w.Header().Set("Retry-After", strconv.Itoa(resp.RetryAfterS))
	}
	writeJSON(w, code, resp)
}

// adminSink changes the fake sink: ?slots=N&latency_ms=M&pause=true|false.
func (s *Service) adminSink(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	if v := q.Get("slots"); v != "" {
		n, err := strconv.Atoi(v)
		if err != nil || n < 1 {
			http.Error(w, "slots must be a positive integer", http.StatusBadRequest)
			return
		}
		s.pipe.sink.SetSlots(n)
	}
	if v := q.Get("latency_ms"); v != "" {
		ms, err := strconv.ParseFloat(v, 64)
		if err != nil || ms <= 0 {
			http.Error(w, "latency_ms must be a positive number", http.StatusBadRequest)
			return
		}
		s.pipe.sink.SetBase(time.Duration(ms * float64(time.Millisecond)))
	}
	switch q.Get("pause") {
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
