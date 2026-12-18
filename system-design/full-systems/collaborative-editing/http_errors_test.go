// Error paths of the HTTP API (bad input, missing users and roles, unknown
// documents and nodes, an owner that is down) and the metrics helpers that
// the happy-path tests under tests/ do not reach.
//
// Author: Animesh Kumar Dubey
package collab

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"math"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

type apiEnv struct {
	t     *testing.T
	c     *Cluster
	clock *ManualClock
	url   string
	logs  *bytes.Buffer
}

func newAPI(t *testing.T) *apiEnv {
	t.Helper()
	c, clock := newTestCluster(t, ClusterConfig{RoleCacheTTL: time.Nanosecond})
	for user, role := range map[string]Role{"bob": RoleEditor, "carol": RoleCommenter, "dave": RoleViewer} {
		if err := c.Store.SetRole("doc", user, role); err != nil {
			t.Fatal(err)
		}
	}
	logs := &bytes.Buffer{}
	s := NewServer(c, slog.New(slog.NewJSONHandler(logs, nil)))
	if s.Metrics() != c.Metrics || c.Metrics == nil {
		t.Fatal("NewServer did not give the cluster a metrics registry")
	}
	ts := httptest.NewServer(s.Handler())
	t.Cleanup(ts.Close)
	return &apiEnv{t: t, c: c, clock: clock, url: ts.URL, logs: logs}
}

func (e *apiEnv) do(method, path, user, body string, hdr ...string) (int, string, http.Header) {
	e.t.Helper()
	var rd io.Reader
	if body != "" {
		rd = strings.NewReader(body)
	}
	req, err := http.NewRequest(method, e.url+path, rd)
	if err != nil {
		e.t.Fatal(err)
	}
	if user != "" {
		req.Header.Set("X-User", user)
	}
	for i := 0; i+1 < len(hdr); i += 2 {
		req.Header.Set(hdr[i], hdr[i+1])
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(b), resp.Header
}

func (e *apiEnv) want(code int, method, path, user, body string, contains string) string {
	e.t.Helper()
	got, out, _ := e.do(method, path, user, body)
	if got != code || !strings.Contains(out, contains) {
		e.t.Errorf("%s %s as %q = %d %s, want %d containing %q", method, path, user, got, out, code, contains)
	}
	return out
}

func TestAPIRejectsBadRequests(t *testing.T) {
	e := newAPI(t)
	// create
	e.want(401, "PUT", "/docs/new", "", `{"text":"x"}`, "X-User header required")
	e.want(400, "PUT", "/docs/new", "alice", `{`, "error")
	e.want(201, "PUT", "/docs/empty", "alice", "", `"owner":"alice"`)
	e.want(409, "PUT", "/docs/doc", "alice", `{"text":"x"}`, "error")
	// read and submit
	e.want(404, "GET", "/docs/missing", "alice", "", "error")
	e.want(403, "GET", "/docs/doc", "mallory", "", "error")
	e.want(400, "POST", "/docs/doc/ops", "bob", `not json`, "error")
	e.want(400, "POST", "/docs/doc/ops", "bob", `{"client":"","seq":1,"rev":0,"op":[5,"!"]}`, "client and seq")
	e.want(400, "POST", "/docs/doc/ops", "bob", `{"client":"c","seq":0,"rev":0,"op":[5,"!"]}`, "client and seq")
	e.want(400, "POST", "/docs/doc/ops", "bob", `{"client":"c","seq":1,"rev":0,"op":[99,"!"]}`, "error")
	e.want(409, "POST", "/docs/doc/ops", "bob", `{"client":"c","seq":1,"rev":7,"op":[5,"!"]}`, "error")
	e.want(403, "POST", "/docs/doc/ops", "carol", `{"client":"c","seq":1,"rev":0,"op":[5,"!"]}`, "error")
	e.want(403, "POST", "/docs/doc/ops", "mallory", `{"client":"c","seq":1,"rev":0,"op":[5,"!"]}`, "error")
	if got := e.c.Metrics.Ops.Value("forbidden"); got != 1 {
		t.Errorf("forbidden ops = %v, want 1: only a user with no role is refused before the node", got)
	}
	// poll and events
	e.want(400, "GET", "/docs/doc/ops?since=x", "alice", "", "since must be a revision")
	e.want(400, "GET", "/docs/doc/ops?since=-1", "alice", "", "since must be a revision")
	e.want(404, "GET", "/docs/missing/ops?since=0", "alice", "", "error")
	e.want(200, "GET", "/docs/doc/ops?since=0&wait_ms=-5", "alice", "", `"ops":[]`)
	if code, out, _ := e.do("GET", "/docs/doc/events", "alice", "", "Last-Event-ID", "nope"); code != 400 {
		t.Errorf("events with a bad Last-Event-ID = %d %s", code, out)
	}
	e.want(403, "GET", "/docs/doc/events?since=0&max_ms=10", "mallory", "", "error")
	// presence, comments, acl
	e.want(400, "POST", "/docs/doc/presence", "bob", `{"rev":0,"pos":1}`, "want {client, rev, pos}")
	e.want(403, "POST", "/docs/doc/presence", "mallory", `{"client":"m","rev":0,"pos":1}`, "error")
	e.want(409, "POST", "/docs/doc/presence", "bob", `{"client":"b","rev":9,"pos":1}`, "error")
	e.want(403, "GET", "/docs/doc/presence", "mallory", "", "error")
	e.want(400, "POST", "/docs/doc/comments", "carol", `{"rev":0,"pos":1}`, "want {rev, pos, text}")
	e.want(403, "POST", "/docs/doc/comments", "mallory", `{"rev":0,"pos":1,"text":"hi"}`, "error")
	e.want(403, "POST", "/docs/doc/comments", "dave", `{"rev":0,"pos":1,"text":"hi"}`, "error")
	e.want(403, "GET", "/docs/doc/comments", "mallory", "", "error")
	e.want(400, "PUT", "/docs/doc/acl", "alice", `{"role":"editor"}`, "want {user, role}")
	e.want(400, "PUT", "/docs/doc/acl", "alice", `{"user":"x","role":"emperor"}`, "unknown role")
	e.want(403, "PUT", "/docs/doc/acl", "bob", `{"user":"x","role":"editor"}`, "error")
	e.want(404, "PUT", "/docs/missing/acl", "alice", `{"user":"x","role":"editor"}`, "error")
	// history and restore
	e.want(403, "GET", "/docs/doc/history", "mallory", "", "error")
	e.want(400, "POST", "/docs/doc/restore", "alice", "", "rev required")
	e.want(403, "POST", "/docs/doc/restore?rev=0", "dave", "", "error")
	e.want(404, "POST", "/docs/doc/restore?rev=50", "alice", "", "error")
	// view and the CRDT relay
	e.want(404, "GET", "/docs/missing/view", "alice", "", "error")
	e.want(403, "GET", "/docs/doc/view", "mallory", "", "error")
	e.want(403, "POST", "/crdt/doc/ops", "dave", `{"ops":[]}`, "error")
	e.want(400, "POST", "/crdt/doc/ops", "bob", `{"ops":`, "error")
	e.want(403, "GET", "/crdt/doc/ops", "mallory", "", "error")
	// admin
	e.want(404, "POST", "/admin/crash?node=n9", "", "", `no node \"n9\"`)
	e.want(404, "POST", "/admin/restart?node=n9", "", "", `no node \"n9\"`)
	e.want(500, "POST", "/admin/move?doc=doc&node=n9", "", "", `no node \"n9\"`)
	e.want(404, "POST", "/admin/move?doc=missing&node=n1", "", "", "error")
	e.want(200, "POST", "/admin/restart?node=n2", "", "", `"restarted":"n2"`)
}

func TestAPIRequestIDs(t *testing.T) {
	e := newAPI(t)
	_, _, h := e.do("GET", "/docs/doc", "alice", "", "X-Request-Id", "mine")
	if h.Get("X-Request-Id") != "mine" {
		t.Errorf("X-Request-Id = %q, want the client's", h.Get("X-Request-Id"))
	}
	_, _, h = e.do("GET", "/docs/doc", "alice", "", "X-Request-Id", strings.Repeat("x", 65))
	if !strings.HasPrefix(h.Get("X-Request-Id"), "req-") {
		t.Errorf("an over-long request id was kept: %q", h.Get("X-Request-Id"))
	}
	e.do("GET", "/health", "", "")
	if !strings.Contains(e.logs.String(), `"request_id":"mine"`) || strings.Contains(e.logs.String(), `"route":"health"`) {
		t.Errorf("request log:\n%s", e.logs.String())
	}
	if NewServer(NewCluster(ClusterConfig{Nodes: 1}), nil).log == nil {
		t.Error("NewServer with a nil logger has no logger")
	}
}

// TestAPIWhileTheOwnerIsDown: until the crashed owner's lease expires the
// document is unavailable (503 with Retry-After); the viewer relay still
// answers; afterwards a new owner serves it.
func TestAPIWhileTheOwnerIsDown(t *testing.T) {
	e := newAPI(t)
	e.want(200, "POST", "/docs/doc/ops", "bob", `{"client":"b","seq":1,"rev":0,"op":[5,"!"]}`, `"rev":1`)
	n, err := e.c.Owner("doc")
	if err != nil {
		t.Fatal(err)
	}
	e.want(200, "POST", "/admin/crash?node="+n.ID, "", "", `"crashed":"`+n.ID+`"`)
	code, out, h := e.do("GET", "/docs/doc", "alice", "")
	if code != 503 || h.Get("Retry-After") != "2" || !strings.Contains(out, `"retry_after_ms":2000`) {
		t.Errorf("read while the owner is down = %d %s (Retry-After %q)", code, out, h.Get("Retry-After"))
	}
	for _, p := range []struct{ method, path, body string }{
		{"POST", "/docs/doc/ops", `{"client":"b","seq":2,"rev":1,"op":[6,"?"]}`},
		{"GET", "/docs/doc/ops?since=0", ""},
		{"GET", "/docs/doc/events?since=0", ""},
		{"POST", "/docs/doc/presence", `{"client":"b","rev":1,"pos":1}`},
		{"GET", "/docs/doc/presence", ""},
		{"POST", "/docs/doc/comments", `{"rev":1,"pos":1,"text":"hi"}`},
		{"GET", "/docs/doc/comments", ""},
		{"PUT", "/docs/doc/acl", `{"user":"erin","role":"viewer"}`},
		{"GET", "/docs/doc/history", ""},
		{"POST", "/docs/doc/restore?rev=0", ""},
	} {
		user := "alice"
		if code, out, _ := e.do(p.method, p.path, user, p.body); code != 503 {
			t.Errorf("%s %s while the owner is down = %d %s, want 503", p.method, p.path, code, out)
		}
	}
	other := "n1"
	if n.ID == "n1" {
		other = "n2"
	}
	if code, out, _ := e.do("POST", "/admin/move?doc=doc&node="+other, "", ""); code != 503 {
		t.Errorf("moving a document off a crashed owner = %d %s, want 503", code, out)
	}
	e.want(200, "GET", "/docs/doc/view", "dave", "", `"text":"hello`)
	e.clock.Advance(3 * time.Second)
	e.want(200, "GET", "/docs/doc", "alice", "", `"text":"hello!"`)
	e.want(200, "POST", "/admin/restart?node="+n.ID, "", "", "restarted")
}

func TestFailMapsErrors(t *testing.T) {
	s := &Server{}
	for _, c := range []struct {
		err  error
		code int
	}{
		{&ErrUnavailable{Doc: "d", RetryAfter: 10 * time.Millisecond}, 503},
		{ErrNotFound, 404},
		{ErrForbidden, 403},
		{fmt.Errorf("x: %w", ErrTooOld), 410},
		{ErrFuture, 409},
		{ErrExists, 409},
		{ErrBadOp, 400},
		{ErrNotOwner, 503},
		{ErrNodeDown, 503},
		{ErrFenced, 503},
		{ErrConflict, 503},
		{ErrStoreDown, 503},
		{errors.New("boom"), 500},
	} {
		w := httptest.NewRecorder()
		s.fail(w, nil, c.err)
		if w.Code != c.code {
			t.Errorf("fail(%v) = %d, want %d", c.err, w.Code, c.code)
		}
		if c.code == 503 && w.Header().Get("Retry-After") == "" {
			t.Errorf("fail(%v) has no Retry-After", c.err)
		}
	}
}

func TestStatusWriterAndRun(t *testing.T) {
	rec := httptest.NewRecorder()
	sw := &statusWriter{ResponseWriter: rec}
	sw.WriteHeader(418)
	sw.WriteHeader(200)
	sw.Flush()
	if sw.code != 418 || !rec.Flushed {
		t.Errorf("statusWriter code %d flushed %v", sw.code, rec.Flushed)
	}
	// A writer that cannot flush is left alone.
	(&statusWriter{ResponseWriter: struct{ http.ResponseWriter }{httptest.NewRecorder()}}).Flush()

	c, _ := newTestCluster(t, ClusterConfig{})
	s := NewServer(c, nil)
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() { s.Run(ctx, time.Millisecond); close(done) }()
	time.Sleep(10 * time.Millisecond)
	cancel()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("Run did not stop when its context ended")
	}
}

func TestRequestsCanBeCancelledWhileWaiting(t *testing.T) {
	e := newAPI(t)
	for _, path := range []string{"/docs/doc/ops?since=0&wait_ms=20000", "/docs/doc/view?since=5&wait_ms=20000",
		"/crdt/doc/ops?since=0&wait_ms=20000", "/docs/doc/events?since=0&max_ms=20000"} {
		ctx, cancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
		req, _ := http.NewRequestWithContext(ctx, "GET", e.url+path, nil)
		req.Header.Set("X-User", "alice")
		start := time.Now()
		resp, err := http.DefaultClient.Do(req)
		if err == nil {
			_, err = io.ReadAll(resp.Body)
			resp.Body.Close()
		}
		cancel()
		if err == nil {
			t.Errorf("%s answered before the client gave up", path)
		}
		if time.Since(start) > 10*time.Second {
			t.Errorf("%s kept waiting after the client gave up", path)
		}
	}
	// The poll and view also answer when their wait runs out with nothing new.
	e.want(200, "GET", "/docs/doc/ops?since=0&wait_ms=30", "alice", "", `"ops":[]`)
	e.want(200, "GET", "/docs/doc/view?since=5&wait_ms=30", "alice", "", `"rev":0`)
	e.want(200, "GET", "/crdt/doc/ops?since=0&wait_ms=30", "alice", "", `"next":0`)
}

func TestMetricsHelpers(t *testing.T) {
	r := NewRegistry()
	c := r.NewCounterVec("c_total", "help", "a", "b")
	c.Add(2, "x", "1")
	c.Inc("x", "2")
	c.Inc("y", "1")
	if c.Total() != 4 || c.SumWhere(0, "x") != 3 || c.SumWhere(1, "1") != 3 || c.SumWhere(5, "x") != 0 {
		t.Errorf("Total %v SumWhere %v %v", c.Total(), c.SumWhere(0, "x"), c.SumWhere(1, "1"))
	}
	for _, f := range []func(){func() { c.Add(-1, "x", "1") }, func() { c.Inc("x") }} {
		func() {
			defer func() {
				if recover() == nil {
					t.Error("a bad counter update did not panic")
				}
			}()
			f()
		}()
	}
	h := r.NewHistogram("h_seconds", "help", []float64{1, 2, 4})
	if h.Quantile(0.5) != 0 || h.Count() != 0 {
		t.Error("an empty histogram has a quantile or a count")
	}
	for _, v := range []float64{0.5, 1.5, 3, 10} {
		h.Observe(v)
	}
	if q := h.Quantile(0.5); q != 2 {
		t.Errorf("p50 = %v, want 2", q)
	}
	if q := h.Quantile(0.99); q != 4 {
		t.Errorf("p99 in the +Inf bucket = %v, want the largest bound 4", q)
	}
	if q := h.Quantile(0.1); math.Abs(q-0.4) > 1e-9 {
		t.Errorf("p10 = %v, want 0.4", q)
	}
	if NewHistogram("x", "y", nil).bounds[0] != DefaultLatencyBuckets[0] {
		t.Error("nil buckets are not the default ones")
	}
	hv := r.NewHistogramVec("hv_seconds", "help", "route", nil)
	hv.With("b").Observe(0.001)
	hv.With("a\"q").Observe(100)
	if got := hv.Values(); len(got) != 2 || got[0] != "a\"q" {
		t.Errorf("Values = %q", got)
	}
	out := r.String()
	for _, want := range []string{
		`c_total{a="x",b="1"} 2`,
		`h_seconds_bucket{le="+Inf"} 4`,
		`hv_seconds_bucket{route="a\"q",le="+Inf"} 1`,
		`hv_seconds_count{route="b"} 1`,
	} {
		if !strings.Contains(out, want) {
			t.Errorf("exposition lacks %q:\n%s", want, out)
		}
	}
	if Percentile(nil, 50) != 0 || Percentile([]float64{3, 1, 2}, 0) != 1 || Percentile([]float64{3, 1, 2}, 100) != 3 || Percentile([]float64{3, 1, 2}, 50) != 2 {
		t.Error("Percentile edges")
	}
	if labelString(nil, nil) != "" || labelString([]string{"a", "b"}, []string{"x\n"}) != `{a="x\n",b=""}` {
		t.Errorf("labelString = %q", labelString([]string{"a", "b"}, []string{"x\n"}))
	}
	if formatFloat(math.Inf(1)) != "+Inf" || formatFloat(0.25) != "0.25" {
		t.Error("formatFloat")
	}
}
