// Unit tests for status.go in the leader-election package.
//
// Author: Animesh Kumar Dubey

package election

import (
	"encoding/json"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestRaftStatusHandlerServesNodeView(t *testing.T) {
	c := newTestCluster(t, 1, 0)
	leader, term := elect(t, c)
	rec := httptest.NewRecorder()
	RaftStatusHandler(c, leader).ServeHTTP(rec, httptest.NewRequest("GET", "/status", nil))
	if rec.Code != 200 || rec.Header().Get("Content-Type") != "application/json" || rec.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("%d %v", rec.Code, rec.Header())
	}
	var s NodeStatus
	if err := json.Unmarshal(rec.Body.Bytes(), &s); err != nil {
		t.Fatal(err)
	}
	if s.ID != leader || s.Role != "leader" || s.Term != term || !s.Up {
		t.Fatalf("%+v", s)
	}
}

func TestStatusHandlerHealthAndUnknownPaths(t *testing.T) {
	h := StatusHandler(func() any { return map[string]int{"x": 1} })
	for path, want := range map[string]int{"/healthz": 200, "/status": 200, "/other": 404} {
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, httptest.NewRequest("GET", path, nil))
		if rec.Code != want {
			t.Errorf("%s: %d", path, rec.Code)
		}
	}
	rec := httptest.NewRecorder()
	h.ServeHTTP(rec, httptest.NewRequest("POST", "/status", nil))
	if rec.Code != 405 {
		t.Fatalf("POST /status: %d", rec.Code)
	}
}

func TestLeaseStatusHandler(t *testing.T) {
	clk := NewFakeClock(t0)
	n := NewLeaseNode("A", NewLockService(clk), clk, time.Second)
	n.Step()
	rec := httptest.NewRecorder()
	LeaseStatusHandler(n).ServeHTTP(rec, httptest.NewRequest("GET", "/status", nil))
	var s LeaseStatus
	_ = json.Unmarshal(rec.Body.Bytes(), &s)
	if !s.Leader || s.Holder != "A" || s.ExpireMs != 1000 {
		t.Fatalf("%+v", s)
	}
}

func TestRaftStatusHandlerServesMetrics(t *testing.T) {
	c := newReplCluster(t, five, true, 0, 1)
	put(t, c, "a", "1")
	leader, term := elect(t, c)
	rec := httptest.NewRecorder()
	RaftStatusHandler(c, leader).ServeHTTP(rec, httptest.NewRequest("GET", "/metrics", nil))
	body := rec.Body.String()
	for _, want := range []string{
		"# TYPE raft_term gauge\nraft_term " + strconv.Itoa(term) + "\n",
		`raft_role{role="leader"} 1`,
		`raft_role{role="follower"} 0`,
		"raft_commit_index 2\n",
		"raft_became_leader_total 1\n",
		"# TYPE raft_elections_started_total counter",
		"# TYPE raft_append_rtt_seconds histogram",
		`raft_commit_latency_seconds_count 2`, // the no-op and the put
	} {
		if !strings.Contains(body, want) {
			t.Errorf("missing %q in\n%s", want, body)
		}
	}
	if !strings.HasPrefix(rec.Header().Get("Content-Type"), "text/plain") {
		t.Fatal(rec.Header())
	}
}
