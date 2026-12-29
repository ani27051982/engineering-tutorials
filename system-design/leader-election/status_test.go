// Unit tests for status.go in the leader-election package.
//
// Author: Animesh Kumar Dubey

package election

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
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

// kvServer returns a server for the leader of a ticking three-node cluster
// and a function that sends it one request.
func kvServer(t *testing.T) (c *Cluster, leader int, send func(method, target, body string, hdr ...string) (int, string)) {
	t.Helper()
	c = newReplCluster(t, []int{1, 2, 3}, true, 0, 1)
	put(t, c, "warm", "up")
	leader, _ = elect(t, c)
	t.Cleanup(c.StartTicker(time.Millisecond))
	return c, leader, sender(NewNodeServer(c, leader, NodeServerOptions{}))
}

func sender(h http.Handler) func(method, target, body string, hdr ...string) (int, string) {
	return func(method, target, body string, hdr ...string) (int, string) {
		req := httptest.NewRequest(method, target, strings.NewReader(body))
		for i := 0; i+1 < len(hdr); i += 2 {
			req.Header.Set(hdr[i], hdr[i+1])
		}
		rec := httptest.NewRecorder()
		h.ServeHTTP(rec, req)
		return rec.Code, rec.Body.String()
	}
}

// A value over the limit was once cut to 1 MiB, committed and answered 200.
func TestAValueOverTheLimitIsRefusedNotCut(t *testing.T) {
	c, leader, send := kvServer(t)
	if code, body := send("PUT", "/kv/big", strings.Repeat("a", MaxValueBytes+1)); code != 413 {
		t.Fatalf("%d %s", code, body)
	}
	if _, ok := c.StateMachine(leader)["big"]; ok {
		t.Fatal("part of the value was stored")
	}
	if code, body := send("PUT", "/kv/big", strings.Repeat("a", MaxValueBytes)); code != 200 || len(c.StateMachine(leader)["big"]) != MaxValueBytes {
		t.Fatalf("the largest allowed value: %d %s", code, body)
	}
}

func TestWritesThatCannotBeAppliedAsSentAreRefused(t *testing.T) {
	c, leader, send := kvServer(t)
	for _, tc := range []struct {
		name, body string
		hdr        []string
		want       int
	}{
		{"client-without-seq", "v", []string{"X-Client-Id", "a"}, 400}, // was 200 "duplicate", and lost
		{"seq-zero", "v", []string{"X-Client-Id", "a", "X-Seq", "0"}, 400},
		{"seq-without-client", "v", []string{"X-Seq", "1"}, 400},
		{"long-client", "v", []string{"X-Client-Id", strings.Repeat("a", 129), "X-Seq", "1"}, 400},
		{"not-text", "\xff\xfe", nil, 400}, // was stored, then read back as other bytes
		{"first", "v", []string{"X-Client-Id", "a", "X-Seq", "5"}, 200},
		{"older", "v", []string{"X-Client-Id", "a", "X-Seq", "4"}, 409},
		{"reused", "v", []string{"X-Client-Id", "a", "X-Seq", "5"}, 422},
	} {
		code, body := send("PUT", "/kv/"+tc.name, tc.body, tc.hdr...)
		if code != tc.want {
			t.Errorf("%s: %d %s, want %d", tc.name, code, body, tc.want)
		}
		if _, ok := c.StateMachine(leader)[tc.name]; ok != (tc.want == 200) {
			t.Errorf("%s: answered %d, stored %v", tc.name, code, ok)
		}
	}
	if got := writeError(ErrOutcomeUnknown); got != 504 {
		t.Errorf("unknown outcome: %d", got)
	}
}

// Any ?consistency= text once became a metric series of its own.
func TestUnknownReadModesShareOneMetricSeries(t *testing.T) {
	_, _, send := kvServer(t)
	for i := 0; i < 300; i++ {
		if code, body := send("GET", fmt.Sprintf("/kv/warm?consistency=odd-%d", i), ""); code != 400 {
			t.Fatalf("%d %s", code, body)
		}
	}
	_, text := send("GET", "/metrics", "")
	if n := strings.Count(text, "\nraft_kv_requests_total{"); n != 1 || !strings.Contains(text, `raft_kv_requests_total{op="get_invalid",code="400"} 300`) {
		t.Fatalf("%d series", n)
	}
}

// With no majority there is nobody to redirect to. The answer was once 421,
// which the availability SLI does not count as an error.
func TestNoKnownLeaderIsAnswered503(t *testing.T) {
	c := newReplCluster(t, []int{1, 2, 3}, true, 0, 1)
	put(t, c, "a", "1")
	converge(t, c)
	leader, _ := elect(t, c)
	alone := leader%3 + 1
	send := sender(NewNodeServer(c, alone, NodeServerOptions{}))
	if code, body := send("PUT", "/kv/a", "2"); code != 421 || !strings.Contains(body, fmt.Sprintf(`"leader":%d`, leader)) {
		t.Fatalf("with a leader: %d %s", code, body)
	}
	c.Partition([]int{alone})
	c.Run(60)
	for _, method := range []string{"PUT", "GET"} {
		if code, body := send(method, "/kv/a", ""); code != 503 || !strings.Contains(body, "no leader is known") {
			t.Errorf("%s: %d %s", method, code, body)
		}
	}
}

func TestLongRequestIDIsReplaced(t *testing.T) {
	c := newReplCluster(t, []int{1, 2, 3}, true, 0, 1)
	req := httptest.NewRequest("GET", "/kv/a", nil)
	req.Header.Set("X-Request-Id", strings.Repeat("r", 129))
	rec := httptest.NewRecorder()
	NewNodeServer(c, 1, NodeServerOptions{}).ServeHTTP(rec, req)
	if id := rec.Header().Get("X-Request-Id"); id != "n1-00000001" {
		t.Fatalf("request id %q", id)
	}
}

// stuckWriter is a client that stops reading: Write blocks until release.
type stuckWriter struct {
	http.ResponseWriter
	once    sync.Once
	writing chan struct{}
	release chan struct{}
}

func (s *stuckWriter) Write(b []byte) (int, error) {
	s.once.Do(func() { close(s.writing) })
	<-s.release
	return len(b), nil
}

// A scraper that does not read its answer once held the lock of a histogram
// that the ticking cluster writes to, and the whole cluster stood still.
func TestASlowMetricsReaderDoesNotStopTheCluster(t *testing.T) {
	c := newReplCluster(t, []int{1, 2, 3}, true, 0, 1)
	put(t, c, "a", "1")
	leader, _ := elect(t, c)
	c.mu.Lock()
	h := c.nodes[leader].stats.appendRTT
	c.mu.Unlock()
	reg := NewRegistry() // only the histogram, so that the first write is the one that matters
	reg.register(&scaledHistogram{"raft_append_rtt_seconds", "", h, func() float64 { return 0.01 }})
	w := &stuckWriter{ResponseWriter: httptest.NewRecorder(), writing: make(chan struct{}), release: make(chan struct{})}
	served := make(chan struct{})
	go func() {
		defer close(served)
		metricsHandler(reg).ServeHTTP(w, httptest.NewRequest("GET", "/metrics", nil))
	}()
	<-w.writing
	ticked := make(chan struct{})
	go func() {
		defer close(ticked)
		c.Run(20) // heartbeats are answered, which the histogram records
	}()
	select {
	case <-ticked:
	case <-time.After(20 * time.Second):
		t.Error("the cluster cannot tick while a scraper is stuck")
	}
	close(w.release)
	<-served
	<-ticked
}
