//go:build integration

// Integration tests: the real HTTP service on a loopback port chosen by
// the OS (port 0). The cluster runs on the wall clock here (the network
// and disks are simulated, a few milliseconds per write), so the tests
// wait for conditions with a deadline and never assert a speed. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"encoding/json"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	repl "tutorials/system-design/databases/replication-read-replicas"
	"tutorials/system-design/databases/replication-read-replicas/internal/sim"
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
	t    *testing.T
	svc  *repl.Service
	url  string
	logs *syncBuffer
}

func newEnv(t *testing.T, mutate func(*repl.ServiceConfig)) *env {
	t.Helper()
	logs := &syncBuffer{}
	cfg := repl.ServiceConfig{Replicas: 3, LeaseTTL: 300 * time.Millisecond, LagThreshold: 5 * time.Second,
		Logger: slog.New(slog.NewJSONHandler(logs, nil))}
	if mutate != nil {
		mutate(&cfg)
	}
	svc := repl.NewService(cfg)
	srv := httptest.NewServer(svc.Handler()) // binds 127.0.0.1:0
	t.Cleanup(func() {
		srv.Close()
		svc.Close()
	})
	return &env{t: t, svc: svc, url: srv.URL, logs: logs}
}

type answer struct {
	code   int
	header http.Header
	body   map[string]any
	raw    string
}

func (e *env) do(method, path, body string, hdr ...string) answer {
	e.t.Helper()
	req, err := http.NewRequest(method, e.url+path, strings.NewReader(body))
	if err != nil {
		e.t.Fatal(err)
	}
	for i := 0; i+1 < len(hdr); i += 2 {
		req.Header.Set(hdr[i], hdr[i+1])
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	a := answer{code: resp.StatusCode, header: resp.Header, raw: string(raw)}
	_ = json.Unmarshal(raw, &a.body)
	return a
}

func (e *env) metrics() string { return e.do("GET", "/metrics", "").raw }

// eventually retries f until it returns true or 10 s pass.
func (e *env) eventually(what string, f func() bool) {
	e.t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for !f() {
		if time.Now().After(deadline) {
			e.t.Fatalf("timed out waiting for: %s", what)
		}
		time.Sleep(10 * time.Millisecond)
	}
}

func num(a answer, k string) float64 {
	v, _ := a.body[k].(float64)
	return v
}

func TestQuorumWriteSessionTokenAndReads(t *testing.T) {
	e := newEnv(t, nil)
	w := e.do("PUT", "/kv/cart:7?mode=quorum", "1 book")
	if w.code != 200 || num(w, "acks") < 2 || w.body["node"] != "primary" || num(w, "epoch") != 1 {
		t.Fatalf("PUT = %d %s", w.code, w.raw)
	}
	token := w.header.Get("X-Session-LSN")
	if token != strconv.Itoa(int(num(w, "lsn"))) {
		t.Fatalf("token %q for LSN %v", token, w.body["lsn"])
	}
	// A quorum write is on 2 of 3 replicas when acknowledged: a session
	// read never needs the primary for it once one has applied it.
	g := e.do("GET", "/kv/cart:7?consistency=session", "", "X-Session-LSN", token)
	if g.code != 200 || g.body["value"] != "1 book" || g.header.Get("X-Served-By") == "" {
		t.Fatalf("session GET = %d %s", g.code, g.raw)
	}
	if num(g, "version_lsn") < num(w, "lsn") || g.header.Get("X-Session-LSN") != token {
		t.Fatalf("session read older than its token: %s", g.raw)
	}
	s := e.do("GET", "/kv/cart:7?consistency=strong", "")
	if s.code != 200 || s.body["node"] != "primary" || s.body["stale"] != false {
		t.Fatalf("strong GET = %s", s.raw)
	}
	// Without a consistency parameter, a request with a token is a session read.
	d := e.do("GET", "/kv/cart:7", "", "X-Session-LSN", token)
	if d.body["consistency"] != "session" {
		t.Fatalf("default with token = %s", d.raw)
	}
	if m := e.do("GET", "/kv/nothing-here?consistency=strong", ""); m.code != 404 || m.body["found"] != false {
		t.Fatalf("missing key = %d %s", m.code, m.raw)
	}
}

func TestStaleReadFromADelayedReplicaAndTheSessionThatAvoidsIt(t *testing.T) {
	e := newEnv(t, nil)
	w := e.do("PUT", "/kv/profile?mode=semisync", "v1")
	if w.code != 200 {
		t.Fatal(w.raw)
	}
	e.eventually("every replica applied v1", func() bool {
		r := e.do("GET", "/replicas", "")
		for _, n := range r.body["nodes"].([]any) {
			if n.(map[string]any)["lag_bytes"].(float64) != 0 {
				return false
			}
		}
		return true
	})
	for _, n := range []string{"replica-2", "replica-3"} {
		if a := e.do("POST", "/admin/delay?node="+n+"&apply_delay_ms=60000", ""); a.code != 200 {
			t.Fatal(a.raw)
		}
	}
	w = e.do("PUT", "/kv/profile", "v2")
	token := w.header.Get("X-Session-LSN")
	e.eventually("replica-1 applied v2", func() bool {
		r := e.do("GET", "/replicas", "")
		for _, n := range r.body["nodes"].([]any) {
			m := n.(map[string]any)
			if m["id"] == "replica-1" {
				return m["applied_lsn"].(float64) >= num(w, "lsn")
			}
		}
		return false
	})
	stale := 0
	for i := 0; i < 6; i++ {
		g := e.do("GET", "/kv/profile?consistency=any", "")
		if g.body["stale"] == true {
			stale++
			if g.body["value"] != "v1" || g.body["node"] == "replica-1" {
				t.Fatalf("stale read %s", g.raw)
			}
		}
		s := e.do("GET", "/kv/profile?consistency=session", "", "X-Session-LSN", token)
		if s.body["value"] != "v2" {
			t.Fatalf("session read saw %s", s.raw)
		}
	}
	if stale == 0 {
		t.Fatal("a lag-blind read never hit the delayed replicas")
	}
	m := e.metrics()
	if sim.SumMetricWhere(m, "repl_stale_reads_total", `consistency="any"`) != float64(stale) ||
		sim.SumMetricWhere(m, "repl_stale_reads_total", `consistency="session"`) != 0 {
		t.Fatalf("stale read counters:\n%s", m)
	}
	// /replicas shows the lag of the delayed replicas in bytes and seconds.
	r := e.do("GET", "/replicas", "")
	for _, n := range r.body["nodes"].([]any) {
		m := n.(map[string]any)
		if m["id"] == "replica-2" && (m["lag_bytes"].(float64) == 0 || m["lag_seconds"].(float64) <= 0) {
			t.Fatalf("replica-2 lag not reported: %v", m)
		}
	}
}

func TestPrimaryCrashFailsOverAndWritesResume(t *testing.T) {
	e := newEnv(t, nil)
	if w := e.do("PUT", "/kv/a?mode=quorum", "1"); w.code != 200 {
		t.Fatal(w.raw)
	}
	if a := e.do("POST", "/admin/crash?node=primary", ""); a.code != 200 {
		t.Fatal(a.raw)
	}
	refused := 0
	var w answer
	e.eventually("a write accepted by the new primary", func() bool {
		w = e.do("PUT", "/kv/a?mode=quorum", "2")
		if w.code == 503 {
			refused++
			if w.header.Get("Retry-After") == "" || w.body["retry"] != true {
				t.Fatalf("refusal without Retry-After: %s", w.raw)
			}
		}
		return w.code == 200
	})
	if num(w, "epoch") != 2 || w.body["node"] == "primary" || refused == 0 {
		t.Fatalf("after failover: %s (refused %d)", w.raw, refused)
	}
	g := e.do("GET", "/kv/a?consistency=strong", "")
	if g.body["value"] != "2" {
		t.Fatalf("read after failover: %s", g.raw)
	}
	m := e.metrics()
	for _, want := range []string{"repl_failovers_total 1", "repl_epoch 2", `repl_node_up{node="primary",role="primary"} 0`,
		`repl_node_up{node="replica-1",role="primary"} 1`} {
		if !strings.Contains(m, want+"\n") {
			t.Fatalf("missing %q in\n%s", want, m)
		}
	}
	// The old primary comes back as a replica of the new one.
	if a := e.do("POST", "/admin/restart?node=primary", ""); a.code != 200 {
		t.Fatal(a.raw)
	}
	e.eventually("the old primary rejoined as a replica and caught up", func() bool {
		r := e.do("GET", "/replicas", "")
		for _, n := range r.body["nodes"].([]any) {
			m := n.(map[string]any)
			if m["id"] == "primary" {
				return m["role"] == "replica" && m["up"] == true && m["lag_bytes"].(float64) == 0
			}
		}
		return false
	})
}

func TestPartitionedPrimaryIsFencedAndRejoins(t *testing.T) {
	e := newEnv(t, nil)
	e.do("PUT", "/kv/x?mode=quorum", "before")
	if a := e.do("POST", "/admin/partition?node=primary", ""); a.code != 200 {
		t.Fatal(a.raw)
	}
	e.eventually("a new primary in epoch 2", func() bool {
		return num(e.do("GET", "/replicas", ""), "epoch") == 2
	})
	// The winner replays its backlog before it takes writes: until then
	// writes are refused with 503 and Retry-After.
	var w answer
	e.eventually("a write on the new primary", func() bool {
		w = e.do("PUT", "/kv/x?mode=quorum", "after")
		return w.code == 200
	})
	if w.body["node"] == "primary" || num(w, "epoch") != 2 {
		t.Fatalf("write after the election: %s", w.raw)
	}
	e.do("POST", "/admin/heal", "")
	e.eventually("the old primary stepped down and caught up", func() bool {
		r := e.do("GET", "/replicas", "")
		for _, n := range r.body["nodes"].([]any) {
			m := n.(map[string]any)
			if m["id"] == "primary" {
				return m["role"] == "replica" && m["epoch"].(float64) == 2 && m["lag_bytes"].(float64) == 0
			}
		}
		return false
	})
}

func TestBadRequestsAndAdminErrors(t *testing.T) {
	e := newEnv(t, nil)
	for _, c := range []struct {
		method, path, body string
		hdr                []string
		code               int
	}{
		{"PUT", "/kv/a?mode=paxos", "v", nil, 400},
		{"PUT", "/kv/a", "v", []string{"X-Session-LSN", "abc"}, 400},
		{"PUT", "/kv/a", strings.Repeat("x", 64<<10+1), nil, 413},
		{"GET", "/kv/a?consistency=linearizable", "", nil, 400},
		{"GET", "/kv/a?consistency=session", "", []string{"X-Session-LSN", "-1"}, 400},
		{"POST", "/admin/crash?node=nobody", "", nil, 400},
		{"POST", "/admin/delay?node=replica-1&apply_delay_ms=soon", "", nil, 400},
		{"POST", "/admin/delay?node=replica-1&apply_delay_ms=10000000000000", "", nil, 400}, // overflows time.Duration
		{"POST", "/admin/explode", "", nil, 404},
		{"DELETE", "/kv/a", "", nil, 405},
	} {
		if a := e.do(c.method, c.path, c.body, c.hdr...); a.code != c.code {
			t.Errorf("%s %s = %d %s, want %d", c.method, c.path, a.code, a.raw, c.code)
		}
	}
	if !strings.Contains(e.metrics(), `http_requests_total{route="/kv/{key}",code="400"} 4`) {
		t.Fatalf("400s not counted:\n%s", e.metrics())
	}
}

func TestRequestIDsInHeadersAndJSONLogs(t *testing.T) {
	e := newEnv(t, nil)
	a := e.do("PUT", "/kv/k", "v", "X-Request-Id", "client-abc")
	b := e.do("GET", "/kv/k?consistency=strong", "")
	if a.header.Get("X-Request-Id") != "client-abc" || !strings.HasPrefix(b.header.Get("X-Request-Id"), "rr-") {
		t.Fatalf("ids %q %q", a.header.Get("X-Request-Id"), b.header.Get("X-Request-Id"))
	}
	var lines []map[string]any
	for _, l := range strings.Split(strings.TrimSpace(e.logs.String()), "\n") {
		var m map[string]any
		if err := json.Unmarshal([]byte(l), &m); err != nil {
			t.Fatalf("log line is not JSON: %q", l)
		}
		lines = append(lines, m)
	}
	if len(lines) != 2 || lines[0]["request_id"] != "client-abc" || lines[0]["mode"] != "async" ||
		lines[1]["request_id"] != b.header.Get("X-Request-Id") || lines[1]["consistency"] != "strong" {
		t.Fatalf("logs:\n%s", e.logs.String())
	}
}

func TestHealthAndMetricsAddUp(t *testing.T) {
	e := newEnv(t, nil)
	if h := e.do("GET", "/health", ""); h.code != 200 {
		t.Fatal(h.raw)
	}
	for i := 0; i < 5; i++ {
		e.do("PUT", "/kv/k"+strconv.Itoa(i)+"?mode=semisync", "v")
		e.do("GET", "/kv/k"+strconv.Itoa(i)+"?consistency=any", "")
	}
	m := e.metrics()
	for _, want := range []string{
		`repl_commits_total{mode="semisync",result="committed"} 5`,
		`repl_commit_duration_seconds_count{mode="semisync"} 5`,
		`repl_pending_commits 0`,
		`repl_semisync_degraded 0`,
		`# TYPE repl_lag_bytes gauge`,
		`repl_wal_shipped_bytes_total `,
	} {
		if !strings.Contains(m, want) {
			t.Fatalf("missing %q in\n%s", want, m)
		}
	}
	if sim.SumMetricWhere(m, "repl_reads_total", `consistency="any"`) != 5 {
		t.Fatalf("reads:\n%s", m)
	}
}

// A short real run of the load-test client: concurrent sessions, every
// session read checked against the session's own writes.
func TestConcurrentSessionsOverRealHTTP(t *testing.T) {
	for _, m := range repl.Modes {
		r, err := sim.RunHTTP(m, 8, 40)
		if err != nil {
			t.Fatal(err)
		}
		if err := r.Check(); err != nil {
			t.Fatal(err)
		}
		if r.Puts == 0 || r.Gets == 0 {
			t.Fatalf("%v: %d puts %d gets", m, r.Puts, r.Gets)
		}
	}
}

// A body that ends before its Content-Length must not be stored as a
// shorter value.
func TestAValueThatIsCutOffIsNotStored(t *testing.T) {
	e := newEnv(t, nil)
	conn, err := net.Dial("tcp", strings.TrimPrefix(e.url, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_, _ = io.WriteString(conn, "PUT /kv/cut HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\nhalf")
	_ = conn.(*net.TCPConn).CloseWrite()
	raw, _ := io.ReadAll(conn)
	if !strings.HasPrefix(string(raw), "HTTP/1.1 400 ") {
		t.Fatalf("answer %q", raw)
	}
	if g := e.do("GET", "/kv/cut?consistency=strong", ""); g.code != 404 {
		t.Fatalf("stored: %s", g.raw)
	}
}

// Every node keeps a bounded piece of WAL, however much is written.
func TestTheServiceBoundsItsWAL(t *testing.T) {
	e := newEnv(t, nil)
	value := strings.Repeat("x", 60_000)
	for i := 0; i < 90; i++ { // 5.4 MB
		if w := e.do("PUT", "/kv/one", value); w.code != 200 {
			t.Fatal(w.raw)
		}
	}
	e.eventually("every node keeps 4 MB of WAL at most", func() bool {
		m := e.metrics()
		for _, id := range e.svc.Cluster().Nodes() {
			v := sim.SumMetricWhere(m, "repl_wal_retained_bytes", `node="`+id+`"`)
			if v == 0 || v > repl.DefaultWALRetain {
				return false
			}
		}
		return true
	})
}

// A partition: one node takes writes at a time, whatever roles say; a
// promotion that could make a second primary is refused; and a session whose
// write the failover lost is told so.
func TestPartitionShowsOneWriterAndASessionLearnsItsWriteIsLost(t *testing.T) {
	e := newEnv(t, func(cfg *repl.ServiceConfig) { cfg.LeaseTTL = 4 * time.Second })
	e.do("PUT", "/kv/x?mode=quorum", "before")
	e.do("POST", "/admin/partition?node=primary", "")
	w := e.do("PUT", "/kv/x", "mine") // async: only on the cut-off primary
	token := w.header.Get("X-Session-LSN")
	if w.code != 200 || w.body["node"] != "primary" {
		t.Fatalf("PUT = %d %s", w.code, w.raw)
	}
	if p := e.do("POST", "/admin/promote?node=replica-1", ""); p.code != 409 {
		t.Fatalf("promoted beside a primary that may be writing: %d %s", p.code, p.raw)
	}
	e.eventually("a new primary takes writes", func() bool {
		m := e.metrics()
		if n := sim.SumMetricWhere(m, "repl_accepts_writes", ""); n > 1 {
			t.Fatalf("%v nodes accept writes", n)
		}
		return sim.SumMetricWhere(m, "repl_accepts_writes", `node="replica`) == 1
	})
	if n := sim.SumMetricWhere(e.metrics(), "repl_node_up", `role="primary"`); n != 2 {
		t.Fatalf("the cut-off primary keeps its role until the network heals: %v", n)
	}
	g := e.do("GET", "/kv/x?consistency=session", "", "X-Session-LSN", token)
	if g.code != 409 || g.header.Get("Retry-After") != "" {
		t.Fatalf("session read for a lost write = %d %s", g.code, g.raw)
	}
	if g = e.do("GET", "/kv/x?consistency=strong", ""); g.body["value"] != "before" {
		t.Fatalf("strong read = %s", g.raw)
	}
}
