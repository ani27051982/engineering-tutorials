// Unit tests for observability.go and cluster_http.go: GET /metrics, request
// ids and structured logs, and the cluster endpoints over HTTP with their
// error mapping.
//
// Author: Animesh Kumar Dubey

package dcache

import (
	"bytes"
	"encoding/json"
	"errors"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestNodeMetricsEndpoint(t *testing.T) {
	n := NewNodeWithStore("a", NewMemoryStore(MemoryConfig{MaxBytes: 1 << 20, PageBytes: 64 << 10}, NewFakeClock(t0)))
	serve(t, n, "GET", "/cache/k", "", "")
	serve(t, n, "PUT", "/cache/k?version=1", "", "hello")
	serve(t, n, "GET", "/cache/k", "", "")
	serve(t, n, "PUT", "/cache/k?version=1", "", strings.Repeat("x", 70<<10)) // over MaxItemBytes
	rec := serve(t, n, "GET", "/metrics", "", "")
	if rec.Code != 200 || !strings.HasPrefix(rec.Header().Get("Content-Type"), "text/plain") {
		t.Fatalf("status %d type %q", rec.Code, rec.Header().Get("Content-Type"))
	}
	out := rec.Body.String()
	for _, want := range []string{
		`dcache_ops_total{op="get",result="hit"} 1`,
		`dcache_ops_total{op="get",result="miss"} 1`,
		`dcache_ops_total{op="set",result="ok"} 1`,
		`dcache_ops_total{op="set",result="too_large"} 1`,
		`dcache_http_requests_total{route="GET /cache/{key}",code="200"} 1`,
		`dcache_http_requests_total{route="GET /cache/{key}",code="404"} 1`,
		`dcache_http_requests_total{route="PUT /cache/{key}",code="413"} 1`,
		`dcache_hits_total{node="a"} 1`,
		`dcache_rejected_items_total{node="a"} 1`,
		`dcache_keys{node="a"} 1`, // the refused update left a tombstone in place of the old copy
		`dcache_memory_max_bytes{node="a"} 1.048576e+06`,
		`dcache_up{node="a"} 1`,
		"# TYPE dcache_http_request_duration_seconds histogram",
		`dcache_http_request_duration_seconds_count 4`,
	} {
		if !strings.Contains(out, want+"\n") {
			t.Fatalf("missing %q in\n%s", want, out)
		}
	}
}

func TestRequestIDIsEchoedAndLogged(t *testing.T) {
	n := NewNode("a", 10, NewFakeClock(t0))
	var buf bytes.Buffer
	n.SetLogger(slog.New(slog.NewJSONHandler(&buf, nil)))
	req := httptest.NewRequest("GET", "/cache/k", nil)
	req.Header.Set("X-Request-Id", "trace-42")
	rec := httptest.NewRecorder()
	n.ServeHTTP(rec, req)
	if rec.Header().Get("X-Request-Id") != "trace-42" {
		t.Fatalf("id %q", rec.Header().Get("X-Request-Id"))
	}
	if got := serve(t, n, "GET", "/healthz", "", "").Header().Get("X-Request-Id"); got != "a-00000001" {
		t.Fatalf("generated id %q", got)
	}
	var line map[string]any
	if err := json.Unmarshal(bytes.SplitN(buf.Bytes(), []byte("\n"), 2)[0], &line); err != nil {
		t.Fatal(err)
	}
	if line["request_id"] != "trace-42" || line["status"] != 404.0 || line["route"] != "GET /cache/{key}" || line["node"] != "a" {
		t.Fatalf("log line %v", line)
	}
}

func TestDownNodeAnswers503AndCountsIt(t *testing.T) {
	n := NewNode("a", 10, NewFakeClock(t0))
	n.SetDown(true)
	if rec := serve(t, n, "GET", "/cache/k", "", ""); rec.Code != 503 {
		t.Fatalf("status %d", rec.Code)
	}
	if v := n.Metrics().HTTP.Value("GET /cache/{key}", "503"); v != 1 {
		t.Fatalf("counted %v", v)
	}
}

// The cluster mode over real HTTP (httptest): replication between nodes
// through HTTPNode, maps and leases from the coordinator, and every
// refusal mapped back to the same sentinel error as in process.
func TestClusterModeOverHTTP(t *testing.T) {
	clk := NewFakeClock(t0)
	addrs := map[string]string{}
	nodes := map[string]*Node{}
	members := map[string]Member{}
	for _, name := range []string{"a", "b", "c"} {
		n := NewNode(name, 100, clk)
		n.ConfigureCluster(ClusterNodeConfig{})
		srv := httptest.NewServer(n)
		t.Cleanup(srv.Close)
		addrs[name], nodes[name] = srv.URL, n
		members[name] = NewHTTPNode(srv.URL, nil)
	}
	coord := NewCoordinator(CoordinatorConfig{Replication: 2, Mode: Sync, Clock: clk, Addrs: addrs}, members)
	if missed := coord.Publish(); len(missed) != 0 {
		t.Fatalf("missed %v", missed)
	}
	fetch := NewHTTPNode(addrs["c"], nil)
	client, err := NewClusterClient(ClusterClientConfig{MapSource: fetch.FetchMap, Clock: clk})
	if err != nil {
		t.Fatal(err)
	}
	if client.Map().Epoch != 1 || len(client.Map().Addrs) != 3 {
		t.Fatalf("map %+v", client.Map())
	}
	k := keyOn(coord.Map(), "a", "b")
	if err := client.SetAt(k, "v1", 1, time.Minute); err != nil {
		t.Fatal(err)
	}
	if r, _ := nodes["b"].Get(k, 0); r.Value != "v1" {
		t.Fatalf("not replicated over HTTP: %+v", r)
	}
	ha, hb := NewHTTPNode(addrs["a"], nil), NewHTTPNode(addrs["b"], nil)
	for name, err := range map[string]error{
		"not_primary": hb.ClusterSet(k, "x", 2, 0, 1),
		"stale_epoch": ha.ClusterSet(k, "x", 2, 0, 0),
	} {
		if !errors.Is(err, labelError(name)) {
			t.Fatalf("%s: %v", name, err)
		}
	}
	if err := ha.ClusterDelete(k, 3, 1); err != nil {
		t.Fatal(err)
	}
	if r, _ := hb.Get(k, 0); r.Status != Miss {
		t.Fatalf("delete not replicated: %+v", r)
	}
	nodes["b"].SetDown(true)
	if err := ha.ClusterSet(k, "x", 4, 0, 1); !errors.Is(err, ErrReplicaUnavailable) {
		t.Fatalf("replica down: %v", err)
	}
	nodes["b"].SetDown(false)
	clk.Advance(2 * time.Second)
	if err := ha.ClusterSet(k, "x", 5, 0, 1); !errors.Is(err, ErrLeaseExpired) {
		t.Fatalf("lease: %v", err)
	}
	// A warm join over HTTP: the new node gets its keys through
	// POST /cluster/handoff and POST /cluster/replicate.
	d := NewNode("d", 100, clk)
	d.ConfigureCluster(ClusterNodeConfig{})
	srv := httptest.NewServer(d)
	t.Cleanup(srv.Close)
	for i := 0; i < 50; i++ {
		_ = client.SetAt(keyOn(coord.Map(), "c", ""), "v", 1, 0)
	}
	coord.Publish()
	for i := 0; i < 100; i++ {
		_ = client.SetAt(strings.Repeat("k", 1+i%7)+string(rune('a'+i%26)), "v", 1, 0)
	}
	sent, err := coord.Join("d", NewHTTPNode(srv.URL, nil), JoinOptions{Warm: true, Addr: srv.URL})
	if err != nil || sent == 0 || d.Store().Stats().Keys != sent {
		t.Fatalf("sent %d, d holds %d, err %v", sent, d.Store().Stats().Keys, err)
	}
	if m, _ := NewHTTPNode(srv.URL, nil).FetchMap(); m.Epoch != 2 || len(m.Members) != 4 {
		t.Fatalf("d's map %+v", m)
	}
}

func TestDownNodeStillServesItsMetrics(t *testing.T) {
	n := NewNode("a", 10, nil)
	n.SetDown(true)
	if rec := serve(t, n, "GET", "/metrics", "", ""); rec.Code != 200 || !strings.Contains(rec.Body.String(), `dcache_up{node="a"} 0`) {
		t.Fatalf("%d %s", rec.Code, rec.Body)
	}
	if rec := serve(t, n, "GET", "/cache/k", "", ""); rec.Header().Get(errorHeader) != "down" {
		t.Fatalf("headers %v", rec.Header())
	}
}

func TestStaleWritesCarryTheErrorHeader(t *testing.T) {
	n := NewNode("a", 10, nil)
	serve(t, n, "PUT", "/cache/k?version=5", "", "x")
	for _, method := range []string{"PUT", "DELETE"} {
		if rec := serve(t, n, method, "/cache/k?version=1", "", "x"); rec.Code != 409 || rec.Header().Get(errorHeader) != "stale" {
			t.Fatalf("%s: %d %v", method, rec.Code, rec.Header())
		}
	}
}

func TestLongOrUnprintableRequestIDIsReplaced(t *testing.T) {
	n := NewNode("a", 10, nil)
	for _, id := range []string{strings.Repeat("x", 129), "a b", "a\tb", "é"} {
		req := httptest.NewRequest("GET", "/healthz", nil)
		req.Header.Set("X-Request-Id", id)
		rec := httptest.NewRecorder()
		n.ServeHTTP(rec, req)
		if got := rec.Header().Get("X-Request-Id"); !strings.HasPrefix(got, "a-0000000") {
			t.Fatalf("%q came back as %q", id, got)
		}
	}
}

func TestPanicIsAnsweredWith500AndLogged(t *testing.T) {
	n := NewNode("a", 10, nil)
	var buf bytes.Buffer
	n.SetLogger(slog.New(slog.NewJSONHandler(&buf, nil)))
	n.mux.HandleFunc("GET /boom", func(http.ResponseWriter, *http.Request) { panic("boom") })
	if rec := serve(t, n, "GET", "/boom", "", ""); rec.Code != 500 {
		t.Fatalf("status %d", rec.Code)
	}
	if n.Metrics().HTTP.Value("GET other", "500") != 1 || !strings.Contains(buf.String(), `"msg":"panic"`) {
		t.Fatalf("log %s", buf.String())
	}
}

func TestClusterCallsCheckTheirInput(t *testing.T) {
	n := NewNode("a", 10, nil)
	_ = n.Store().Set("k", "v", 1, 0)
	long := `{"epoch":1,"members":["` + strings.Repeat("x", maxMapBody) + `"]}`
	for _, c := range []struct {
		method, path, body string
		want               int
	}{
		{"PUT", "/cluster/map?lease_ms=1", "{}", 400}, // would have emptied the node
		{"PUT", "/cluster/map?lease_ms=1", `{"epoch":1}`, 400},
		{"PUT", "/cluster/map?lease_ms=1", "{", 400},
		{"PUT", "/cluster/map?lease_ms=1", long, 413},
		{"PUT", "/cluster/map?lease_ms=x", `{"epoch":1,"members":["a"]}`, 400},
		{"POST", "/cluster/handoff?to=b", long, 413},
		{"POST", "/cluster/handoff?to=b&limit=x", "{}", 400}, // was taken as "no limit"
		{"POST", "/cluster/handoff?to=b&limit=-1", "{}", 400},
		{"POST", "/cluster/handoff", "{}", 400},
		{"POST", "/cluster/replicate", "[]", 400}, // no epoch header
	} {
		if rec := serve(t, n, c.method, c.path, "", c.body); rec.Code != c.want {
			t.Fatalf("%s %s %.20s: %d, want %d", c.method, c.path, c.body, rec.Code, c.want)
		}
	}
	if n.Store().Stats().Keys != 1 {
		t.Fatal("a refused call emptied the node")
	}
}

// A client that knew only one node could not learn of a failover when that
// node was the one that crashed.
func TestMapFromAsksTheNodesInTurn(t *testing.T) {
	clk := NewFakeClock(t0)
	nodes, srv, addrs := map[string]*Node{}, map[string]*httptest.Server{}, map[string]string{}
	for _, name := range []string{"a", "b", "c"} {
		nodes[name] = NewNode(name, 10, clk)
		srv[name] = httptest.NewServer(nodes[name])
		t.Cleanup(srv[name].Close)
		addrs[name] = srv[name].URL
	}
	source := MapFrom(nil, addrs["a"], addrs["b"]) // it is not told about c
	if _, err := source(); err == nil {
		t.Fatal("no node has a map yet")
	}
	m := ClusterMap{Epoch: 1, Members: []string{"a", "b", "c"}, Replication: 2, Addrs: addrs}
	for _, n := range nodes {
		_ = n.ApplyMap(m, time.Second)
	}
	if got, err := source(); err != nil || got.Epoch != 1 {
		t.Fatalf("map %+v, %v", got, err)
	}
	// a crashes; b is cut off and still answers with the old map. The
	// source found c in the first map, so it learns of epoch 2 there.
	srv["a"].Close()
	_ = nodes["c"].ApplyMap(ClusterMap{Epoch: 2, Members: []string{"c"}, Replication: 1}, time.Second)
	newest := uint64(0)
	for i := 0; i < 3; i++ {
		got, err := source()
		if err != nil {
			t.Fatal(err)
		}
		newest = max(newest, got.Epoch)
	}
	if newest != 2 {
		t.Fatalf("newest epoch seen %d", newest)
	}
	if _, err := MapFrom(nil)(); err == nil {
		t.Fatal("no addresses")
	}
}
