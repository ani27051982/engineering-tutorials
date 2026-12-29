//go:build integration

// Package integration runs the ingestion API over real localhost HTTP
// (port 0), overloads it on purpose and checks status codes, headers,
// bodies, /metrics, /stats and the JSON logs. The edge limiter runs on a
// manual clock and the sink is paused to fill the pipeline, so nothing
// depends on how fast the machine is. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	bp "tutorials/system-design/messaging/back-pressure"
	"tutorials/system-design/messaging/back-pressure/internal/sim"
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
	svc   *bp.Service
	sink  *bp.Sink
	url   string
	clock *bp.ManualClock
	logs  *syncBuffer
}

func newEnv(t *testing.T, mutate func(*bp.ServiceConfig)) *env {
	t.Helper()
	e := &env{clock: bp.NewManualClock(bp.Epoch), logs: &syncBuffer{}}
	e.sink = bp.NewSink(bp.SinkConfig{Slots: 4, Base: 200 * time.Microsecond})
	cfg := bp.ServiceConfig{
		Pipeline: bp.PipelineConfig{EntryPolicy: bp.Block, EntryCapacity: 8, StageCapacity: 4,
			Limit: &bp.StaticLimit{N: 2}, Sink: e.sink, WriteTimeout: time.Minute},
		EdgeRate: 100, EdgeBurst: 50, SubmitWait: 500 * time.Millisecond,
		Clock: e.clock, Logger: slog.New(slog.NewJSONHandler(e.logs, nil)),
	}
	if mutate != nil {
		mutate(&cfg)
	}
	svc, err := bp.NewService(cfg)
	if err != nil {
		t.Fatal(err)
	}
	svc.Start()
	t.Cleanup(svc.Stop)
	srv := httptest.NewServer(svc.Handler())
	t.Cleanup(srv.Close)
	e.svc, e.url = svc, srv.URL
	return e
}

type answer struct {
	code       int
	body       bp.SubmitResponse
	retryAfter string
	requestID  string
}

func (e *env) post(t *testing.T, tenant, reqID string, keys ...string) answer {
	t.Helper()
	evs := make([]bp.Event, len(keys))
	for i, k := range keys {
		evs[i] = bp.Event{Key: k}
	}
	data, _ := json.Marshal(evs)
	req, _ := http.NewRequest(http.MethodPost, e.url+"/events", bytes.NewReader(data))
	req.Header.Set("X-Tenant", tenant)
	if reqID != "" {
		req.Header.Set("X-Request-Id", reqID)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	var a answer
	a.code, a.retryAfter, a.requestID = resp.StatusCode, resp.Header.Get("Retry-After"), resp.Header.Get("X-Request-Id")
	raw, _ := io.ReadAll(resp.Body)
	_ = json.Unmarshal(raw, &a.body)
	return a
}

func keys(prefix string, n int) []string {
	out := make([]string, n)
	for i := range out {
		out[i] = fmt.Sprintf("%s-%d", prefix, i)
	}
	return out
}

func (e *env) metrics(t *testing.T) string {
	t.Helper()
	resp, err := http.Get(e.url + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	return string(raw)
}

func (e *env) drain(t *testing.T) {
	t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := e.svc.Drain(ctx); err != nil {
		t.Fatal(err)
	}
}

func TestAcceptsOneEventOrABatch(t *testing.T) {
	e := newEnv(t, nil)
	resp, err := http.Post(e.url+"/events", "application/json", strings.NewReader(`{"tenant":"a","key":"order-1","payload":"x"}`))
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.StatusCode != http.StatusAccepted {
		t.Fatal(resp.StatusCode)
	}
	a := e.post(t, "a", "req-42", keys("k", 10)...)
	if a.code != http.StatusAccepted || a.body.Accepted != 10 || a.requestID != "req-42" || a.body.RequestID != "req-42" {
		t.Fatalf("%+v", a)
	}
	e.drain(t)
	m := e.metrics(t)
	if sim.SumMetricWhere(m, "pipeline_messages_total", `outcome="delivered"`) != 11 {
		t.Fatal(m)
	}
}

func TestBadRequests(t *testing.T) {
	e := newEnv(t, nil)
	for body, want := range map[string]int{`nope`: 400, `[]`: 400, `[{"key":1}]`: 400} {
		resp, _ := http.Post(e.url+"/events", "application/json", strings.NewReader(body))
		resp.Body.Close()
		if resp.StatusCode != want {
			t.Errorf("%s: %d, want %d", body, resp.StatusCode, want)
		}
	}
	if a := e.post(t, "a", "", keys("k", 51)...); a.code != http.StatusRequestEntityTooLarge {
		t.Fatalf("a batch over the burst can never pass: %+v", a)
	}
}

func TestNoisyTenantGets429WithRetryAfterAndOthersDoNot(t *testing.T) {
	e := newEnv(t, nil)
	if a := e.post(t, "noisy", "", keys("n", 50)...); a.code != http.StatusAccepted {
		t.Fatalf("%+v", a)
	}
	a := e.post(t, "noisy", "", keys("n", 10)...)
	if a.code != http.StatusTooManyRequests || a.retryAfter != "1" || a.body.Rejected != 10 || a.body.RetryAfterS != 1 {
		t.Fatalf("%+v", a)
	}
	if a := e.post(t, "quiet", "", keys("q", 10)...); a.code != http.StatusAccepted {
		t.Fatalf("another tenant was limited: %+v", a)
	}
	e.clock.Advance(100 * time.Millisecond) // 10 tokens at 100/s
	if a := e.post(t, "noisy", "", keys("n", 10)...); a.code != http.StatusAccepted {
		t.Fatalf("after the refill: %+v", a)
	}
	m := e.metrics(t)
	if sim.SumMetricWhere(m, "edge_events_total", `tenant="noisy",decision="limited"`) != 10 ||
		sim.SumMetricWhere(m, "pipeline_messages_total", `outcome="rate_limited"`) != 10 ||
		sim.SumMetricWhere(m, "http_requests_total", `code="429"`) != 1 {
		t.Fatal(m)
	}
}

func TestFullPipelineAnswers503AndNamesTheEventsToResend(t *testing.T) {
	e := newEnv(t, nil)
	e.sink.Pause()
	accepted := 0
	var a answer
	for i := 0; i < 60; i++ {
		a = e.post(t, "b", "", fmt.Sprintf("b-%d", i))
		if a.code != http.StatusAccepted {
			break
		}
		accepted++
	}
	// entry 8 + enrich 4 + sink queue 4 + 2 enrich workers + ingest 1 + writer 1 + 2 in flight
	if accepted != 22 || a.code != http.StatusServiceUnavailable || a.retryAfter != "1" {
		t.Fatalf("accepted %d, then %+v", accepted, a)
	}
	// A batch is taken in order up to the first event that finds no room.
	e.sink.Resume()
	e.drain(t)
	e.sink.Pause()
	big := e.post(t, "c", "", keys("c", 30)...)
	if big.code != http.StatusServiceUnavailable || big.body.Accepted != 22 || big.body.Rejected != 8 || big.body.FirstRejected != 22 {
		t.Fatalf("%+v", big)
	}
	m := e.metrics(t)
	for _, c := range []struct {
		name, filter string
		want         float64
	}{
		{"pipeline_queue_depth", `stage="entry"`, 8},
		{"pipeline_queue_depth", `stage="enrich"`, 4},
		{"pipeline_queue_depth", `stage="sink"`, 4},
		{"pipeline_queue_capacity", `stage="entry"`, 8},
		{"pipeline_credits_available", "", 0},
		{"sink_inflight", "", 2},
		{"sink_concurrency_limit", "", 2},
		{"pipeline_backlog", "", 22},
		{"pipeline_messages_total", `outcome="rejected_full"`, 9},
	} {
		if got := sim.SumMetricWhere(m, c.name, c.filter); got != c.want {
			t.Errorf("%s{%s} = %v, want %v", c.name, c.filter, got, c.want)
		}
	}
	e.sink.Resume()
	e.drain(t)
	if got := sim.SumMetricWhere(e.metrics(t), "pipeline_messages_total", `outcome="delivered"`); got != 44 {
		t.Fatalf("delivered %v, want 44 (nothing accepted is lost)", got)
	}
}

func TestDropOldestServiceReportsEvictions(t *testing.T) {
	e := newEnv(t, func(c *bp.ServiceConfig) { c.Pipeline.EntryPolicy = bp.DropOldest; c.EdgeRate = 0 })
	e.sink.Pause()
	for i := 0; i < 22; i++ {
		e.post(t, "a", "", fmt.Sprintf("a-%d", i))
		time.Sleep(2 * time.Millisecond) // let the stages pull, as a steady producer would
	}
	a := e.post(t, "a", "", keys("late", 5)...)
	if a.code != http.StatusAccepted || a.body.Accepted != 5 || a.body.Evicted != 5 {
		t.Fatalf("%+v", a)
	}
	// At least these 5; more only if the stages were slow to pull earlier.
	if got := sim.SumMetricWhere(e.metrics(t), "pipeline_messages_total", `outcome="dropped_oldest"`); got < 5 {
		t.Fatalf("dropped_oldest %v", got)
	}
}

func TestStatsHealthAndAdmin(t *testing.T) {
	e := newEnv(t, nil)
	resp, err := http.Post(e.url+"/admin/sink?slots=7&latency_ms=3", "", nil)
	if err != nil {
		t.Fatal(err)
	}
	var st bp.SinkStats
	_ = json.NewDecoder(resp.Body).Decode(&st)
	resp.Body.Close()
	if st.Slots != 7 || st.BaseMs != 3 {
		t.Fatalf("%+v", st)
	}
	resp, _ = http.Post(e.url+"/admin/sink?slots=0", "", nil)
	resp.Body.Close()
	if resp.StatusCode != http.StatusBadRequest {
		t.Fatal(resp.StatusCode)
	}
	resp, _ = http.Get(e.url + "/stats")
	var body struct {
		Pipeline bp.PipelineSnapshot `json:"pipeline"`
	}
	_ = json.NewDecoder(resp.Body).Decode(&body)
	resp.Body.Close()
	if body.Pipeline.EntryPolicy != "block" || body.Pipeline.EntryCapacity != 8 {
		t.Fatalf("%+v", body.Pipeline)
	}
	resp, _ = http.Get(e.url + "/health")
	raw, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	if resp.StatusCode != 200 || string(raw) != "ok\n" {
		t.Fatal(resp.StatusCode, string(raw))
	}
}

func TestEveryRequestIsLoggedAsJSONWithItsRequestID(t *testing.T) {
	e := newEnv(t, nil)
	e.post(t, "a", "trace-1", "k")
	e.post(t, "a", "", keys("k", 60)...) // 413
	var lines []map[string]any
	for _, l := range strings.Split(strings.TrimSpace(e.logs.String()), "\n") {
		var m map[string]any
		if err := json.Unmarshal([]byte(l), &m); err != nil {
			t.Fatalf("not JSON: %s", l)
		}
		lines = append(lines, m)
	}
	if len(lines) != 2 || lines[0]["request_id"] != "trace-1" || lines[0]["status"] != float64(202) ||
		lines[1]["request_id"] != "bp-00000001" || lines[1]["status"] != float64(413) {
		t.Fatalf("%v", lines)
	}
}

// raw posts body as it is and returns the status and the decoded answer.
func (e *env) raw(t *testing.T, tenant, reqID, body string) answer {
	t.Helper()
	req, _ := http.NewRequest(http.MethodPost, e.url+"/events", strings.NewReader(body))
	if tenant != "" {
		req.Header.Set("X-Tenant", tenant)
	}
	if reqID != "" {
		req.Header.Set("X-Request-Id", reqID)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	a := answer{code: resp.StatusCode, requestID: resp.Header.Get("X-Request-Id")}
	data, _ := io.ReadAll(resp.Body)
	if err := json.Unmarshal(data, &a.body); err != nil {
		t.Fatalf("answer is not JSON: %q", data)
	}
	return a
}

// Bug: any tenant name was kept for ever, whatever its length and
// characters, with a token bucket and metric series of its own.
func TestTenantNamesFromClientsAreBounded(t *testing.T) {
	e := newEnv(t, nil)
	for _, name := range []string{strings.Repeat("x", 65), "\xff\xfe", "two words", `a"b`, "(other)"} {
		if a := e.raw(t, name, "", `{"key":"k"}`); a.code != http.StatusBadRequest || a.body.Error == "" {
			t.Errorf("tenant %.20q: %+v, want 400", name, a)
		}
	}
	if a := e.raw(t, "", "", `{"tenant":"two words","key":"k"}`); a.code != http.StatusBadRequest {
		t.Errorf("a bad tenant in the body: %+v", a)
	}
	for i := 0; i < 1100; i++ {
		if a := e.raw(t, fmt.Sprintf("t%d", i), "", `{"key":"k"}`); a.code != http.StatusAccepted {
			t.Fatalf("tenant %d: %+v", i, a)
		}
	}
	m := e.metrics(t)
	if n := strings.Count(m, "\nedge_events_total{"); n != 1001 {
		t.Errorf("%d series of edge_events_total, want 1,000 tenants and (other)", n)
	}
	if got := sim.SumMetricWhere(m, "edge_events_total", `tenant="(other)"`); got != 100 {
		t.Errorf("%v events under (other), want 100", got)
	}
}

// Bug: an event could be as large as the whole body, so queues bounded in
// messages were not bounded in bytes; and a body over the limit was cut off
// and then called bad JSON.
func TestTooLargeEventsAndBodiesGet413(t *testing.T) {
	e := newEnv(t, func(c *bp.ServiceConfig) { c.MaxBatch = 10 })
	event := func(payload int) string { return `{"key":"k","payload":"` + strings.Repeat("x", payload) + `"}` }
	if a := e.raw(t, "a", "", event(bp.MaxEventBytes-1)); a.code != http.StatusAccepted {
		t.Errorf("an event of exactly the limit: %+v", a)
	}
	a := e.raw(t, "a", "", "["+event(1)+","+event(bp.MaxEventBytes)+"]")
	if a.code != http.StatusRequestEntityTooLarge || a.body.Accepted != 0 || !strings.Contains(a.body.Error, "event 1 too large") {
		t.Errorf("an event one byte over the limit: %+v", a)
	}
	a = e.raw(t, "a", "", "["+strings.Repeat(event(4000)+",", 10)+event(4000)+"]")
	if a.code != http.StatusRequestEntityTooLarge || !strings.Contains(a.body.Error, "body too large") {
		t.Errorf("a body over 10 x 4,096 bytes: %+v", a)
	}
	e.drain(t)
	if w := e.sink.Stats().Writes; w != 1 {
		t.Errorf("%d events written, want 1", w)
	}
}

// Bug: every event of a batch had a wait of its own, so a batch could keep
// its caller hanging for as many waits as it had events.
func TestOneRequestHasOneWaitForAllItsEvents(t *testing.T) {
	e := newEnv(t, func(c *bp.ServiceConfig) {
		c.SubmitWait = 200 * time.Millisecond
		c.Pipeline.Limit = &bp.StaticLimit{N: 1}
	})
	e.sink.SetBase(20 * time.Millisecond)
	// 21 events fit; the other 29 would need 580 ms, with room every 20 ms.
	a := e.post(t, "a", "", keys("k", 50)...)
	if a.code != http.StatusServiceUnavailable || a.body.Rejected == 0 || a.body.Accepted != a.body.FirstRejected {
		t.Fatalf("%+v, want 503 after one wait", a)
	}
	e.drain(t)
}

// Bug: the events a full pipeline refused had been paid for with the
// tenant's tokens, so the resend that the 503 asks for got a 429.
func TestRejectedEventsGetTheirTokensBack(t *testing.T) {
	e := newEnv(t, nil) // burst 50, and the clock stands still
	e.sink.Pause()
	if a := e.post(t, "a", "", keys("k", 30)...); a.code != http.StatusServiceUnavailable || a.body.Accepted != 22 {
		t.Fatalf("%+v", a)
	}
	e.sink.Resume()
	e.drain(t)
	if a := e.post(t, "a", "", keys("k", 28)...); a.code != http.StatusAccepted {
		t.Fatalf("22 of 50 tokens are used, 28 more events: %+v", a)
	}
	if a := e.post(t, "a", "", "one-more"); a.code != http.StatusTooManyRequests {
		t.Fatalf("the bucket is empty now: %+v", a)
	}
	if got := sim.SumMetricWhere(e.metrics(t), "edge_events_total", `decision="allowed"`); got != 50 {
		t.Fatalf("%v events allowed, want 50", got)
	}
}

// Bug: message ids counted from 1 in every process, so a sink that drops
// repeated ids would drop the first events after a restart.
func TestMessageIDsDoNotRepeatAfterARestart(t *testing.T) {
	seen := map[uint64]bool{}
	var mu sync.Mutex
	for process := 0; process < 2; process++ {
		e := newEnv(t, func(c *bp.ServiceConfig) {
			c.Pipeline.OnDelivered = func(m bp.Message, _ time.Duration) {
				mu.Lock()
				defer mu.Unlock()
				if seen[m.ID] {
					t.Errorf("message id %d was used before", m.ID)
				}
				seen[m.ID] = true
			}
		})
		e.post(t, "a", "", keys("k", 5)...)
		e.drain(t)
	}
}

func TestSpillServiceShowsItsDiskCapacity(t *testing.T) {
	dir := t.TempDir()
	e := newEnv(t, func(c *bp.ServiceConfig) {
		c.Pipeline.Spill, c.Pipeline.SpillDir, c.Pipeline.SpillCapacity = true, dir, 5
		c.EdgeRate = 0
	})
	e.sink.Pause()
	// The stages behind the entry pull while we post, so post until they and
	// the memory and the disk behind them are full.
	depth := 0.0
	for i := 0; i < 500 && depth != 5; i++ {
		e.post(t, "a", "", keys("k", 10)...)
		depth = sim.SumMetricWhere(e.metrics(t), "pipeline_queue_depth", `stage="spill_disk"`)
	}
	if got := sim.SumMetricWhere(e.metrics(t), "pipeline_queue_capacity", `stage="spill_disk"`); got != 5 || depth != 5 {
		t.Errorf("spill_disk: depth %v, capacity %v, want 5 and 5", depth, got)
	}
}

// Bug: values the sink ignores were answered with 200, and a request with
// one good and one bad value was answered 400 but changed half.
func TestAdminSinkChecksEveryValueBeforeItChangesAny(t *testing.T) {
	e := newEnv(t, nil)
	before := e.sink.Stats()
	for _, q := range []string{"latency_ms=NaN", "latency_ms=Inf", "latency_ms=1e300", "latency_ms=1e-9", "pause=maybe",
		"slots=3&latency_ms=-1", "slots=3&pause=yes", "slots=99999999999999999999"} {
		resp, err := http.Post(e.url+"/admin/sink?"+q, "", nil)
		if err != nil {
			t.Fatal(err)
		}
		resp.Body.Close()
		if resp.StatusCode != http.StatusBadRequest {
			t.Errorf("%s: %d, want 400", q, resp.StatusCode)
		}
		if got := e.sink.Stats(); got != before {
			t.Errorf("%s changed the sink: %+v", q, got)
		}
	}
	if got := sim.SumMetricWhere(e.metrics(t), "http_requests_total", `route="/admin/sink",code="400"`); got != 8 {
		t.Errorf("%v refused changes counted, want 8", got)
	}
}

func TestLongRequestIDsAreReplaced(t *testing.T) {
	e := newEnv(t, nil)
	if a := e.raw(t, "a", strings.Repeat("r", 65), `{"key":"k"}`); a.requestID != "bp-00000001" || a.body.RequestID != a.requestID {
		t.Fatalf("%+v", a)
	}
}

func TestRealLoadRunAddsUp(t *testing.T) {
	res, err := sim.RunHTTP(8, 1500)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}
