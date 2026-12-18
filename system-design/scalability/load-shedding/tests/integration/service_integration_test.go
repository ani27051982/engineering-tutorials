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
	"context"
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
		if m["request_id"] == "trace-42" && m["reason"] == "deadline" && m["msg"] == "shed" {
			found = true
		}
	}
	if !found {
		t.Fatalf("no shed log line for trace-42:\n%s", e.logs.String())
	}
}

func TestClientSendsDeadlineAndStopsOnDoomedRequest(t *testing.T) {
	e := start(t, ls.ServiceConfig{Shed: ls.MustPreset(ls.StrategyFull, 2, 10*time.Millisecond),
		Work: func(context.Context, time.Duration) {}})
	c := &ls.Client{Base: e.url, Timeout: 20 * time.Millisecond, MaxRetries: 3, Sleep: func(time.Duration) {}}
	out := c.Do(context.Background(), "GET", "/search?q=x", nil, "", "c-1")
	if out.Status != 503 || out.Reason != "deadline" || out.Attempts != 1 {
		t.Fatalf("outcome %+v", out)
	}
	c.Timeout = time.Second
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
