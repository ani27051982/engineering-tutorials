//go:build integration

// Integration tests of the replicated key-value API over real HTTP on
// 127.0.0.1: three nodes ticking in real time (1 ms per tick), one
// NewNodeServer each on port 0, writes through the leader, reads in every
// consistency mode, a leader crash in the middle of a write stream, and
// /metrics plus JSON request logs.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	election "tutorials/system-design/leader-election"
)

// syncBuffer is a bytes.Buffer safe for the concurrent log writes of
// several HTTP handlers.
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

type liveCluster struct {
	c    *election.Cluster
	urls map[int]string
	logs *syncBuffer
}

// startLive runs three nodes in real time with an HTTP server each.
func startLive(t *testing.T) *liveCluster {
	t.Helper()
	cfg := election.ReplicationConfig()
	cfg.ElectionTimeoutMin, cfg.ElectionTimeoutMax, cfg.HeartbeatInterval = 150, 300, 50
	c, err := election.NewCluster([]int{1, 2, 3}, cfg, election.NetConfig{MinDelay: 1, MaxDelay: 3}, 1)
	if err != nil {
		t.Fatal(err)
	}
	stop := c.StartTicker(time.Millisecond)
	t.Cleanup(stop)
	lc := &liveCluster{c: c, urls: map[int]string{}, logs: &syncBuffer{}}
	logger := slog.New(slog.NewJSONHandler(lc.logs, nil))
	for _, id := range []int{1, 2, 3} {
		srv := httptest.NewServer(election.NewNodeServer(c, id, election.NodeServerOptions{Timeout: 3 * time.Second, Logger: logger}))
		t.Cleanup(srv.Close)
		lc.urls[id] = srv.URL
	}
	if !c.WaitUntil(10*time.Second, func() bool { id, _, ok := c.Leader(); return ok && c.Ready(id) }) {
		t.Fatal("no leader")
	}
	return lc
}

func do(t *testing.T, method, url, body string, hdr map[string]string) (*http.Response, string) {
	t.Helper()
	req, _ := http.NewRequest(method, url, strings.NewReader(body))
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	b, _ := io.ReadAll(resp.Body)
	resp.Body.Close()
	return resp, string(b)
}

// putRetrying writes through whichever node leads, following 421 hints
// and retrying 503/504 with the same Client and Seq.
func (lc *liveCluster) putRetrying(t *testing.T, key, value, client string, seq int) {
	t.Helper()
	target := 1
	// A deadline, not a number of tries: on a busy machine the cluster's
	// ticks, and with them the election, take longer than 100 quick tries.
	for deadline := time.Now().Add(30 * time.Second); time.Now().Before(deadline); {
		resp, _ := do(t, http.MethodPut, lc.urls[target]+"/kv/"+key, value,
			map[string]string{"X-Client-Id": client, "X-Seq": strconv.Itoa(seq)})
		switch resp.StatusCode {
		case http.StatusOK:
			return
		case http.StatusMisdirectedRequest:
			if l, _ := strconv.Atoi(resp.Header.Get("X-Raft-Leader")); l != 0 {
				target = l
				continue
			}
			target = target%3 + 1
		default:
			// 503 (node down or entry lost) or 504: try the next node.
			target = target%3 + 1
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("put %s never succeeded", key)
}

func TestKVOverHTTPAllConsistencyModes(t *testing.T) {
	lc := startLive(t)
	leader, _, _ := lc.c.Leader()
	follower := leader%3 + 1

	resp, body := do(t, http.MethodPut, lc.urls[follower]+"/kv/color", "blue", nil)
	if resp.StatusCode != http.StatusMisdirectedRequest || resp.Header.Get("X-Raft-Leader") != strconv.Itoa(leader) {
		t.Fatalf("write on a follower: %d %s %v", resp.StatusCode, body, resp.Header)
	}
	resp, body = do(t, http.MethodPut, lc.urls[leader]+"/kv/color", "blue", map[string]string{"X-Request-Id": "req-42"})
	if resp.StatusCode != 200 || resp.Header.Get("X-Request-Id") != "req-42" {
		t.Fatalf("%d %s", resp.StatusCode, body)
	}
	var w struct{ Index, Term int }
	_ = json.Unmarshal([]byte(body), &w)
	for _, mode := range []string{"linearizable", "lease", "leader-local"} {
		resp, body = do(t, http.MethodGet, lc.urls[leader]+"/kv/color?consistency="+mode, "", nil)
		if resp.StatusCode != 200 || !strings.Contains(body, `"value":"blue"`) {
			t.Fatalf("%s read: %d %s", mode, resp.StatusCode, body)
		}
	}
	// A follower read is eventually consistent: wait until it has applied.
	lc.c.WaitUntil(2*time.Second, func() bool { return lc.c.Status(follower).LastApplied >= w.Index })
	resp, body = do(t, http.MethodGet, lc.urls[follower]+"/kv/color?consistency=follower", "", nil)
	if resp.StatusCode != 200 || !strings.Contains(body, `"value":"blue"`) {
		t.Fatalf("follower read: %d %s", resp.StatusCode, body)
	}
	if resp, _ = do(t, http.MethodGet, lc.urls[follower]+"/kv/color", "", nil); resp.StatusCode != http.StatusMisdirectedRequest {
		t.Fatalf("linearizable read on a follower: %d", resp.StatusCode)
	}
	if resp, _ = do(t, http.MethodGet, lc.urls[leader]+"/kv/missing", "", nil); resp.StatusCode != 404 {
		t.Fatalf("missing key: %d", resp.StatusCode)
	}
	if resp, _ = do(t, http.MethodDelete, lc.urls[leader]+"/kv/color", "", nil); resp.StatusCode != 200 {
		t.Fatalf("delete: %d", resp.StatusCode)
	}
	if resp, _ = do(t, http.MethodPut, lc.urls[leader]+"/kv/a", "1", map[string]string{"X-Seq": "x"}); resp.StatusCode != 400 {
		t.Fatalf("bad X-Seq: %d", resp.StatusCode)
	}

	// Idempotent retry: the same (client, seq) is applied once.
	h := map[string]string{"X-Client-Id": "alice", "X-Seq": "1"}
	do(t, http.MethodPut, lc.urls[leader]+"/kv/n", "first", h)
	do(t, http.MethodPut, lc.urls[leader]+"/kv/n", "second", map[string]string{"X-Client-Id": "bob", "X-Seq": "1"})
	_, body = do(t, http.MethodPut, lc.urls[leader]+"/kv/n", "first", h)
	if !strings.Contains(body, `"duplicate":true`) {
		t.Fatalf("retry not detected: %s", body)
	}
	if _, body = do(t, http.MethodGet, lc.urls[leader]+"/kv/n", "", nil); !strings.Contains(body, `"value":"second"`) {
		t.Fatalf("retry overwrote a newer value: %s", body)
	}

	// Metrics and logs.
	_, metrics := do(t, http.MethodGet, lc.urls[leader]+"/metrics", "", nil)
	for _, want := range []string{`raft_kv_requests_total{op="put",code="200"} 4`, `raft_kv_requests_total{op="get_lease",code="200"} 1`,
		`raft_role{role="leader"} 1`, "raft_commit_latency_seconds_count", "raft_kv_request_duration_seconds_count"} {
		if !strings.Contains(metrics, want) {
			t.Errorf("missing %q", want)
		}
	}
	_, fm := do(t, http.MethodGet, lc.urls[follower]+"/metrics", "", nil)
	if !strings.Contains(fm, `raft_kv_requests_total{op="put",code="421"} 1`) {
		t.Errorf("follower did not count the misdirected write:\n%s", fm)
	}
	var line map[string]any
	for _, l := range strings.Split(lc.logs.String(), "\n") {
		if strings.Contains(l, `"request_id":"req-42"`) {
			_ = json.Unmarshal([]byte(l), &line)
		}
	}
	if line == nil || line["op"] != "put" || line["status"] != float64(200) || line["key"] != "color" || line["index"] == nil {
		t.Fatalf("log line for req-42: %v\nlogs:\n%s", line, lc.logs.String())
	}
}

// The leader crashes in the middle of a stream of writes. Clients follow
// the new leader and retry with the same (client, seq); every write ends
// up applied exactly once, on every node, including the old leader once
// it is restarted.
func TestLeaderCrashDuringHTTPWrites(t *testing.T) {
	lc := startLive(t)
	const writers, perWriter = 4, 40
	var wg sync.WaitGroup
	crashed := make(chan int, 1)
	for w := 0; w < writers; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			for i := 0; i < perWriter; i++ {
				if w == 0 && i == perWriter/2 {
					l, _, _ := lc.c.Leader()
					lc.c.Crash(l)
					crashed <- l
				}
				lc.putRetrying(t, fmt.Sprintf("w%d-%d", w, i), strconv.Itoa(i), fmt.Sprint("writer-", w), i+1)
			}
		}(w)
	}
	wg.Wait()
	old := <-crashed
	newLeader, _, _ := lc.c.Leader()
	if newLeader == old {
		t.Fatal("no new leader")
	}
	lc.c.Restart(old)
	if !lc.c.WaitUntil(5*time.Second, func() bool {
		// All three: the node that was neither leader learns the last commit
		// index only with the next heartbeat.
		want := lc.c.Status(newLeader).CommitIndex
		for _, s := range lc.c.Statuses() {
			if s.LastApplied != want {
				return false
			}
		}
		return true
	}) {
		t.Fatalf("the nodes did not catch up with leader %d: %+v", newLeader, lc.c.Statuses())
	}
	for _, id := range []int{1, 2, 3} {
		kv := lc.c.StateMachine(id)
		if len(kv) != writers*perWriter {
			t.Fatalf("node %d has %d keys, want %d", id, len(kv), writers*perWriter)
		}
	}
	_, metrics := do(t, http.MethodGet, lc.urls[newLeader]+"/metrics", "", nil)
	if strings.Contains(metrics, "raft_became_leader_total 0") || !strings.Contains(metrics, "raft_became_leader_total ") {
		t.Fatalf("new leader's metrics:\n%s", metrics)
	}
}
