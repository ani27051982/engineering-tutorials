//go:build integration

// Package integration runs the scheduler (3 scheduler nodes, workers and
// the in-memory database) behind its HTTP API on real localhost HTTP
// (port 0) and checks every route: jobs, runs, cancellation, the
// dead-letter queue, workflows, the cron preview, idempotent creates, the
// admin crash and restart, JSON logs with request id and job id, and
// /metrics. It also runs a short version of the real load test. Nothing
// here asserts on wall-clock speed. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"context"
	"encoding/json"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	js "tutorials/system-design/full-systems/job-scheduler"
	"tutorials/system-design/full-systems/job-scheduler/internal/sim"
)

type syncBuffer struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuffer) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}

func (s *syncBuffer) String() string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.String()
}

type env struct {
	t     *testing.T
	url   string
	store *js.Store
	logs  *syncBuffer
}

func newEnv(t *testing.T) *env {
	t.Helper()
	logs := &syncBuffer{}
	logger := slog.New(slog.NewJSONHandler(logs, nil))
	store := js.NewStore(js.StoreConfig{Partitions: 8, Visibility: 500 * time.Millisecond, Seed: 1, Logger: logger,
		Backoff: js.Backoff{Base: 20 * time.Millisecond, Max: 100 * time.Millisecond, Factor: 2, Jitter: js.JitterFull}})
	cluster := js.NewCluster(js.ClusterConfig{Store: store, Nodes: 3, Workers: 4, Tick: 10 * time.Millisecond,
		LeaseTTL: 300 * time.Millisecond, Logger: logger})
	ctx, cancel := context.WithCancel(context.Background())
	cluster.Start(ctx)
	srv := httptest.NewServer(js.NewService(js.ServiceConfig{Store: store, Cluster: cluster, Logger: logger}).Handler())
	t.Cleanup(func() {
		srv.Close()
		cancel()
		cluster.Stop()
	})
	return &env{t: t, url: srv.URL, store: store, logs: logs}
}

func (e *env) do(method, path string, body any, hdr map[string]string) (int, http.Header, []byte) {
	e.t.Helper()
	var rd io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rd = bytes.NewReader(b)
	}
	req, _ := http.NewRequest(method, e.url+path, rd)
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, resp.Header, data
}

func (e *env) create(body map[string]any) js.JobResponse {
	e.t.Helper()
	code, _, data := e.do(http.MethodPost, "/v1/jobs", body, nil)
	if code != http.StatusCreated {
		e.t.Fatalf("create: %d %s", code, data)
	}
	var jr js.JobResponse
	_ = json.Unmarshal(data, &jr)
	return jr
}

func (e *env) runs(jobID string) []js.RunResponse {
	e.t.Helper()
	code, _, data := e.do(http.MethodGet, "/v1/jobs/"+jobID+"/runs", nil, nil)
	if code != http.StatusOK {
		e.t.Fatalf("runs: %d %s", code, data)
	}
	var out struct {
		Runs []js.RunResponse `json:"runs"`
	}
	_ = json.Unmarshal(data, &out)
	return out.Runs
}

func (e *env) waitRun(jobID, state string) js.RunResponse {
	e.t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		if rs := e.runs(jobID); len(rs) > 0 && rs[0].State == state {
			return rs[0]
		}
		time.Sleep(10 * time.Millisecond)
	}
	e.t.Fatalf("job %s: no run reached %s: %+v", jobID, state, e.runs(jobID))
	return js.RunResponse{}
}

func TestHealthAndMetrics(t *testing.T) {
	e := newEnv(t)
	if code, _, _ := e.do(http.MethodGet, "/health", nil, nil); code != http.StatusOK {
		t.Fatalf("/health %d", code)
	}
	jr := e.create(map[string]any{"tenant": "acme", "name": "now"})
	e.waitRun(jr.JobID, js.RunSucceeded)
	_, hdr, data := e.do(http.MethodGet, "/metrics", nil, nil)
	if !strings.HasPrefix(hdr.Get("Content-Type"), "text/plain") {
		t.Fatalf("content type %q", hdr.Get("Content-Type"))
	}
	text := string(data)
	for _, want := range []string{`runs_finished_total{state="succeeded"} 1`, `runs_started_total{tenant="acme"} 1`,
		"run_lateness_seconds_count 1", `http_requests_total{route="POST /v1/jobs",code="201"} 1`, "partitions_owned"} {
		if !strings.Contains(text, want) {
			t.Errorf("/metrics lacks %q", want)
		}
	}
}

func TestJobLifecycle(t *testing.T) {
	e := newEnv(t)
	jr := e.create(map[string]any{"tenant": "acme", "name": "every-second", "cron": "* * * * * *",
		"work": map[string]any{"duration_ms": 1}})
	if jr.Kind != "cron" || jr.NextFire == nil || jr.Concurrency != js.ConcurrencyForbid || jr.Priority != js.PriorityNormal {
		t.Fatalf("job %+v", jr)
	}
	e.waitRun(jr.JobID, js.RunSucceeded)
	code, _, data := e.do(http.MethodPost, "/v1/jobs/"+jr.JobID+"/pause", nil, nil)
	if code != http.StatusOK || !strings.Contains(string(data), `"paused": true`) {
		t.Fatalf("pause: %d %s", code, data)
	}
	time.Sleep(100 * time.Millisecond) // let a commit in flight land
	n := len(e.runs(jr.JobID))
	time.Sleep(1200 * time.Millisecond)
	if got := len(e.runs(jr.JobID)); got != n {
		t.Fatalf("a paused job fired: %d runs, then %d", n, got)
	}
	if code, _, _ := e.do(http.MethodPost, "/v1/jobs/"+jr.JobID+"/resume", nil, nil); code != http.StatusOK {
		t.Fatalf("resume %d", code)
	}
	deadline := time.Now().Add(5 * time.Second)
	for len(e.runs(jr.JobID)) == n && time.Now().Before(deadline) {
		time.Sleep(20 * time.Millisecond)
	}
	if len(e.runs(jr.JobID)) == n {
		t.Fatal("no run after resume")
	}
	if code, _, _ := e.do(http.MethodDelete, "/v1/jobs/"+jr.JobID, nil, nil); code != http.StatusOK {
		t.Fatalf("delete %d", code)
	}
	if code, _, _ := e.do(http.MethodGet, "/v1/jobs/job-999999", nil, nil); code != http.StatusNotFound {
		t.Fatalf("unknown job: %d", code)
	}
}

func TestIdempotentCreateAndValidation(t *testing.T) {
	e := newEnv(t)
	body := map[string]any{"tenant": "acme", "name": "once", "run_in_ms": 60000}
	hdr := map[string]string{"Idempotency-Key": "abc"}
	c1, _, d1 := e.do(http.MethodPost, "/v1/jobs", body, hdr)
	c2, h2, d2 := e.do(http.MethodPost, "/v1/jobs", body, hdr)
	var a, b js.JobResponse
	_ = json.Unmarshal(d1, &a)
	_ = json.Unmarshal(d2, &b)
	if c1 != http.StatusCreated || c2 != http.StatusOK || a.JobID != b.JobID || h2.Get("Idempotent-Replayed") != "true" {
		t.Fatalf("replay: %d %d %s %s", c1, c2, a.JobID, b.JobID)
	}
	for _, bad := range []map[string]any{
		{"tenant": "acme", "cron": "61 * * * *"},
		{"tenant": "acme", "cron": "0 2 * * *", "time_zone": "Nowhere/City"},
		{"tenant": "acme", "cron": "0 2 * * *", "priority": "urgent"},
		{"tenant": "acme", "cron": "0 2 * * *", "misfire": "maybe"},
		{"tenant": "acme", "cron": "0 2 * * *", "unknown_field": 1},
	} {
		if code, _, data := e.do(http.MethodPost, "/v1/jobs", bad, nil); code != http.StatusBadRequest {
			t.Errorf("%v: %d %s", bad, code, data)
		}
	}
}

func TestRetriesDeadLettersAndCancel(t *testing.T) {
	e := newEnv(t)
	flaky := e.create(map[string]any{"tenant": "acme", "name": "flaky", "max_attempts": 3, "work": map[string]any{"fail_attempts": 1}})
	poison := e.create(map[string]any{"tenant": "acme", "name": "poison", "max_attempts": 2, "work": map[string]any{"always_fail": true}})
	long := e.create(map[string]any{"tenant": "acme", "name": "long", "timeout_ms": 60000, "work": map[string]any{"duration_ms": 60000}})
	if r := e.waitRun(flaky.JobID, js.RunSucceeded); r.Attempt != 2 || r.LatenessMs == nil {
		t.Fatalf("flaky: %+v", r)
	}
	e.waitRun(poison.JobID, js.RunDead)
	_, _, data := e.do(http.MethodGet, "/v1/dlq", nil, nil)
	if !strings.Contains(string(data), poison.JobID) {
		t.Fatalf("dead-letter queue lacks %s: %s", poison.JobID, data)
	}
	r := e.waitRun(long.JobID, js.RunRunning)
	// A running run is asked to stop at its next heartbeat: 202 Accepted.
	if code, _, _ := e.do(http.MethodPost, "/v1/runs/"+r.RunID+"/cancel", nil, nil); code != http.StatusAccepted {
		t.Fatalf("cancel %d, want 202", code)
	}
	e.waitRun(long.JobID, js.RunCancelled)
	if code, _, _ := e.do(http.MethodPost, "/v1/runs/"+r.RunID+"/cancel", nil, nil); code != http.StatusConflict {
		t.Fatalf("second cancel %d, want 409", code)
	}
}

func TestWorkflowEndpoint(t *testing.T) {
	e := newEnv(t)
	jr := e.create(map[string]any{"tenant": "acme", "name": "etl", "workflow": []map[string]any{
		{"name": "extract"}, {"name": "load", "depends_on": []string{"extract"}}}})
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		rs := e.runs(jr.JobID)
		if len(rs) > 0 && rs[0].WorkflowRun != "" {
			_, _, data := e.do(http.MethodGet, "/v1/workflows/"+rs[0].WorkflowRun, nil, nil)
			var wf js.WorkflowRun
			_ = json.Unmarshal(data, &wf)
			if wf.State == js.RunSucceeded {
				if wf.Steps["load"].State != js.RunSucceeded {
					t.Fatalf("workflow %s", data)
				}
				return
			}
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatal("workflow did not finish")
}

func TestCronPreviewAcrossDST(t *testing.T) {
	e := newEnv(t)
	code, _, data := e.do(http.MethodGet, "/v1/cron/next?expr=30+2+*+*+*&tz=America/New_York&after=2026-03-07T12:00:00Z&n=2", nil, nil)
	if code != http.StatusOK {
		t.Fatalf("%d %s", code, data)
	}
	if !strings.Contains(string(data), `"utc": "2026-03-08T07:00:00Z"`) || !strings.Contains(string(data), "03:00:00 EDT") {
		t.Fatalf("the 02:30 job on spring-forward day should run at 03:00 EDT: %s", data)
	}
}

func TestAdminCrashMovesPartitions(t *testing.T) {
	e := newEnv(t)
	deadline := time.Now().Add(5 * time.Second)
	for len(e.store.Stats().OwnedByNode) < 3 && time.Now().Before(deadline) {
		time.Sleep(10 * time.Millisecond)
	}
	if code, _, _ := e.do(http.MethodPost, "/v1/admin/nodes/sched-1/crash", nil, nil); code != http.StatusOK {
		t.Fatalf("crash %d", code)
	}
	for time.Now().Before(deadline.Add(5 * time.Second)) {
		owned := e.store.Stats().OwnedByNode
		total := 0
		for _, n := range owned {
			total += n
		}
		if _, still := owned["sched-1"]; !still && total == 8 {
			if code, _, _ := e.do(http.MethodPost, "/v1/admin/nodes/sched-1/restart", nil, nil); code != http.StatusOK {
				t.Fatalf("restart %d", code)
			}
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("partitions did not move: %v", e.store.Stats().OwnedByNode)
}

func TestJSONLogsCarryRequestAndJobIDs(t *testing.T) {
	e := newEnv(t)
	code, hdr, data := e.do(http.MethodPost, "/v1/jobs", map[string]any{"tenant": "acme", "name": "logged"},
		map[string]string{js.HeaderRequestID: "req-test-1"})
	if code != http.StatusCreated || hdr.Get(js.HeaderRequestID) != "req-test-1" {
		t.Fatalf("%d %v", code, hdr)
	}
	var jr js.JobResponse
	_ = json.Unmarshal(data, &jr)
	e.waitRun(jr.JobID, js.RunSucceeded)
	found := false
	for _, line := range strings.Split(e.logs.String(), "\n") {
		if line == "" {
			continue
		}
		var m map[string]any
		if err := json.Unmarshal([]byte(line), &m); err != nil {
			t.Fatalf("log line is not JSON: %q", line)
		}
		if m["msg"] == "request" && m["request_id"] == "req-test-1" && m["job_id"] == jr.JobID && m["status"] == float64(201) {
			found = true
		}
	}
	if !found {
		t.Fatalf("no request log with request_id and job_id:\n%s", e.logs.String())
	}
	if !strings.Contains(e.logs.String(), `"msg":"run succeeded"`) {
		t.Fatal("no run log line")
	}
}

func TestShortRealLoadRun(t *testing.T) {
	cfg := sim.DefaultHTTPConfig()
	cfg.OneOff, cfg.Cron, cfg.CronSecs = 300, 3, 3
	r, err := sim.RunHTTP(cfg)
	if err != nil {
		t.Fatal(err)
	}
	if !r.OK() {
		t.Fatalf("problems: %v", r.Problems)
	}
}
