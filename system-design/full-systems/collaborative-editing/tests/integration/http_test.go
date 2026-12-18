//go:build integration

// Package integration drives the real HTTP API on a loopback listener
// (port 0, so tests never clash): editing with OT, permissions on every
// op, long-poll and server-sent events, presence, comments, history and
// restore, the viewer relay, the CRDT relay, failover with a lease that
// expires on a manual clock, 410 after compaction, /metrics and the JSON
// request log. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bufio"
	"bytes"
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

	collab "tutorials/system-design/full-systems/collaborative-editing"
)

type env struct {
	t     *testing.T
	c     *collab.Cluster
	clock *collab.ManualClock
	url   string
	logs  *syncBuffer
}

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

func start(t *testing.T, cfg collab.ClusterConfig) *env {
	t.Helper()
	clock := collab.NewManualClock(collab.Epoch)
	cfg.Clock = clock
	if cfg.Nodes == 0 {
		cfg.Nodes = 3
	}
	cfg.LeaseTTL = 2 * time.Second
	cfg.Metrics = collab.NewMetrics()
	c := collab.NewCluster(cfg)
	logs := &syncBuffer{}
	srv := collab.NewServer(c, slog.New(slog.NewJSONHandler(logs, nil)))
	ts := httptest.NewServer(srv.Handler())
	t.Cleanup(ts.Close)
	return &env{t: t, c: c, clock: clock, url: ts.URL, logs: logs}
}

// call sends a request as user and decodes a JSON answer into out.
func (e *env) call(method, path, user string, body any, out any) (int, http.Header) {
	e.t.Helper()
	var rd io.Reader
	if body != nil {
		data, _ := json.Marshal(body)
		rd = bytes.NewReader(data)
	}
	req, _ := http.NewRequest(method, e.url+path, rd)
	if user != "" {
		req.Header.Set("X-User", user)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	if out != nil && len(data) > 0 {
		_ = json.Unmarshal(data, out)
	}
	return resp.StatusCode, resp.Header
}

func (e *env) create(doc, text string, roles map[string]string) {
	e.t.Helper()
	if code, _ := e.call("PUT", "/docs/"+doc, "alice", map[string]string{"text": text}, nil); code != 201 {
		e.t.Fatalf("create: %d", code)
	}
	for u, r := range roles {
		if code, _ := e.call("PUT", "/docs/"+doc+"/acl", "alice", map[string]string{"user": u, "role": r}, nil); code != 200 {
			e.t.Fatalf("acl %s: %d", u, code)
		}
	}
}

type submitResp struct {
	Rev  int    `json:"rev"`
	Dup  bool   `json:"dup"`
	Node string `json:"node"`
}

func (e *env) submit(doc, user, client string, seq, rev int, op collab.Op) (int, submitResp) {
	var r submitResp
	code, _ := e.call("POST", "/docs/"+doc+"/ops", user, collab.Outgoing{Client: client, Seq: seq, BaseRev: rev, Op: op}, &r)
	return code, r
}

type docResp struct {
	Rev  int    `json:"rev"`
	Text string `json:"text"`
}

func TestEditingAndPermissionsOverHTTP(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "hello", map[string]string{"bob": "editor", "carol": "commenter", "dave": "viewer"})
	if code, _ := e.call("PUT", "/docs/d", "alice", nil, nil); code != 409 {
		t.Fatalf("create twice: %d", code)
	}
	if code, r := e.submit("d", "bob", "b1", 1, 0, collab.InsertAt(5, 5, " world")); code != 200 || r.Rev != 1 {
		t.Fatalf("bob: %d %+v", code, r)
	}
	// alice edits concurrently from revision 0: the server transforms it.
	if code, r := e.submit("d", "alice", "a1", 1, 0, collab.InsertAt(5, 0, "Oh, ")); code != 200 || r.Rev != 2 {
		t.Fatalf("alice: %d %+v", code, r)
	}
	var d docResp
	if e.call("GET", "/docs/d", "dave", nil, &d); d.Text != "Oh, hello world" || d.Rev != 2 {
		t.Fatalf("read: %+v", d)
	}
	// Resending an op the server already has is answered, not applied again.
	if code, r := e.submit("d", "bob", "b1", 1, 0, collab.InsertAt(5, 5, " world")); code != 200 || !r.Dup || r.Rev != 1 {
		t.Fatalf("resend: %d %+v", code, r)
	}
	for _, u := range []string{"carol", "dave"} {
		if code, _ := e.submit("d", u, u, 1, 2, collab.InsertAt(15, 0, "x")); code != 403 {
			t.Fatalf("%s edited: %d", u, code)
		}
	}
	if code, _ := e.call("GET", "/docs/d", "mallory", nil, nil); code != 403 {
		t.Fatalf("stranger read: %d", code)
	}
	if code, _ := e.submit("d", "bob", "b1", 2, 9, collab.InsertAt(15, 0, "x")); code != 409 {
		t.Fatalf("future revision: %d", code)
	}
	if code, _ := e.submit("d", "bob", "b1", 2, 2, collab.InsertAt(3, 0, "x")); code != 400 {
		t.Fatalf("op of the wrong length: %d", code)
	}
	// Downgrade bob: his very next op is refused.
	e.call("PUT", "/docs/d/acl", "alice", map[string]string{"user": "bob", "role": "viewer"}, nil)
	if code, _ := e.submit("d", "bob", "b1", 2, 2, collab.InsertAt(15, 0, "x")); code != 403 {
		t.Fatalf("downgraded editor: %d", code)
	}
	if code, _ := e.call("PUT", "/docs/d/acl", "bob", map[string]string{"user": "bob", "role": "owner"}, nil); code != 403 {
		t.Fatalf("viewer changed sharing: %d", code)
	}
}

func TestLongPollDeliversTheNextOp(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "abc", map[string]string{"bob": "editor"})
	got := make(chan []map[string]any, 1)
	go func() {
		var r struct {
			Ops []map[string]any `json:"ops"`
		}
		e.call("GET", "/docs/d/ops?since=0&wait_ms=5000", "bob", nil, &r)
		got <- r.Ops
	}()
	time.Sleep(50 * time.Millisecond) // let the poll start waiting
	e.submit("d", "alice", "a", 1, 0, collab.InsertAt(3, 3, "d"))
	ops := <-got
	if len(ops) != 1 || ops[0]["client"] != "a" {
		t.Fatalf("long-poll got %v", ops)
	}
	// Nothing new: an immediate poll answers empty.
	var r struct {
		Rev int   `json:"rev"`
		Ops []any `json:"ops"`
	}
	if e.call("GET", "/docs/d/ops?since=1", "bob", nil, &r); r.Rev != 1 || len(r.Ops) != 0 {
		t.Fatalf("poll: %+v", r)
	}
}

func readEvents(t *testing.T, url, user, lastID string) []string {
	t.Helper()
	req, _ := http.NewRequest("GET", url, nil)
	req.Header.Set("X-User", user)
	if lastID != "" {
		req.Header.Set("Last-Event-ID", lastID)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if ct := resp.Header.Get("Content-Type"); ct != "text/event-stream" {
		t.Fatalf("content type %q", ct)
	}
	var lines []string
	sc := bufio.NewScanner(resp.Body)
	for sc.Scan() {
		if l := sc.Text(); strings.HasPrefix(l, "id: ") || strings.HasPrefix(l, "event: ") {
			lines = append(lines, l)
		}
	}
	return lines
}

func TestServerSentEventsResumeWithLastEventID(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "", nil)
	for i := 1; i <= 3; i++ {
		e.submit("d", "alice", "a", i, i-1, collab.InsertAt(i-1, i-1, "x"))
	}
	all := readEvents(t, e.url+"/docs/d/events?since=0&max_ms=200", "alice", "")
	if strings.Join(all, ",") != "event: op,id: 1,event: op,id: 2,event: op,id: 3" {
		t.Fatalf("stream: %v", all)
	}
	resumed := readEvents(t, e.url+"/docs/d/events?max_ms=200", "alice", "2")
	if strings.Join(resumed, ",") != "event: op,id: 3" {
		t.Fatalf("resumed stream: %v", resumed)
	}
}

func TestPresenceCommentsHistoryRestoreAndViewer(t *testing.T) {
	e := start(t, collab.ClusterConfig{SnapshotEvery: 2, KeepLog: 10, PresenceInterval: 100 * time.Millisecond})
	e.create("d", "The plan is good.", map[string]string{"carol": "commenter", "dave": "viewer"})
	var p struct {
		Broadcast bool `json:"broadcast"`
		Pos       int  `json:"pos"`
	}
	e.call("POST", "/docs/d/presence", "carol", map[string]any{"client": "c1", "rev": 0, "pos": 4}, &p)
	if !p.Broadcast {
		t.Fatal("first cursor update not broadcast")
	}
	e.call("POST", "/docs/d/presence", "carol", map[string]any{"client": "c1", "rev": 0, "pos": 5}, &p)
	if p.Broadcast {
		t.Fatal("second update within the interval was not coalesced")
	}
	if code, _ := e.call("POST", "/docs/d/comments", "carol", map[string]any{"rev": 0, "pos": 12, "text": "why?"}, nil); code != 201 {
		t.Fatalf("comment: %d", code)
	}
	if code, _ := e.call("POST", "/docs/d/comments", "dave", map[string]any{"rev": 0, "pos": 1, "text": "hi"}, nil); code != 403 {
		t.Fatalf("viewer commented: %d", code)
	}
	e.submit("d", "alice", "a", 1, 0, collab.InsertAt(17, 0, "Update: "))
	e.submit("d", "alice", "a", 2, 1, collab.InsertAt(25, 20, "really "))
	var cs struct {
		Comments []collab.Comment `json:"comments"`
	}
	e.call("GET", "/docs/d/comments", "dave", nil, &cs)
	if len(cs.Comments) != 1 || cs.Comments[0].Pos != 27 {
		t.Fatalf("comment anchor: %+v", cs)
	}
	var h struct {
		Snapshots []struct {
			Rev int `json:"rev"`
		} `json:"snapshots"`
	}
	e.call("GET", "/docs/d/history", "dave", nil, &h)
	if len(h.Snapshots) != 2 || h.Snapshots[1].Rev != 2 {
		t.Fatalf("history: %+v", h)
	}
	if code, _ := e.call("POST", "/docs/d/restore?rev=0", "dave", nil, nil); code != 403 {
		t.Fatalf("viewer restored: %d", code)
	}
	var rr struct {
		Rev int `json:"rev"`
	}
	if code, _ := e.call("POST", "/docs/d/restore?rev=0", "alice", nil, &rr); code != 200 || rr.Rev != 3 {
		t.Fatalf("restore: %d %+v", code, rr)
	}
	e.c.Tick() // publishes to the viewer relay
	var v docResp
	e.call("GET", "/docs/d/view?since=0", "dave", nil, &v)
	if v.Rev != 3 || v.Text != "The plan is good." {
		t.Fatalf("viewer relay: %+v", v)
	}
	if code, _ := e.call("GET", "/docs/d/view", "mallory", nil, nil); code != 403 {
		t.Fatalf("stranger viewed: %d", code)
	}
}

func TestFailoverOverHTTPKeepsAcknowledgedOps(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "hi", nil)
	var last submitResp
	for i := 1; i <= 5; i++ {
		_, last = e.submit("d", "alice", "a", i, i-1, collab.InsertAt(1+i, 1+i, "!"))
	}
	if code, _ := e.call("POST", "/admin/crash?node="+last.Node, "", nil, nil); code != 200 {
		t.Fatalf("crash: %d", code)
	}
	code, hdr := e.call("GET", "/docs/d", "alice", nil, nil)
	if code != 503 || hdr.Get("Retry-After") != "2" {
		t.Fatalf("during failover: %d Retry-After %q", code, hdr.Get("Retry-After"))
	}
	e.clock.Advance(2 * time.Second)
	var d docResp
	if code, _ := e.call("GET", "/docs/d", "alice", nil, &d); code != 200 || d.Rev != 5 || d.Text != "hi!!!!!" {
		t.Fatalf("after failover: %d %+v", code, d)
	}
	// The client resends op 5, whose ack it may have lost: no double apply.
	if code, r := e.submit("d", "alice", "a", 5, 4, collab.InsertAt(6, 6, "!")); code != 200 || !r.Dup || r.Node == last.Node {
		t.Fatalf("resend: %d %+v", code, r)
	}
	var metrics string
	{
		resp, _ := http.Get(e.url + "/metrics")
		data, _ := io.ReadAll(resp.Body)
		resp.Body.Close()
		metrics = string(data)
	}
	for _, want := range []string{"collab_failovers_total{to=", `collab_ops_total{outcome="applied"} 5`, `collab_ops_total{outcome="duplicate"} 1`,
		fmt.Sprintf(`collab_node_up{node=%q} 0`, last.Node), `collab_requests_total{route="read",code="503"} 1`, "collab_op_seconds_bucket"} {
		if !strings.Contains(metrics, want) {
			t.Errorf("/metrics lacks %s", want)
		}
	}
}

func TestCompactedHistoryAnswers410(t *testing.T) {
	e := start(t, collab.ClusterConfig{Nodes: 1, SnapshotEvery: 5, KeepLog: 2})
	e.create("d", "", nil)
	for i := 1; i <= 12; i++ {
		e.submit("d", "alice", "a", i, i-1, collab.InsertAt(i-1, i-1, "x"))
	}
	if code, _ := e.submit("d", "alice", "late", 1, 1, collab.InsertAt(1, 0, "y")); code != 410 {
		t.Fatalf("old base revision: %d", code)
	}
	if code, _ := e.call("GET", "/docs/d/ops?since=1", "alice", nil, nil); code != 410 {
		t.Fatalf("poll from a compacted revision: %d", code)
	}
}

func TestCRDTRelayConverges(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "", map[string]string{"bob": "editor", "dave": "viewer"})
	a, b := collab.NewReplica("alice"), collab.NewReplica("bob")
	push := func(user string, ops []collab.CRDTOp) {
		if code, _ := e.call("POST", "/crdt/d/ops", user, map[string]any{"ops": ops}, nil); code != 200 {
			t.Fatalf("push %s: %d", user, code)
		}
	}
	opsA, _ := a.InsertString(0, "hello")
	opsB, _ := b.InsertString(0, "world")
	push("alice", opsA)
	push("bob", opsB)
	if code, _ := e.call("POST", "/crdt/d/ops", "dave", map[string]any{"ops": opsA}, nil); code != 403 {
		t.Fatalf("viewer pushed: %d", code)
	}
	var pull struct {
		Next int             `json:"next"`
		Ops  []collab.CRDTOp `json:"ops"`
	}
	e.call("GET", "/crdt/d/ops?since=0", "alice", nil, &pull)
	for _, r := range []*collab.Replica{a, b} {
		for _, op := range pull.Ops {
			r.Receive(op)
		}
	}
	if pull.Next != 10 || a.Text() != b.Text() || len(a.Text()) != 10 {
		t.Fatalf("next %d, %q vs %q", pull.Next, a.Text(), b.Text())
	}
}

func TestRequestLogIsJSONWithRequestID(t *testing.T) {
	e := start(t, collab.ClusterConfig{})
	e.create("d", "x", nil)
	req, _ := http.NewRequest("GET", e.url+"/docs/d", nil)
	req.Header.Set("X-User", "alice")
	req.Header.Set("X-Request-Id", "test-req-42")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.Header.Get("X-Request-Id") != "test-req-42" {
		t.Fatal("request id not echoed")
	}
	found := false
	for _, line := range strings.Split(strings.TrimSpace(e.logs.String()), "\n") {
		var m map[string]any
		if err := json.Unmarshal([]byte(line), &m); err != nil {
			t.Fatalf("log line is not JSON: %q", line)
		}
		if m["request_id"] == "test-req-42" {
			found = m["route"] == "read" && m["doc"] == "d" && m["user"] == "alice" && m["status"] == 200.0 && m["node"] != ""
		}
	}
	if !found {
		t.Fatalf("no complete log line for the request:\n%s", e.logs.String())
	}
}
