//go:build integration

// Package integration runs the shop API over real localhost HTTP (port 0),
// holds its workers busy on purpose with a gate, and checks admission
// decisions, headers, /health versus /ready, per-shard limits, JSON logs
// and /metrics. Nothing here asserts on wall-clock speed. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bufio"
	"context"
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

	ls "tutorials/system-design/scalability/load-shedding"
	"tutorials/system-design/scalability/load-shedding/internal/sim"
)

type env struct {
	svc   *ls.Service
	url   string
	clock *ls.ManualClock
	logs  *sim.SyncBuffer
	gate  chan struct{}
	once  sync.Once
}

func (e *env) open() { e.once.Do(func() { close(e.gate) }) }

func start(t *testing.T, cfg ls.ServiceConfig) *env {
	t.Helper()
	e := &env{clock: ls.NewManualClock(ls.Epoch), logs: &sim.SyncBuffer{}, gate: make(chan struct{})}
	cfg.Clock = e.clock
	cfg.Logger = slog.New(slog.NewJSONHandler(e.logs, nil))
	if cfg.Work == nil {
		cfg.Work = func(ctx context.Context, _ time.Duration) {
			select {
			case <-e.gate:
			case <-ctx.Done():
			}
		}
	}
	svc, err := ls.NewService(cfg)
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(svc.Handler()) // 127.0.0.1:0
	t.Cleanup(func() { e.open(); srv.Close() })
	e.svc, e.url = svc, srv.URL
	return e
}

type reply struct {
	status int
	header http.Header
	body   string
}

func (e *env) do(t *testing.T, method, path, body string, headers ...string) reply {
	t.Helper()
	req, _ := http.NewRequest(method, e.url+path, strings.NewReader(body))
	for i := 0; i+1 < len(headers); i += 2 {
		req.Header.Set(headers[i], headers[i+1])
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return reply{resp.StatusCode, resp.Header, string(data)}
}

// background sends a request that will wait on the gate and returns a
// channel with its status.
func (e *env) background(path string, headers ...string) chan int {
	ch := make(chan int, 1)
	go func() {
		req, _ := http.NewRequest("GET", e.url+path, nil)
		for i := 0; i+1 < len(headers); i += 2 {
			req.Header.Set(headers[i], headers[i+1])
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			ch <- 0
			return
		}
		resp.Body.Close()
		ch <- resp.StatusCode
	}()
	return ch
}

func waitFor(t *testing.T, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for !cond() {
		if time.Now().After(deadline) {
			t.Fatalf("timed out waiting for %s", what)
		}
		time.Sleep(time.Millisecond)
	}
}

func held(l *ls.Limiter) int { s := l.Snapshot(); return s.Busy + s.Queued }

func TestWalkthroughOverRealHTTP(t *testing.T) {
	var out strings.Builder
	if err := sim.Walkthrough(&out); err != nil {
		t.Fatalf("%v\n%s", err, out.String())
	}
}

func TestShortRealLoadTestIsConsistent(t *testing.T) {
	r, err := sim.RunHTTP(8, 600)
	if err != nil {
		t.Fatal(err)
	}
	if err := r.Check(); err != nil {
		t.Fatalf("%v\n%+v", err, r)
	}
	if r.ByStatus[200] == 0 {
		t.Fatalf("nothing served: %+v", r.ByStatus)
	}
}

func TestLivenessStaysUpWhileReadinessGoesDown(t *testing.T) {
	e := start(t, ls.ServiceConfig{Shed: ls.Config{Workers: 1, MaxQueue: 0}, ReadyMinSamples: 5})
	first := e.background("/browse/sku-1")
	waitFor(t, "the worker to be busy", func() bool { return e.svc.Shards().For(0).Snapshot().Busy == 1 })
	for i := 0; i < 10; i++ {
		if r := e.do(t, "GET", "/browse/sku-2", ""); r.status != 503 || r.header.Get(ls.HeaderShedReason) != "concurrency_limit" {
			t.Fatalf("request %d: %d %v", i, r.status, r.header)
		}
	}
	if r := e.do(t, "GET", "/health", ""); r.status != 200 {
		t.Fatalf("liveness must stay 200 while shedding, got %d", r.status)
	}
	if r := e.do(t, "GET", "/ready", ""); r.status != 503 || !strings.Contains(r.body, "not ready") {
		t.Fatalf("readiness should be 503 while shedding: %d %s", r.status, r.body)
	}
	if m := e.do(t, "GET", "/metrics", "").body; !strings.Contains(m, "\nready 0\n") {
		t.Fatalf("ready gauge should be 0:\n%s", m)
	}
	e.open()
	if code := <-first; code != 200 {
		t.Fatalf("held request finished with %d", code)
	}
	e.clock.Advance(3 * time.Second) // the readiness window passes
	if r := e.do(t, "GET", "/ready", ""); r.status != 200 {
		t.Fatalf("ready again after a quiet window, got %d", r.status)
	}
}

func itemOnShard(shard, shards int) string {
	for i := 0; ; i++ {
		item := fmt.Sprintf("sku-%d", i)
		if ls.ShardOf(item, shards) == shard {
			return item
		}
	}
}

func TestPerShardLimitKeepsColdShardsServing(t *testing.T) {
	for _, perShard := range []bool{false, true} {
		t.Run(fmt.Sprintf("per_shard=%v", perShard), func(t *testing.T) {
			e := start(t, ls.ServiceConfig{Shed: ls.Config{Workers: 4, MaxQueue: 0}, Shards: 4, PerShard: perShard})
			hot, cold := itemOnShard(0, 4), itemOnShard(2, 4)
			lim := e.svc.Shards().For(0)
			var pending []chan int
			for held(lim) < lim.Snapshot().Workers { // fill the hot shard's limiter
				pending = append(pending, e.background("/browse/"+hot))
				n := len(pending)
				waitFor(t, "a hot request to hold a worker", func() bool { return held(lim) == n })
			}
			if perShard {
				// The cold shard has its own limiter with a free worker: the
				// request is admitted (it then waits on the gate like the rest).
				coldLim := e.svc.Shards().For(2)
				pending = append(pending, e.background("/browse/"+cold))
				waitFor(t, "the cold request to get a worker", func() bool { return coldLim.Snapshot().Busy == 1 })
			} else if r := e.do(t, "GET", "/browse/"+cold, ""); r.status != 503 {
				t.Fatalf("with one global limit a cold-shard request is shed behind the hot shard, got %d", r.status)
			}
			m := e.do(t, "GET", "/metrics", "").body
			label := `inflight_requests{shard="all"} 4`
			if perShard {
				label = `inflight_requests{shard="0"} 1`
			}
			if !strings.Contains(m, label) {
				t.Fatalf("/metrics lacks %q:\n%s", label, m)
			}
			e.open()
			for _, ch := range pending {
				if code := <-ch; code != 200 {
					t.Fatalf("an admitted request finished with %d", code)
				}
			}
		})
	}
}

func TestDeadlineHeaderAndRequestIDInLogs(t *testing.T) {
	e := start(t, ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, 10*time.Millisecond),
		Work: func(context.Context, time.Duration) {}})
	r := e.do(t, "GET", "/search?q=lamp", "", ls.HeaderDeadline, "30", ls.HeaderRequestID, "trace-42")
	if r.status != 503 || r.header.Get(ls.HeaderShedReason) != "deadline" || r.header.Get(ls.HeaderRequestID) != "trace-42" {
		t.Fatalf("a 60 ms search with a 30 ms deadline: %d %v", r.status, r.header)
	}
	if r := e.do(t, "GET", "/search?q=lamp", "", ls.HeaderDeadline, "100"); r.status != 200 {
		t.Fatalf("a search that fits its deadline: %d", r.status)
	}
	var found bool
	for _, line := range strings.Split(strings.TrimSpace(e.logs.String()), "\n") {
		var m map[string]any
		if err := json.Unmarshal([]byte(line), &m); err != nil {
			t.Fatalf("log line is not JSON: %q", line)
		}
		if id, _ := m["request_id"].(string); id == "" {
			t.Errorf("log line without a request id: %q", line)
		}
		if m["request_id"] == "trace-42" && m["reason"] == "deadline" && m["msg"] == "shed" {
			found = true
		}
	}
	if !found {
		t.Fatalf("no shed log line for trace-42:\n%s", e.logs.String())
	}
}

func TestClientSendsDeadlineAndStopsOnDoomedRequest(t *testing.T) {
	// The client's timeout runs on the real clock, so it is long: a search
	// costs 6 s here, and a busy machine must not turn the refusal into a
	// timeout.
	e := start(t, ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, time.Second),
		Work: func(context.Context, time.Duration) {}})
	c := &ls.Client{Base: e.url, Timeout: 5 * time.Second, MaxRetries: 3, Sleep: func(time.Duration) {}}
	out := c.Do(context.Background(), "GET", "/search?q=x", nil, "", "c-1")
	if out.Status != 503 || out.Reason != "deadline" || out.Attempts != 1 {
		t.Fatalf("outcome %+v", out)
	}
	c.Timeout = 30 * time.Second
	out = c.Do(context.Background(), "POST", "/checkout", []byte(`{"item":"sku-3","qty":2}`), "idem-1", "c-2")
	if out.Status != 200 || !strings.Contains(string(out.Body), `"order_id"`) {
		t.Fatalf("checkout outcome %+v %s", out, out.Body)
	}
	if res, ord, n := e.svc.Store().Totals(); res != 2 || ord != 2 || n != 1 {
		t.Fatalf("store %d %d %d", res, ord, n)
	}
}

func TestConcurrentClientsNeverLeakReservations(t *testing.T) {
	e := start(t, ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, time.Millisecond),
		Work: func(context.Context, time.Duration) {}})
	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			c := &ls.Client{Base: e.url, MaxRetries: 2, Seed: uint64(i)}
			for j := 0; j < 25; j++ {
				key := fmt.Sprintf("k-%d-%d", i, j)
				c.Do(context.Background(), "POST", "/checkout", []byte(`{"item":"sku-7","qty":1}`), key, key)
			}
		}(i)
	}
	wg.Wait()
	res, ord, n := e.svc.Store().Totals()
	if res != ord || n == 0 {
		t.Fatalf("reserved %d ordered %d orders %d", res, ord, n)
	}
	if m := e.do(t, "GET", "/metrics", "").body; strings.Contains(m, "checkout_partial_writes_total{") {
		t.Fatalf("partial writes recorded:\n%s", m)
	}
}

// raw writes text to a new connection and reads one answer. It keeps the
// connection open, as a client does that never finishes its request.
func (e *env) raw(t *testing.T, text string) reply {
	t.Helper()
	conn, err := net.Dial("tcp", strings.TrimPrefix(e.url, "http://"))
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(20 * time.Second)) // only so that a bug fails instead of hanging
	if _, err := io.WriteString(conn, text); err != nil {
		t.Fatal(err)
	}
	resp, err := http.ReadResponse(bufio.NewReader(conn), nil)
	if err != nil {
		t.Fatalf("no answer to %.60q: %v", text, err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return reply{resp.StatusCode, resp.Header, string(data)}
}

func TestCheckoutBodyThatIsLateLongOrCutShortIsRefused(t *testing.T) {
	e := start(t, ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, time.Millisecond), BodyTimeout: 50 * time.Millisecond,
		Work: func(context.Context, time.Duration) {}})
	head := "POST /checkout HTTP/1.1\r\nHost: x\r\nIdempotency-Key: k\r\n"
	order := `{"item":"sku-1","qty":1}`
	if r := e.raw(t, head+"Content-Length: 40\r\n\r\n"+order); r.status != http.StatusRequestTimeout {
		t.Fatalf("a body that never ends: %d %s", r.status, r.body)
	}
	if n := e.svc.Metrics().Requests.Value("checkout", "408"); n != 1 {
		t.Fatalf("http_requests_total counts %v x 408", n)
	}
	// A GET that announces a body and never sends it is answered too.
	if r := e.raw(t, "GET /browse/sku-1 HTTP/1.1\r\nHost: x\r\nContent-Length: 9\r\n\r\n{"); r.status != 200 {
		t.Fatalf("browse with an unfinished body: %d", r.status)
	}
	// The rest arrives at once: the default limit of 5 s, not the short one.
	e = start(t, ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, time.Millisecond), Work: func(context.Context, time.Duration) {}})
	for name, c := range map[string]struct {
		body string
		code int
	}{
		"over 64 KB":      {order + strings.Repeat(" ", 64<<10), 413},
		"cut JSON":        {order[:20], 400},
		"two JSON values": {order + order, 400},
		"not an object":   {"[]", 400},
		"empty":           {"", 400},
	} {
		if r := e.do(t, "POST", "/checkout", c.body, ls.HeaderIdemKey, "k"); r.status != c.code || !strings.Contains(r.body, `"error"`) {
			t.Errorf("%s: %d %s, want %d", name, r.status, r.body, c.code)
		}
	}
	for name, headers := range map[string][]string{
		"no key":      nil,
		"long key":    {ls.HeaderIdemKey, strings.Repeat("k", 201)},
		"long tenant": {ls.HeaderIdemKey, "k", ls.HeaderTenant, strings.Repeat("t", 201)},
	} {
		if r := e.do(t, "POST", "/checkout", order, headers...); r.status != 400 {
			t.Errorf("%s: %d %s", name, r.status, r.body)
		}
	}
	if _, _, n := e.svc.Store().Totals(); n != 0 {
		t.Fatalf("%d orders were made", n)
	}
	m := e.svc.Metrics().Requests
	if a, b := m.Value("checkout", "400"), m.Value("checkout", "413"); a != 7 || b != 1 {
		t.Fatalf("http_requests_total counts %v x 400 and %v x 413, want 7 and 1", a, b)
	}
	if n := strings.Count(e.logs.String(), `"msg":"refused"`); n != 8 {
		t.Fatalf("%d refused lines in the log, want 8", n)
	}
	if r := e.do(t, "GET", "/browse/sku-1", "", ls.HeaderRequestID, strings.Repeat("r", 129)); len(r.header.Get(ls.HeaderRequestID)) > 128 {
		t.Fatal("an overlong request id was taken over")
	}
}

// The rule "after the first write, run to the end": the client leaves while
// the second half of its checkout runs, and the order is made all the same.
func TestCheckoutIsFinishedAfterTheClientLeft(t *testing.T) {
	halves := make(chan context.Context)
	e := start(t, ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, time.Millisecond),
		Work: func(ctx context.Context, _ time.Duration) {
			halves <- ctx // the test takes one ctx per half ...
			select {      // ... and lets the work go on after it
			case halves <- ctx:
			case <-ctx.Done():
			}
		}})
	ctx, cancel := context.WithCancel(context.Background())
	serverSaw := make(chan struct{})
	go func() {
		req, _ := http.NewRequestWithContext(ctx, "POST", e.url+"/checkout", strings.NewReader(`{"item":"sku-1"}`))
		req.Header.Set(ls.HeaderIdemKey, "k")
		if resp, err := http.DefaultClient.Do(req); err == nil {
			resp.Body.Close()
		}
		close(serverSaw)
	}()
	<-halves
	<-halves // first half done
	second := <-halves
	if res, ord, _ := e.svc.Store().Totals(); res != 1 || ord != 0 {
		t.Fatalf("between the writes: reserved %d ordered %d", res, ord)
	}
	cancel()
	<-serverSaw
	if second.Done() != nil {
		t.Fatal("the work after the first write can still be cancelled by the client")
	}
	<-halves
	waitFor(t, "the order", func() bool { _, ok := e.svc.Store().OrderFor("anonymous", "k"); return ok })
	if res, ord, _ := e.svc.Store().Totals(); res != 1 || ord != 1 {
		t.Fatalf("after the client left: reserved %d ordered %d", res, ord)
	}
}
