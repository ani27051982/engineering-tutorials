//go:build integration

// Package integration runs the sticky proxy in front of real backends over
// localhost HTTP (port 0 everywhere), breaks backends on purpose and checks
// responses, headers, cookies, session state, long-lived connections,
// /metrics and the JSON logs. Drains run on a manual clock, so deadlines
// pass without sleeping. Run with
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
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	sticky "tutorials/system-design/scalability/sticky-sessions"
	"tutorials/system-design/scalability/sticky-sessions/internal/sim"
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
	c     *sticky.Cluster
	url   string
	clock *sticky.ManualClock
	logs  *syncBuffer
}

func newEnv(t *testing.T, cfg sticky.ClusterConfig) *env {
	t.Helper()
	e := &env{clock: sticky.NewManualClock(sticky.Epoch), logs: &syncBuffer{}}
	if cfg.Clock == nil {
		cfg.Clock = e.clock
	}
	if cfg.Backends == 0 {
		cfg.Backends = 4
	}
	seq := 0
	var mu sync.Mutex
	cfg.NewSessionID = func() string {
		mu.Lock()
		defer mu.Unlock()
		seq++
		return fmt.Sprintf("test-%04d", seq)
	}
	cfg.Logger = slog.New(slog.NewJSONHandler(e.logs, nil))
	c, err := sticky.StartCluster(cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(c.Close)
	front := httptest.NewServer(c.Proxy.Handler())
	t.Cleanup(front.Close)
	e.c, e.url = c, front.URL
	return e
}

// browser keeps cookies like a browser would.
type browser struct {
	t       *testing.T
	base    string
	ip      string
	header  http.Header // sent with every request
	cookies map[string]string
}

func (e *env) browser(t *testing.T) *browser {
	return &browser{t: t, base: e.url, cookies: map[string]string{}}
}

type reply struct {
	code    int
	header  http.Header
	view    sticky.SessionView
	cookies map[string]string
}

func (b *browser) do(method, path string) reply {
	b.t.Helper()
	req, _ := http.NewRequest(method, b.base+path, nil)
	for k, v := range b.header {
		req.Header[k] = v
	}
	for k, v := range b.cookies {
		req.AddCookie(&http.Cookie{Name: k, Value: v})
	}
	if b.ip != "" {
		req.Header.Set("X-Forwarded-For", b.ip)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		b.t.Fatalf("%s %s: %v", method, path, err)
	}
	defer resp.Body.Close()
	r := reply{code: resp.StatusCode, header: resp.Header, cookies: map[string]string{}}
	for _, ck := range resp.Cookies() {
		b.cookies[ck.Name] = ck.Value
		r.cookies[ck.Name] = ck.Value
	}
	data, _ := io.ReadAll(resp.Body)
	if resp.StatusCode == http.StatusOK {
		if err := json.Unmarshal(data, &r.view); err != nil {
			b.t.Fatalf("%s %s: %v in %s", method, path, err, data)
		}
	}
	return r
}

func (b *browser) write(item string) reply {
	b.t.Helper()
	r := b.do("POST", "/session/items?item="+item)
	if r.code != http.StatusOK {
		b.t.Fatalf("write %s: status %d", item, r.code)
	}
	return r
}

func (e *env) metrics(t *testing.T) string {
	t.Helper()
	resp, err := http.Get(e.url + "/metrics")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return string(data)
}

func TestCookieAffinityHeadersAndState(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true})
	b := e.browser(t)
	first := b.write("a")
	if first.cookies["sid"] == "" || !strings.HasPrefix(first.cookies[sticky.CookieName], "v1.k1."+first.view.Backend+".") {
		t.Fatalf("cookies: %v", first.cookies)
	}
	if first.header.Get(sticky.HeaderRequestID) == "" || first.header.Get(sticky.HeaderBackend) != first.view.Backend || first.header.Get(sticky.HeaderReason) != "new" {
		t.Fatalf("headers: %v", first.header)
	}
	for i := 2; i <= 5; i++ {
		r := b.write(fmt.Sprint("item", i))
		if r.view.Backend != first.view.Backend || r.view.Version != uint64(i) || r.view.Source != sticky.SourceLocal || len(r.cookies) != 0 {
			t.Fatalf("write %d: %+v cookies %v", i, r.view, r.cookies)
		}
	}
	// The secondary named in the cookie holds a synchronous replica.
	parts := strings.Split(b.cookies[sticky.CookieName], ".")
	if v, src := replicaVersion(t, e, parts[3], b.cookies["sid"]); v != 5 || src != "replica" {
		t.Fatalf("replica on %s: v%d %s", parts[3], v, src)
	}
}

// replicaVersion reads a session straight from a backend's internal API.
func replicaVersion(t *testing.T, e *env, node, sid string) (uint64, string) {
	t.Helper()
	resp, err := http.Get(e.c.Pool.URL(node) + "/internal/sessions/" + sid)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return 0, resp.Status
	}
	var s sticky.Session
	_ = json.NewDecoder(resp.Body).Decode(&s)
	if s.Replica {
		return s.Version, "replica"
	}
	return s.Version, "owned"
}

func TestTamperedCookieIsIgnoredAndCounted(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true})
	b := e.browser(t)
	home := b.write("a").view.Backend
	b.write("b")
	parts := strings.Split(b.cookies[sticky.CookieName], ".")
	target := "b1"
	if home == "b1" || parts[3] == "b1" {
		target = "b2"
		if home == "b2" || parts[3] == "b2" {
			target = "b3"
		}
	}
	parts[2] = target
	b.cookies[sticky.CookieName] = strings.Join(parts, ".")
	r := b.do("GET", "/session")
	if r.header.Get(sticky.HeaderReason) != "tampered" || r.view.Version != 2 || r.cookies[sticky.CookieName] == "" {
		t.Fatalf("tampered: reason %s %+v", r.header.Get(sticky.HeaderReason), r.view)
	}
	if !strings.Contains(e.metrics(t), `sticky_cookie_rejected_total{reason="tampered"} 1`) {
		t.Fatal("rejection not counted")
	}
}

func TestSourceIPHashFromForwardedFor(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "source-ip", Replication: sticky.ReplicateSync, Migrate: true, TrustForwardedFor: true})
	nat := map[string]bool{}
	for i := 0; i < 20; i++ {
		b := e.browser(t)
		b.ip = "198.51.100.7"
		nat[b.write("x").view.Backend] = true
	}
	if len(nat) != 1 {
		t.Fatalf("users behind one NAT address spread over %v", nat)
	}
	spread := map[string]bool{}
	for i := 0; i < 40; i++ {
		b := e.browser(t)
		b.ip = fmt.Sprintf("203.0.113.%d", i+1)
		spread[b.write("x").view.Backend] = true
	}
	if len(spread) < 3 {
		t.Fatalf("40 distinct addresses used only %v", spread)
	}
}

func TestCrashFailoverByReplicationMode(t *testing.T) {
	for _, c := range []struct {
		repl       sticky.Replication
		wantV      uint64
		wantSource sticky.Source
	}{
		{sticky.ReplicateNone, 0, sticky.SourceLost},
		{sticky.ReplicateSync, 3, sticky.SourceReplica},
	} {
		t.Run(string(c.repl), func(t *testing.T) {
			e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Replication: c.repl, Migrate: true})
			b := e.browser(t)
			home := b.write("a").view.Backend
			b.write("b")
			b.write("c")
			if err := e.c.Kill(home); err != nil {
				t.Fatal(err)
			}
			r := b.do("GET", "/session")
			if r.code != http.StatusOK || r.view.Backend == home || r.view.Version != c.wantV || r.view.Source != c.wantSource || r.header.Get(sticky.HeaderReason) != "failover" {
				t.Fatalf("after crash: %d %+v reason %s", r.code, r.view, r.header.Get(sticky.HeaderReason))
			}
			m := e.metrics(t)
			for _, want := range []string{
				fmt.Sprintf(`sticky_backend_down_total{backend=%q,cause="refused"} 1`, home),
				`sticky_retries_total{outcome="retried"} 1`,
				fmt.Sprintf(`sticky_backend_state{backend=%q,state="down"} 1`, home),
			} {
				if !strings.Contains(m, want) {
					t.Errorf("metrics missing %s", want)
				}
			}
		})
	}
}

// Async replication acknowledges before the copy lands: a crash inside the
// lag loses the newest writes, and the user sees an older cart.
func TestAsyncReplicaCanBeStale(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Replication: sticky.ReplicateAsync, AsyncDelay: 400 * time.Millisecond, Migrate: true})
	b := e.browser(t)
	home := b.write("a").view.Backend
	time.Sleep(900 * time.Millisecond) // v1 reaches the replica
	b.write("b")
	b.write("c")
	_ = e.c.Kill(home) // v2 and v3 are still waiting out the lag
	r := b.do("GET", "/session")
	if r.view.Version != 1 || r.view.Source != sticky.SourceReplica {
		t.Fatalf("want the stale replica (v1), got %+v", r.view)
	}
}

// A crashed backend also breaks the connections that the proxy keeps to it.
// A read that runs into one is sent again on a new connection. A write is
// not, because the backend may have carried it out before it died. Bug: a
// client's Idempotency-Key made Go's transport send a write again all the same.
func TestBrokenKeptConnectionRepeatsReadsOnly(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Backends: 1})
	var mu sync.Mutex
	calls := map[string]int{} // per method, how many requests arrived
	seen := map[string]bool{} // connections that have answered once
	key := ""                 // the last Idempotency-Key that arrived
	backend := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		calls[r.Method]++
		key = r.Header.Get("Idempotency-Key")
		used := seen[r.RemoteAddr]
		seen[r.RemoteAddr] = true
		mu.Unlock()
		if used {
			panic(http.ErrAbortHandler) // the connection breaks without an answer
		}
		fmt.Fprint(w, "{}")
	}))
	defer backend.Close()
	e.c.Pool.Add("b1", backend.URL)
	b := e.browser(t)
	if r := b.do("GET", "/session"); r.code != http.StatusOK { // opens the connection
		t.Fatalf("first read: %d", r.code)
	}
	if r := b.do("GET", "/session"); r.code != http.StatusOK {
		t.Errorf("a read on a broken connection: %d", r.code)
	}
	if r := b.do("POST", "/session/items?item=a"); r.code != http.StatusBadGateway {
		t.Errorf("a write on a broken connection: %d", r.code)
	}
	b.do("GET", "/session")
	b.header = http.Header{"Idempotency-Key": {"k-1"}}
	if r := b.do("POST", "/session/items?item=b"); r.code != http.StatusBadGateway {
		t.Errorf("a write with an idempotency key on a broken connection: %d", r.code)
	}
	mu.Lock()
	defer mu.Unlock()
	if calls["GET"] != 4 || calls["POST"] != 2 || key != "k-1" {
		t.Errorf("requests at the backend: %v (last key %q), want 4 reads and 2 writes", calls, key)
	}
}

// Ring affinity: after a crash the session fails over to its replica; when
// the node comes back (empty) the session goes home and is pulled back.
func TestSwitchBackAfterRestartPullsTheSession(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "consistent-hash", Replication: sticky.ReplicateSync, Migrate: true})
	b := e.browser(t)
	home := b.write("a").view.Backend
	b.write("b")
	_ = e.c.Kill(home)
	away := b.write("c")
	if away.view.Backend == home || away.view.Version != 3 {
		t.Fatalf("failover: %+v", away.view)
	}
	if err := e.c.Restart(home); err != nil {
		t.Fatal(err)
	}
	e.c.CheckHealth()
	back := b.do("GET", "/session")
	if back.view.Backend != home || back.view.Version != 3 || back.view.Source != sticky.SourcePulled {
		t.Fatalf("switch back: %+v", back.view)
	}
	// The same, without migration: the restarted node is empty and the cart is gone.
	e2 := newEnv(t, sticky.ClusterConfig{Method: "consistent-hash", Replication: sticky.ReplicateSync, Migrate: false})
	b2 := e2.browser(t)
	home2 := b2.write("a").view.Backend
	_ = e2.c.Kill(home2)
	b2.write("b")
	_ = e2.c.Restart(home2)
	e2.c.CheckHealth()
	if r := b2.do("GET", "/session"); r.view.Backend != home2 || r.view.Source != sticky.SourceLost {
		t.Fatalf("without migration: %+v", r.view)
	}
}

func TestUpgradeEchoPushAndConnectionTable(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true})
	b := e.browser(t)
	home := b.write("a").view.Backend
	conn, rd := openStream(t, e, b, "alice")
	fmt.Fprintln(conn, "ping")
	if line, _ := rd.ReadString('\n'); strings.TrimSpace(line) != home+": ping" {
		t.Fatalf("echo %q", line)
	}
	if on := e.c.Proxy.Conns().OnNode(home); len(on) != 1 || on[0].User != "alice" {
		t.Fatalf("connection table %v", on)
	}
	resp, err := http.Post(e.url+"/push/alice", "text/plain", strings.NewReader("hi"))
	if err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("push %v %v", resp, err)
	}
	resp.Body.Close()
	if line, _ := rd.ReadString('\n'); strings.TrimSpace(line) != "push: hi" {
		t.Fatalf("push line %q", line)
	}
	if resp, _ := http.Post(e.url+"/push/nobody", "text/plain", nil); resp.StatusCode != http.StatusNotFound {
		t.Fatalf("push to nobody: %d", resp.StatusCode)
	}
	conn.Close()
	waitFor(t, func() bool { return e.c.Proxy.Conns().Len() == 0 }, "the closed connection to leave the table")
	if !strings.Contains(e.metrics(t), fmt.Sprintf(`sticky_connections_total{backend=%q} 1`, home)) {
		t.Fatal("upgrade not counted")
	}
}

func openStream(t *testing.T, e *env, b *browser, user string) (net.Conn, *bufio.Reader) {
	t.Helper()
	conn, err := net.Dial("tcp", strings.TrimPrefix(e.url, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.Close() })
	var cookies []string
	for k, v := range b.cookies {
		cookies = append(cookies, k+"="+v)
	}
	fmt.Fprintf(conn, "GET /stream?user=%s HTTP/1.1\r\nHost: t\r\nConnection: Upgrade\r\nUpgrade: %s\r\nCookie: %s\r\n\r\n", user, sticky.UpgradeProtocol, strings.Join(cookies, "; "))
	_ = conn.SetReadDeadline(time.Now().Add(10 * time.Second))
	rd := bufio.NewReader(conn)
	resp, err := http.ReadResponse(rd, nil)
	if err != nil || resp.StatusCode != http.StatusSwitchingProtocols {
		t.Fatalf("upgrade: %v %v", resp, err)
	}
	return conn, rd
}

func waitFor(t *testing.T, cond func() bool, what string) {
	t.Helper()
	for i := 0; i < 2000; i++ {
		if cond() {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

func TestDrainKeepsExistingAvoidsNewAndClosesConnections(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true})
	alice := e.browser(t)
	home := alice.write("a").view.Backend
	conn, rd := openStream(t, e, alice, "alice")
	resp, err := http.Post(e.url+"/admin/drain?node="+home+"&max=30s", "", nil)
	if err != nil || resp.StatusCode != http.StatusOK {
		t.Fatalf("drain: %v %v", resp, err)
	}
	resp.Body.Close()
	if r := alice.write("b"); r.view.Backend != home {
		t.Fatalf("existing session left its draining backend: %+v", r.view)
	}
	for i := 0; i < 8; i++ {
		if r := e.browser(t).write("x"); r.view.Backend == home {
			t.Fatal("a new session landed on the draining backend")
		}
	}
	if ev := e.c.CheckHealth(); len(ev) != 0 {
		t.Fatalf("drain ended early: %+v", ev)
	}
	e.clock.Advance(31 * time.Second)
	ev := e.c.CheckHealth()
	if len(ev) != 1 || ev[0].Node != home || ev[0].Reason != "deadline" {
		t.Fatalf("drain end: %+v", ev)
	}
	if line, _ := rd.ReadString('\n'); strings.TrimSpace(line) != "bye: draining" {
		t.Fatalf("goodbye %q", line)
	}
	if _, err := rd.ReadString('\n'); err == nil {
		t.Fatal("the connection should be closed after the goodbye")
	}
	conn.Close()
	r := alice.do("GET", "/session")
	if r.view.Backend == home || r.view.Version != 2 {
		t.Fatalf("after the drain: %+v", r.view)
	}
	if !strings.Contains(e.metrics(t), `sticky_drains_total{reason="deadline"} 1`) {
		t.Fatal("drain not counted")
	}
	resp, _ = http.Post(e.url+"/admin/drain?node="+home, "", nil)
	if resp.StatusCode != http.StatusConflict {
		t.Fatalf("draining a drained node: %d", resp.StatusCode)
	}
}

func TestBoundedSpillServesElsewhereButKeepsStateAtTheOwner(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "bounded", Bound: 1.25, Replication: sticky.ReplicateSync, Migrate: true})
	b := e.browser(t)
	owner := b.write("a").view.Backend
	for i := 0; i < 20; i++ {
		e.c.Pool.Acquire(owner) // the owner is busy
	}
	r := b.write("b")
	if r.view.Backend == owner || r.view.Owner != owner || r.view.Version != 2 || r.header.Get(sticky.HeaderReason) != "spill" {
		t.Fatalf("spill: %+v reason %s", r.view, r.header.Get(sticky.HeaderReason))
	}
	if v, src := replicaVersion(t, e, r.view.Backend, b.cookies["sid"]); src == "owned" {
		t.Fatalf("the spill node took the session (v%d)", v)
	}
	for i := 0; i < 20; i++ {
		e.c.Pool.Release(owner)
	}
	if r := b.write("c"); r.view.Backend != owner || r.view.Version != 3 || r.view.Source != sticky.SourceLocal {
		t.Fatalf("back home: %+v", r.view)
	}
}

func TestNoBackendAnswers503(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Backends: 2, Method: "session-hash", Replication: sticky.ReplicateSync, Migrate: true})
	_ = e.c.Kill("b1")
	_ = e.c.Kill("b2")
	e.c.CheckHealth()
	r := e.browser(t).do("GET", "/session")
	if r.code != http.StatusServiceUnavailable || r.header.Get("Retry-After") == "" {
		t.Fatalf("got %d %v", r.code, r.header)
	}
	resp, _ := http.Get(e.url + "/health")
	if resp.StatusCode != http.StatusServiceUnavailable {
		t.Fatalf("/health with nothing up: %d", resp.StatusCode)
	}
}

func TestMetricsAndJSONLogs(t *testing.T) {
	e := newEnv(t, sticky.ClusterConfig{Method: "cookie", Replication: sticky.ReplicateSync, Migrate: true})
	b := e.browser(t)
	r := b.write("a")
	m := e.metrics(t)
	for _, want := range []string{
		"# TYPE sticky_requests_total counter",
		fmt.Sprintf(`sticky_requests_total{backend=%q,code="200"} 1`, r.view.Backend),
		`sticky_routing_decisions_total{method="cookie",reason="new"} 1`,
		"# TYPE sticky_request_duration_seconds histogram",
		fmt.Sprintf(`sticky_request_duration_seconds_count{backend=%q} 1`, r.view.Backend),
		fmt.Sprintf(`sticky_active_sessions{backend=%q} 1`, r.view.Backend),
		`sticky_backend_state{backend="b1",state="up"} 1`,
		"sticky_load_cv ",
		"sticky_stick_table_entries 1",
	} {
		if !strings.Contains(m, want) {
			t.Errorf("metrics missing %q", want)
		}
	}
	rid := r.header.Get(sticky.HeaderRequestID)
	var found bool
	for _, line := range strings.Split(strings.TrimSpace(e.logs.String()), "\n") {
		var rec map[string]any
		if err := json.Unmarshal([]byte(line), &rec); err != nil {
			t.Fatalf("log line is not JSON: %s", line)
		}
		if rec["msg"] == "request" && rec["request_id"] == rid {
			found = true
			if rec["backend"] != r.view.Backend || rec["reason"] != "new" || rec["status"] != float64(200) {
				t.Errorf("log record %v", rec)
			}
		}
	}
	if !found {
		t.Fatalf("no request log line for %s in\n%s", rid, e.logs.String())
	}
	if strings.Contains(e.logs.String(), b.cookies["sid"]) {
		t.Error("the raw session id must not be logged")
	}
	// A caller-supplied request id is propagated.
	req, _ := http.NewRequest("GET", e.url+"/session", nil)
	req.Header.Set(sticky.HeaderRequestID, "caller-42")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.Header.Get(sticky.HeaderRequestID) != "caller-42" {
		t.Fatalf("request id %q", resp.Header.Get(sticky.HeaderRequestID))
	}
}

// A short version of the real HTTP load test of make load-test.
func TestRealHTTPLoadRun(t *testing.T) {
	for _, method := range []string{"cookie", "consistent-hash"} {
		res, err := sim.RunHTTP(method, 8, 100, 1000)
		if err != nil {
			t.Fatal(err)
		}
		if err := res.Check(); err != nil {
			t.Fatalf("%s: %v", method, err)
		}
	}
}
