// The HTTP API of the scheduler (README "API design"). Every request gets a
// request id (X-Request-Id, generated if missing, echoed back) and one JSON
// log line with the route, status, latency and the job id it touched (not
// /health, /metrics and paths that match no route).
//
//	POST   /v1/jobs                  create a cron, one-off or workflow job (Idempotency-Key header)
//	GET    /v1/jobs/{id}             the definition and its next fire time
//	POST   /v1/jobs/{id}/pause       stop firing (version + 1)
//	POST   /v1/jobs/{id}/resume      fire again from now
//	DELETE /v1/jobs/{id}             remove from the schedule
//	GET    /v1/jobs/{id}/runs        run history, newest first (?limit=)
//	GET    /v1/runs/{id}             one run
//	POST   /v1/runs/{id}/cancel      cancel a waiting or running run
//	GET    /v1/workflows/{id}        a workflow run and its steps
//	GET    /v1/dlq                   the dead-letter queue
//	GET    /v1/cron/next             preview fire times (?expr=&tz=&after=&n=)
//	GET    /v1/audit                 exactly-once audit: effects per idempotency key, lateness percentiles
//	POST   /v1/admin/nodes/{id}/crash|restart   lesson only: kill or revive a scheduler node
//	GET    /health  GET /stats  GET /metrics
//
// Author: Animesh Kumar Dubey

package scheduler

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"sort"
	"strconv"
	"sync/atomic"
	"time"
)

// ServiceConfig configures the HTTP service.
type ServiceConfig struct {
	Store   *Store
	Cluster *Cluster // optional: enables the admin endpoints and node stats
	Logger  *slog.Logger
}

// Service serves the API.
type Service struct {
	store   *Store
	cluster *Cluster
	log     *slog.Logger
	metrics *Metrics
	reqSeq  atomic.Uint64
}

// NewService creates the service.
func NewService(cfg ServiceConfig) *Service {
	if cfg.Logger == nil {
		cfg.Logger = QuietLogger()
	}
	return &Service{store: cfg.Store, cluster: cfg.Cluster, log: cfg.Logger, metrics: cfg.Store.Metrics()}
}

// HeaderRequestID carries the request id.
const HeaderRequestID = "X-Request-Id"

// WorkRequest is the JSON form of WorkSpec.
type WorkRequest struct {
	DurationMs    int64 `json:"duration_ms"`
	FailAttempts  int   `json:"fail_attempts,omitempty"`
	CrashAttempts int   `json:"crash_attempts,omitempty"`
	AlwaysFail    bool  `json:"always_fail,omitempty"`
}

func (w WorkRequest) spec() WorkSpec {
	return WorkSpec{Duration: time.Duration(w.DurationMs) * time.Millisecond, FailAttempts: w.FailAttempts,
		CrashAttempts: w.CrashAttempts, AlwaysFail: w.AlwaysFail}
}

// StepRequest is one workflow step.
type StepRequest struct {
	Name      string      `json:"name"`
	DependsOn []string    `json:"depends_on,omitempty"`
	Work      WorkRequest `json:"work"`
}

// JobRequest is the body of POST /v1/jobs.
type JobRequest struct {
	Tenant      string        `json:"tenant"`
	Name        string        `json:"name"`
	Cron        string        `json:"cron,omitempty"`
	TimeZone    string        `json:"time_zone,omitempty"`
	RunAt       *time.Time    `json:"run_at,omitempty"`
	RunInMs     int64         `json:"run_in_ms,omitempty"`
	Priority    Priority      `json:"priority,omitempty"`
	MaxAttempts int           `json:"max_attempts,omitempty"`
	TimeoutMs   int64         `json:"timeout_ms,omitempty"`
	Concurrency string        `json:"concurrency,omitempty"`
	Misfire     string        `json:"misfire,omitempty"`
	WindowMs    int64         `json:"window_ms,omitempty"`
	Work        WorkRequest   `json:"work"`
	Workflow    []StepRequest `json:"workflow,omitempty"`
}

// maxMs is 100 years in milliseconds: far more than any job needs, and far
// less than the 292 years where time.Duration wraps round.
const maxMs = 100 * 365 * 24 * 3600 * 1000

// check refuses numbers that make no sense before they are converted.
func (r JobRequest) check() error {
	ms := map[string]int64{"run_in_ms": r.RunInMs, "timeout_ms": r.TimeoutMs, "window_ms": r.WindowMs,
		"work.duration_ms": r.Work.DurationMs}
	for _, st := range r.Workflow {
		ms["work.duration_ms of step "+st.Name] = st.Work.DurationMs
	}
	for field, v := range ms {
		if v < 0 || v > maxMs {
			return fmt.Errorf("%s must be between 0 and %d (100 years)", field, int64(maxMs))
		}
	}
	if r.MaxAttempts < 0 {
		return errors.New("max_attempts must not be negative")
	}
	if r.RunAt != nil && r.RunInMs > 0 {
		return errors.New("give run_at or run_in_ms, not both")
	}
	return nil
}

// Spec converts the request into a JobSpec (now resolves run_in_ms).
func (r JobRequest) Spec(now time.Time) JobSpec {
	s := JobSpec{Tenant: r.Tenant, Name: r.Name, Cron: r.Cron, TimeZone: r.TimeZone, Priority: r.Priority,
		MaxAttempts: r.MaxAttempts, Timeout: time.Duration(r.TimeoutMs) * time.Millisecond,
		Concurrency: r.Concurrency, Misfire: r.Misfire, Window: time.Duration(r.WindowMs) * time.Millisecond,
		Work: r.Work.spec()}
	switch {
	case r.RunAt != nil:
		s.RunAt = r.RunAt.UTC()
	case r.RunInMs > 0:
		s.RunAt = now.Add(time.Duration(r.RunInMs) * time.Millisecond)
	case r.Cron == "":
		s.RunAt = now // a one-off job with no time runs now
	}
	for _, st := range r.Workflow {
		s.Workflow = append(s.Workflow, StepSpec{Name: st.Name, DependsOn: st.DependsOn, Work: st.Work.spec()})
	}
	return s
}

// JobResponse is the JSON form of a job.
type JobResponse struct {
	JobID       string     `json:"job_id"`
	Tenant      string     `json:"tenant"`
	Name        string     `json:"name"`
	Kind        string     `json:"kind"`
	Cron        string     `json:"cron,omitempty"`
	TimeZone    string     `json:"time_zone,omitempty"`
	Priority    Priority   `json:"priority"`
	Concurrency string     `json:"concurrency"`
	Misfire     string     `json:"misfire"`
	WindowMs    int64      `json:"window_ms,omitempty"`
	Steps       []string   `json:"workflow_steps,omitempty"`
	Partition   int        `json:"partition"`
	Version     int64      `json:"version"`
	Paused      bool       `json:"paused"`
	Deleted     bool       `json:"deleted"`
	NextFire    *time.Time `json:"next_fire"`
	PlannedNext *time.Time `json:"planned_next,omitempty"`
	ActiveRuns  int        `json:"active_runs"`
}

func tp(t time.Time) *time.Time {
	if t.IsZero() {
		return nil
	}
	u := t.UTC()
	return &u
}

func jobResponse(v JobView) JobResponse {
	out := JobResponse{JobID: v.ID, Tenant: v.Spec.Tenant, Name: v.Spec.Name, Kind: v.Kind, Cron: v.Spec.Cron,
		TimeZone: v.Spec.TimeZone, Priority: v.Spec.Priority, Concurrency: v.Spec.Concurrency, Misfire: v.Spec.Misfire,
		WindowMs: v.Spec.Window.Milliseconds(), Partition: v.Partition, Version: v.Version, Paused: v.Paused,
		Deleted: v.Deleted, NextFire: tp(v.NextFire), PlannedNext: tp(v.PlannedNext), ActiveRuns: v.ActiveRuns}
	if !v.PlannedNext.IsZero() && v.PlannedNext.Equal(v.NextFire) {
		out.PlannedNext = nil
	}
	for _, st := range v.Spec.Workflow {
		out.Steps = append(out.Steps, st.Name)
	}
	return out
}

// RunResponse is the JSON form of a run.
type RunResponse struct {
	RunID       string     `json:"run_id"`
	JobID       string     `json:"job_id"`
	Tenant      string     `json:"tenant"`
	IdemKey     string     `json:"idempotency_key"`
	ScheduledAt time.Time  `json:"scheduled_at"`
	PlannedAt   time.Time  `json:"planned_at"`
	DueAt       time.Time  `json:"due_at"`
	State       string     `json:"state"`
	Reason      string     `json:"reason,omitempty"`
	Attempt     int        `json:"attempt"`
	MaxAttempts int        `json:"max_attempts"`
	CatchUp     bool       `json:"catch_up,omitempty"`
	FiredBy     string     `json:"fired_by"`
	FenceToken  uint64     `json:"fence_token"`
	FirstStart  *time.Time `json:"first_start,omitempty"`
	FinishedAt  *time.Time `json:"finished_at,omitempty"`
	LatenessMs  *float64   `json:"lateness_ms,omitempty"`
	WorkflowRun string     `json:"workflow_run,omitempty"`
	Step        string     `json:"step,omitempty"`
}

func runResponse(r Run) RunResponse {
	out := RunResponse{RunID: r.ID, JobID: r.JobID, Tenant: r.Tenant, IdemKey: r.IdemKey(), ScheduledAt: r.ScheduledAt.UTC(),
		PlannedAt: r.PlannedAt.UTC(), DueAt: r.DueAt.UTC(), State: r.State, Reason: r.Reason, Attempt: r.Attempt,
		MaxAttempts: r.MaxAttempts, CatchUp: r.CatchUp, FiredBy: r.FiredBy, FenceToken: r.FenceToken,
		FirstStart: tp(r.FirstStart), FinishedAt: tp(r.FinishedAt), WorkflowRun: r.WorkflowRun, Step: r.Step}
	if !r.FirstStart.IsZero() {
		ms := float64(r.Lateness().Microseconds()) / 1000
		out.LatenessMs = &ms
	}
	return out
}

// maxHeader bounds the request id and the idempotency key a client sends.
const maxHeader = 255

type reqInfo struct {
	id    string
	jobID string
	code  int // 0 until the status is written
}

type statusWriter struct {
	http.ResponseWriter
	info *reqInfo
}

func (w *statusWriter) WriteHeader(code int) {
	w.info.code = code
	w.ResponseWriter.WriteHeader(code)
}

type handlerFunc func(w http.ResponseWriter, r *http.Request, info *reqInfo)

// handle wraps a route with the request id, the metrics, the log line and an
// answer for a handler that panics.
func (s *Service) handle(pattern string, h handlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		info := &reqInfo{id: r.Header.Get(HeaderRequestID)}
		if info.id == "" || len(info.id) > maxHeader { // it is echoed and logged, so it is bounded
			info.id = fmt.Sprintf("req-%06d", s.reqSeq.Add(1))
		}
		w.Header().Set(HeaderRequestID, info.id)
		sw := &statusWriter{ResponseWriter: w, info: info}
		func() {
			defer func() {
				if p := recover(); p != nil {
					s.log.Error("handler panicked", "request_id", info.id, "route", pattern, "panic", fmt.Sprint(p))
					if info.code == 0 {
						writeErr(sw, http.StatusInternalServerError, errors.New("internal error"))
					}
				}
			}()
			h(sw, r, info)
		}()
		if info.code == 0 { // the handler wrote a body and no status
			info.code = http.StatusOK
		}
		took := time.Since(start)
		s.metrics.HTTPRequests.Inc(pattern, strconv.Itoa(info.code))
		s.metrics.HTTPLatency.Observe(took.Seconds())
		if pattern == "GET /metrics" || pattern == "GET /health" {
			return
		}
		s.log.Info("request", "request_id", info.id, "route", pattern, "path", r.URL.Path, "status", info.code,
			"job_id", info.jobID, "duration_ms", float64(took.Microseconds())/1000)
	}
}

// Handler returns the HTTP handler.
func (s *Service) Handler() http.Handler {
	mux := http.NewServeMux()
	route := func(pattern string, h handlerFunc) { mux.HandleFunc(pattern, s.handle(pattern, h)) }
	route("POST /v1/jobs", s.createJob)
	route("GET /v1/jobs/{id}", s.getJob)
	route("POST /v1/jobs/{id}/pause", s.changeJob(s.store.PauseJob))
	route("POST /v1/jobs/{id}/resume", s.changeJob(s.store.ResumeJob))
	route("DELETE /v1/jobs/{id}", s.changeJob(s.store.DeleteJob))
	route("GET /v1/jobs/{id}/runs", s.jobRuns)
	route("GET /v1/runs/{id}", s.getRun)
	route("POST /v1/runs/{id}/cancel", s.cancelRun)
	route("GET /v1/workflows/{id}", s.getWorkflow)
	route("GET /v1/dlq", s.deadLetters)
	route("GET /v1/cron/next", s.cronNext)
	route("GET /v1/audit", s.audit)
	route("POST /v1/admin/nodes/{id}/{action}", s.adminNode)
	route("GET /health", func(w http.ResponseWriter, _ *http.Request, _ *reqInfo) {
		writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
	})
	route("GET /stats", s.stats)
	route("GET /metrics", func(w http.ResponseWriter, _ *http.Request, _ *reqInfo) {
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		s.metrics.Registry.WritePrometheus(w)
	})
	return mux
}

func writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	enc := json.NewEncoder(w)
	enc.SetIndent("", "  ")
	_ = enc.Encode(v)
}

func writeErr(w http.ResponseWriter, code int, err error) {
	writeJSON(w, code, map[string]string{"error": err.Error()})
}

func storeErr(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrNotFound):
		writeErr(w, http.StatusNotFound, err)
	case errors.Is(err, ErrUnavailable):
		writeErr(w, http.StatusServiceUnavailable, err)
	case errors.Is(err, ErrNotCancellable):
		writeErr(w, http.StatusConflict, err)
	case errors.Is(err, ErrKeyReused):
		writeErr(w, http.StatusUnprocessableEntity, err)
	default:
		writeErr(w, http.StatusBadRequest, err)
	}
}

// readJob decodes the body: one JSON object of at most 1 MiB, nothing after it.
func readJob(w http.ResponseWriter, r *http.Request) (JobRequest, error) {
	var req *JobRequest
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20))
	dec.DisallowUnknownFields()
	if err := dec.Decode(&req); err != nil {
		return JobRequest{}, fmt.Errorf("bad JSON: %w", err)
	}
	if req == nil {
		return JobRequest{}, errors.New("bad JSON: null is not a job")
	}
	switch _, err := dec.Token(); {
	case err == nil:
		return JobRequest{}, errors.New("bad JSON: text after the job")
	case err != io.EOF:
		return JobRequest{}, fmt.Errorf("bad JSON: %w", err)
	}
	return *req, req.check()
}

func (s *Service) createJob(w http.ResponseWriter, r *http.Request, info *reqInfo) {
	req, err := readJob(w, r)
	if err != nil {
		code := http.StatusBadRequest
		if tooLarge := new(http.MaxBytesError); errors.As(err, &tooLarge) {
			code = http.StatusRequestEntityTooLarge
		}
		writeErr(w, code, err)
		return
	}
	key := r.Header.Get("Idempotency-Key")
	if len(key) > maxHeader {
		writeErr(w, http.StatusBadRequest, fmt.Errorf("Idempotency-Key is longer than %d bytes", maxHeader))
		return
	}
	v, created, err := s.store.CreateJobFrom(req.Spec(s.store.Now()), key, req)
	if err != nil {
		storeErr(w, err)
		return
	}
	info.jobID = v.ID
	code := http.StatusCreated
	if !created {
		code = http.StatusOK
		w.Header().Set("Idempotent-Replayed", "true")
	}
	w.Header().Set("Location", "/v1/jobs/"+v.ID)
	writeJSON(w, code, jobResponse(v))
}

func (s *Service) getJob(w http.ResponseWriter, r *http.Request, info *reqInfo) {
	info.jobID = r.PathValue("id")
	v, err := s.store.GetJob(info.jobID)
	if err != nil {
		storeErr(w, err)
		return
	}
	writeJSON(w, http.StatusOK, jobResponse(v))
}

func (s *Service) changeJob(fn func(string) (JobView, error)) handlerFunc {
	return func(w http.ResponseWriter, r *http.Request, info *reqInfo) {
		info.jobID = r.PathValue("id")
		v, err := fn(info.jobID)
		if err != nil {
			storeErr(w, err)
			return
		}
		writeJSON(w, http.StatusOK, jobResponse(v))
	}
}

// countParam reads a count from the query: def if it is missing or not a
// positive number, and never more than most.
func countParam(r *http.Request, name string, def, most int) int {
	n, _ := strconv.Atoi(r.URL.Query().Get(name))
	if n <= 0 {
		return def
	}
	return min(n, most)
}

func (s *Service) jobRuns(w http.ResponseWriter, r *http.Request, info *reqInfo) {
	info.jobID = r.PathValue("id")
	runs, err := s.store.JobRuns(info.jobID, countParam(r, "limit", 50, maxHistory))
	if err != nil {
		storeErr(w, err)
		return
	}
	out := make([]RunResponse, 0, len(runs))
	for _, run := range runs {
		out = append(out, runResponse(run))
	}
	writeJSON(w, http.StatusOK, map[string]any{"job_id": info.jobID, "runs": out})
}

func (s *Service) getRun(w http.ResponseWriter, r *http.Request, info *reqInfo) {
	run, err := s.store.GetRun(r.PathValue("id"))
	if err != nil {
		storeErr(w, err)
		return
	}
	info.jobID = run.JobID
	writeJSON(w, http.StatusOK, runResponse(run))
}

func (s *Service) cancelRun(w http.ResponseWriter, r *http.Request, info *reqInfo) {
	run, err := s.store.CancelRun(r.PathValue("id"))
	info.jobID = run.JobID
	if err != nil {
		storeErr(w, err)
		return
	}
	writeJSON(w, http.StatusAccepted, runResponse(run))
}

func (s *Service) getWorkflow(w http.ResponseWriter, r *http.Request, info *reqInfo) {
	wf, err := s.store.GetWorkflow(r.PathValue("id"))
	if err != nil {
		storeErr(w, err)
		return
	}
	info.jobID = wf.JobID
	writeJSON(w, http.StatusOK, wf)
}

func (s *Service) deadLetters(w http.ResponseWriter, _ *http.Request, _ *reqInfo) {
	out := []RunResponse{}
	for _, r := range s.store.DeadLetters() {
		out = append(out, runResponse(r))
	}
	writeJSON(w, http.StatusOK, map[string]any{"dead_letters": out})
}

func (s *Service) cronNext(w http.ResponseWriter, r *http.Request, _ *reqInfo) {
	q := r.URL.Query()
	sched, err := ParseCron(q.Get("expr"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, err)
		return
	}
	loc, err := LoadZone(q.Get("tz"))
	if err != nil {
		writeErr(w, http.StatusBadRequest, err)
		return
	}
	after := s.store.Now()
	if a := q.Get("after"); a != "" {
		if after, err = time.Parse(time.RFC3339, a); err != nil {
			writeErr(w, http.StatusBadRequest, err)
			return
		}
	}
	n := countParam(r, "n", 5, 100)
	type fire struct {
		UTC   string `json:"utc"`
		Local string `json:"local"`
	}
	out := []fire{}
	t := after
	for len(out) < n {
		t = sched.Next(t, loc)
		if t.IsZero() {
			break
		}
		out = append(out, fire{UTC: t.UTC().Format(time.RFC3339), Local: t.In(loc).Format("2006-01-02 15:04:05 MST")})
	}
	writeJSON(w, http.StatusOK, map[string]any{"expr": sched.String(), "time_zone": loc.String(), "next": out})
}

// Audit is the exactly-once report of GET /v1/audit.
type Audit struct {
	EffectKeys      int            `json:"effect_keys"`
	AppliedOnce     int            `json:"applied_once"`
	AppliedTwice    int            `json:"applied_more_than_once"`
	RunsByState     map[string]int `json:"runs_by_state"`
	DeadLetters     int            `json:"dead_letters"`
	LatenessP50Ms   float64        `json:"lateness_p50_ms"`
	LatenessP95Ms   float64        `json:"lateness_p95_ms"`
	LatenessP99Ms   float64        `json:"lateness_p99_ms"`
	LatenessSamples uint64         `json:"lateness_samples"`
}

func (s *Service) audit(w http.ResponseWriter, _ *http.Request, _ *reqInfo) {
	a := Audit{}
	a.EffectKeys, a.AppliedOnce, a.AppliedTwice = s.store.EffectAudit()
	st := s.store.Stats()
	a.RunsByState, a.DeadLetters = st.RunsByState, st.DeadLetters
	h := s.metrics.Lateness
	a.LatenessSamples = h.Count()
	a.LatenessP50Ms, a.LatenessP95Ms, a.LatenessP99Ms = h.Quantile(0.5)*1000, h.Quantile(0.95)*1000, h.Quantile(0.99)*1000
	writeJSON(w, http.StatusOK, a)
}

func (s *Service) adminNode(w http.ResponseWriter, r *http.Request, _ *reqInfo) {
	if s.cluster == nil {
		writeErr(w, http.StatusNotFound, errors.New("no cluster attached"))
		return
	}
	n := s.cluster.Node(r.PathValue("id"))
	if n == nil {
		writeErr(w, http.StatusNotFound, ErrNotFound)
		return
	}
	switch r.PathValue("action") {
	case "crash":
		n.Crash()
	case "restart":
		n.Restart()
	default:
		writeErr(w, http.StatusBadRequest, errors.New("action must be crash or restart"))
		return
	}
	writeJSON(w, http.StatusOK, map[string]any{"node": n.ID(), "down": n.Down()})
}

func (s *Service) stats(w http.ResponseWriter, _ *http.Request, _ *reqInfo) {
	st := s.store.Stats()
	out := map[string]any{"store": st}
	if s.cluster != nil {
		nodes := map[string]any{}
		for _, n := range s.cluster.Nodes() {
			nodes[n.ID()] = map[string]any{"down": n.Down(), "owned": n.Owned(), "stats": n.Stats()}
		}
		out["nodes"] = nodes
	}
	keys := make([]string, 0, len(st.OwnedByNode))
	for k := range st.OwnedByNode {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	out["owners"] = keys
	writeJSON(w, http.StatusOK, out)
}
