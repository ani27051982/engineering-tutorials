// Error paths of the HTTP API: bad JSON, unknown jobs and runs, a finished
// run that cannot be cancelled, a database that is down, bad cron previews
// and the admin endpoints with and without a cluster.
//
// Author: Animesh Kumar Dubey
package scheduler

import (
	"io"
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
	if out := e.want(200, "GET", "/v1/cron/next?expr=0+*+*+*+*&n=1000", "", `"next"`); strings.Count(out, `"utc"`) != 5 {
		t.Errorf("n out of range did not default to 5:\n%s", out)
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
