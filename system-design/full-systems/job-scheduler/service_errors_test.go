// Error paths of the HTTP API: bad JSON, unknown jobs and runs, a finished
// run that cannot be cancelled, a database that is down, bad cron previews
// and the admin endpoints with and without a cluster.
//
// Author: Animesh Kumar Dubey
package scheduler

import (
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

type svcEnv struct {
	t   *testing.T
	s   *Store
	url string
}

func newSvc(t *testing.T, cluster bool) (*svcEnv, *ManualClock) {
	t.Helper()
	s, clock := newTestStore(StoreConfig{})
	cfg := ServiceConfig{Store: s}
	if cluster {
		cfg.Cluster = NewCluster(ClusterConfig{Store: s, Nodes: 2, Workers: 1, Tick: time.Hour, LeaseTTL: time.Second})
	}
	ts := httptest.NewServer(NewService(cfg).Handler())
	t.Cleanup(ts.Close)
	return &svcEnv{t: t, s: s, url: ts.URL}, clock
}

func (e *svcEnv) want(code int, method, path, body, contains string) string {
	e.t.Helper()
	var rd io.Reader
	if body != "" {
		rd = strings.NewReader(body)
	}
	req, _ := http.NewRequest(method, e.url+path, rd)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	if resp.StatusCode != code || !strings.Contains(string(b), contains) {
		e.t.Errorf("%s %s = %d %s, want %d containing %q", method, path, resp.StatusCode, b, code, contains)
	}
	return string(b)
}

func TestServiceErrorPaths(t *testing.T) {
	e, clock := newSvc(t, false)
	e.want(400, "POST", "/v1/jobs", `{`, "bad JSON")
	e.want(400, "POST", "/v1/jobs", `{"tenant":"a","name":"x","bogus":1}`, "bad JSON")
	e.want(400, "POST", "/v1/jobs", `{"tenant":"a","name":"x","cron":"not a cron","work":{}}`, "error")
	e.want(201, "POST", "/v1/jobs", `{"tenant":"a","name":"at","run_at":"2030-01-02T03:04:05+01:00","work":{}}`, `"next_fire": "2030-01-02T02:04:05Z"`)
	for _, p := range []string{"/v1/jobs/nope", "/v1/jobs/nope/runs", "/v1/runs/nope", "/v1/workflows/nope"} {
		e.want(404, "GET", p, "", "error")
	}
	for _, p := range []string{"/v1/jobs/nope/pause", "/v1/jobs/nope/resume", "/v1/runs/nope/cancel"} {
		e.want(404, "POST", p, "", "error")
	}
	e.want(404, "DELETE", "/v1/jobs/nope", "", "error")

	// A finished run cannot be cancelled (409); the run list takes a limit.
	v := mustCreate(t, e.s, JobSpec{RunAt: t0})
	clock.Set(t0)
	fireOnce(t, e.s, "a")
	l := lease(t, e.s)
	if err := e.s.Complete(l.RunID, l.Token, OutcomeOK, "", time.Second); err != nil {
		t.Fatal(err)
	}
	e.want(409, "POST", "/v1/runs/"+l.RunID+"/cancel", "", "run already finished")
	e.want(200, "GET", "/v1/jobs/"+v.ID+"/runs?limit=1000", "", l.RunID)
	e.want(200, "GET", "/v1/audit", "", `"applied_more_than_once": 0`)

	// cron previews
	e.want(400, "GET", "/v1/cron/next?expr=bad", "", "error")
	e.want(400, "GET", "/v1/cron/next?expr=0+*+*+*+*&tz=Mars/Base", "", "error")
	e.want(400, "GET", "/v1/cron/next?expr=0+*+*+*+*&after=yesterday", "", "error")
	for query, want := range map[string]int{"": 5, "&n=0": 5, "&n=7": 7, "&n=1000": 100} {
		if out := e.want(200, "GET", "/v1/cron/next?expr=0+*+*+*+*"+query, "", `"next"`); strings.Count(out, `"utc"`) != want {
			t.Errorf("%q returned %d times, want %d", query, strings.Count(out, `"utc"`), want)
		}
	}
	e.want(200, "GET", "/v1/cron/next?expr=0+0+30+2+*", "", `"next": []`)

	// The database is down: 503.
	e.s.SetAvailable(false)
	e.want(503, "GET", "/v1/jobs/"+v.ID, "", "database unavailable")
	e.s.SetAvailable(true)

	// No cluster: the admin endpoint says so.
	e.want(404, "POST", "/v1/admin/nodes/sched-1/crash", "", "no cluster attached")
}

func TestServiceAdminNodes(t *testing.T) {
	e, _ := newSvc(t, true)
	e.want(404, "POST", "/v1/admin/nodes/sched-9/crash", "", "error")
	e.want(400, "POST", "/v1/admin/nodes/sched-1/explode", "", "action must be crash or restart")
	e.want(200, "POST", "/v1/admin/nodes/sched-1/crash", "", `"down": true`)
	e.want(200, "POST", "/v1/admin/nodes/sched-1/restart", "", `"down": false`)
	e.want(200, "GET", "/stats", "", "sched-1")
}

func TestBadNumbersAndBodiesAreRefused(t *testing.T) {
	e, _ := newSvc(t, false)
	for _, body := range []string{
		`{"run_in_ms":10000000000000}`, // 317 years: as nanoseconds it wraps round into the past
		`{"run_in_ms":-5}`,
		`{"cron":"0 0 * * *","window_ms":18446744074709}`, // 584 years, wraps round to 999 ms
		`{"timeout_ms":18446744074709}`,
		`{"timeout_ms":-1}`,
		`{"work":{"duration_ms":-1}}`,
		`{"workflow":[{"name":"a","work":{"duration_ms":18446744074709}}]}`,
		`{"max_attempts":-1}`,
		`{"run_at":"2030-01-01T00:00:00Z","run_in_ms":5}`,
	} {
		e.want(400, "POST", "/v1/jobs", body, "error")
	}
	e.want(400, "POST", "/v1/jobs", `{"tenant":"a"} trailing garbage`, "bad JSON")
	e.want(400, "POST", "/v1/jobs", `{"tenant":"a"}{"tenant":"b"}`, "bad JSON")
	e.want(400, "POST", "/v1/jobs", `null`, "bad JSON")
	e.want(413, "POST", "/v1/jobs", `{"name":"`+strings.Repeat("x", 1<<20)+`"}`, "error")
	e.want(201, "POST", "/v1/jobs", "{\"tenant\":\"a\"}\n", "job_id")
}

func TestRunListLimit(t *testing.T) {
	e, clock := newSvc(t, false)
	job := mustCreate(t, e.s, JobSpec{Cron: "* * * * * *", Concurrency: ConcurrencyAllow})
	n := NewNode(NodeConfig{ID: "a", Store: e.s})
	for i := 0; i < 230; i++ {
		clock.Advance(time.Second)
		n.Tick()
	}
	for query, want := range map[string]int{"": 50, "?limit=0": 50, "?limit=7": 7, "?limit=200": 200, "?limit=1000": 200} {
		out := e.want(200, "GET", "/v1/jobs/"+job.ID+"/runs"+query, "", "runs")
		if got := strings.Count(out, `"run_id"`); got != want {
			t.Errorf("runs%s returned %d runs, want %d", query, got, want)
		}
	}
}

func (e *svcEnv) post(path, body string, hdr map[string]string) (int, http.Header, string) {
	e.t.Helper()
	req, _ := http.NewRequest("POST", e.url+path, strings.NewReader(body))
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, resp.Header, string(b)
}

func TestIdempotencyKeyBelongsToOneRequest(t *testing.T) {
	e, clock := newSvc(t, false)
	key := map[string]string{"Idempotency-Key": "k1"}
	if code, _, body := e.post("/v1/jobs", `{"tenant":"acme","name":"one","run_in_ms":5000}`, key); code != 201 {
		t.Fatalf("create: %d %s", code, body)
	}
	clock.Advance(3 * time.Second) // run_in_ms now means another time, but it is the same request
	if code, hdr, body := e.post("/v1/jobs", `{"name":"one", "tenant":"acme", "run_in_ms":5000}`, key); code != 200 || hdr.Get("Idempotent-Replayed") != "true" {
		t.Errorf("replay: %d %s", code, body)
	}
	if code, _, body := e.post("/v1/jobs", `{"tenant":"acme","name":"two","run_in_ms":5000}`, key); code != 422 || !strings.Contains(body, "Idempotency-Key") {
		t.Errorf("the same key with another job: %d %s, want 422", code, body)
	}
	if code, _, _ := e.post("/v1/jobs", `{"tenant":"acme"}`, map[string]string{"Idempotency-Key": strings.Repeat("k", 300)}); code != 400 {
		t.Errorf("a key of 300 bytes: %d, want 400", code)
	}
}

func TestALongRequestIDIsReplaced(t *testing.T) {
	e, _ := newSvc(t, false)
	_, hdr, _ := e.post("/v1/jobs", `{}`, map[string]string{HeaderRequestID: strings.Repeat("r", 10000)})
	if got := hdr.Get(HeaderRequestID); !strings.HasPrefix(got, "req-") {
		t.Errorf("a request id of 10,000 bytes was echoed (%d bytes)", len(got))
	}
	_, hdr, _ = e.post("/v1/jobs", `{}`, map[string]string{HeaderRequestID: "mine"})
	if got := hdr.Get(HeaderRequestID); got != "mine" {
		t.Errorf("request id %q, want mine", got)
	}
}

func TestAPanicIsAnsweredAndLogged(t *testing.T) {
	var logs strings.Builder
	s, _ := newTestStore(StoreConfig{})
	svc := NewService(ServiceConfig{Store: s, Logger: slog.New(slog.NewJSONHandler(&logs, nil))})
	h := svc.handle("GET /boom", func(http.ResponseWriter, *http.Request, *reqInfo) { panic("boom") })
	rec := httptest.NewRecorder()
	h(rec, httptest.NewRequest("GET", "/boom", nil))
	if rec.Code != 500 || !strings.Contains(rec.Body.String(), `"error": "internal error"`) {
		t.Errorf("answer %d %s", rec.Code, rec.Body)
	}
	if !strings.Contains(logs.String(), `"panic":"boom"`) || s.Metrics().HTTPRequests.Value("GET /boom", "500") != 1 {
		t.Errorf("not logged or not counted: %s", logs.String())
	}
}
