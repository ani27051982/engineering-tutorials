//go:build integration

// Integration tests: the real HTTP service on a loopback port chosen by
// the OS (port 0), with a manual clock for TTLs and the database held at a
// gate, so every count is exact. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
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

	sp "tutorials/system-design/caching-layers/stampede-protection"
	"tutorials/system-design/caching-layers/stampede-protection/internal/sim"
)

type env struct {
	t     *testing.T
	svc   *sp.Service
	db    *sp.DB
	clock *sp.ManualClock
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

func newEnv(t *testing.T, mutate func(*sp.ServiceConfig)) *env {
	t.Helper()
	clock := sp.NewManualClock(sp.Epoch)
	db := sp.NewDB(time.Millisecond)
	logs := &syncBuffer{}
	cfg := sp.ServiceConfig{Instances: 4, Clock: clock, DB: db, DBLatency: time.Millisecond, LeaseRetry: 2 * time.Millisecond,
		Logger: slog.New(slog.NewJSONHandler(logs, nil))}
	if mutate != nil {
		mutate(&cfg)
	}
	svc, err := sp.NewService(cfg)
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(svc.Handler()) // binds 127.0.0.1:0
	t.Cleanup(func() { srv.Close(); svc.Close() })
	return &env{t: t, svc: svc, db: db, clock: clock, url: srv.URL, logs: logs}
}

func (e *env) do(method, path string) (int, http.Header, []byte) {
	e.t.Helper()
	req, _ := http.NewRequest(method, e.url+path, nil)
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		e.t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, resp.Header, data
}

func (e *env) item(path string) sp.Item {
	e.t.Helper()
	code, _, data := e.do("GET", path)
	if code != 200 {
		e.t.Fatalf("GET %s: %d %s", path, code, data)
	}
	var it sp.Item
	if err := json.Unmarshal(data, &it); err != nil {
		e.t.Fatal(err)
	}
	return it
}

func (e *env) metric(name, filter string) float64 {
	_, _, data := e.do("GET", "/metrics")
	return sim.SumMetricWhere(string(data), name, filter)
}

func until(t *testing.T, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(2 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}

// burst sends n concurrent requests for an expired key while the database
// is held, waits until wantReads reads are in flight and every other
// request is waiting (or answered), then opens the gate.
func (e *env) burst(mode, key string, n, wantReads int, during func()) map[string]int {
	e.t.Helper()
	e.item("/items/" + key + "?mode=" + mode) // cached in this mode
	e.svc.Close()
	e.svc.Store().Expire(key, e.clock.Now())
	before := e.db.Queries()
	release := e.db.Hold()
	defer release()
	var mu sync.Mutex
	var wg sync.WaitGroup
	sources := map[string]int{}
	answered := 0
	for i := 0; i < n; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			resp, err := http.Get(fmt.Sprintf("%s/items/%s?mode=%s&instance=%d", e.url, key, mode, i%4))
			if err != nil {
				e.t.Error(err)
				return
			}
			var it sp.Item
			_ = json.NewDecoder(resp.Body).Decode(&it)
			resp.Body.Close()
			mu.Lock()
			sources[it.Source]++
			answered++
			mu.Unlock()
		}(i)
	}
	stale := mode == sp.ModeStale || mode == sp.ModeAll
	until(e.t, fmt.Sprintf("%s: %d reads in flight", mode, wantReads), func() bool {
		if e.db.Inflight() != wantReads {
			return false
		}
		mu.Lock()
		a := answered
		mu.Unlock()
		if stale {
			return a == n
		}
		return mode == sp.ModeNone || mode == sp.ModeXFetch || int(e.metric("cache_waiters", ""))+wantReads >= n
	})
	if during != nil {
		during()
	}
	release()
	wg.Wait()
	e.svc.Close()
	if got := int(e.db.Queries() - before); got != wantReads {
		e.t.Fatalf("%s: %d database reads, want %d", mode, got, wantReads)
	}
	return sources
}

func TestHitThenMissHeadersAndRequestIDInLogs(t *testing.T) {
	e := newEnv(t, nil)
	code, h, data := e.do("GET", "/items/item-1?mode=lease&instance=2")
	if code != 200 || h.Get("X-Cache") != "recomputed" || h.Get("X-Instance") != "2" || h.Get("X-Request-Id") == "" {
		t.Fatalf("first: %d %v %s", code, h, data)
	}
	if it := e.item("/items/item-1?mode=lease"); it.Source != "hit" || it.Version != 1 || it.Value != "value of item-1 (v1)" {
		t.Fatalf("second: %+v", it)
	}
	req, _ := http.NewRequest("GET", e.url+"/items/item-1?mode=lease", nil)
	req.Header.Set("X-Request-Id", "trace-42")
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if resp.Header.Get("X-Request-Id") != "trace-42" {
		t.Fatal("request id not echoed")
	}
	found := false
	for _, line := range strings.Split(e.logs.String(), "\n") {
		if strings.Contains(line, `"request_id":"trace-42"`) && strings.Contains(line, `"source":"hit"`) {
			found = true
		}
	}
	if !found {
		t.Fatalf("no structured log line with the request id:\n%s", e.logs.String())
	}
}

func TestBadRequests(t *testing.T) {
	e := newEnv(t, nil)
	for _, p := range []string{"/items/a?mode=nope", "/items/a?instance=9", "/items/a?instance=x"} {
		if code, _, _ := e.do("GET", p); code != 400 {
			t.Errorf("%s: %d", p, code)
		}
	}
	if code, _, _ := e.do("POST", "/admin/write"); code != 400 {
		t.Error("write without key accepted")
	}
	if code, _, _ := e.do("POST", "/admin/expire?key=never-cached"); code != 404 {
		t.Error("expire of a missing key accepted")
	}
}

// A 400 of an admin route must not have changed anything, and no value may
// be read as something else ("fail=1" switched failing off, and a huge
// latency overflowed to almost none).
func TestAdminRejectsBadInputWithoutChangingAnything(t *testing.T) {
	e := newEnv(t, nil)
	e.svc.Lock().SetLatency(0)
	for _, q := range []string{"/admin/db?fail=maybe&latency_ms=300", "/admin/db?latency_ms=x&fail=true",
		"/admin/db?latency_ms=-1", "/admin/db?latency_ms=18446744073709", "/admin/lock?latency_ms=300&timeout_ms=x",
		"/admin/lock?latency_ms=18446744073709"} {
		for i := 0; i < 8; i++ { // the two lock settings were applied in random order
			if code, _, body := e.do("POST", q); code != 400 {
				t.Fatalf("%s: %d %s", q, code, body)
			}
		}
	}
	if d := e.svc.Lock().Latency(); d != 0 {
		t.Errorf("a refused request set the lock latency to %v", d)
	}
	if it := e.item("/items/a?mode=none"); it.Source != "recomputed" {
		t.Errorf("after refused requests: %+v", it)
	}
	for _, v := range []string{"true", "1", "TRUE"} {
		if code, _, _ := e.do("POST", "/admin/db?fail="+v); code != 200 {
			t.Fatalf("fail=%s refused", v)
		}
		if code, _, _ := e.do("GET", "/items/never-cached?mode=none"); code != 503 {
			t.Errorf("fail=%s: the next read answered %d", v, code)
		}
	}
}

// What a client sends ends up in the cache and in the log, so it has a
// bound.
func TestLongKeysAndRequestIDsAreRefused(t *testing.T) {
	e := newEnv(t, nil)
	long := strings.Repeat("k", 257)
	if code, _, _ := e.do("GET", "/items/"+long); code != 400 {
		t.Errorf("a key of 257 bytes: %d", code)
	}
	if code, _, _ := e.do("POST", "/admin/write?key="+long); code != 400 {
		t.Errorf("a write to a key of 257 bytes: %d", code)
	}
	if code, _, _ := e.do("GET", "/items/"+long[:256]); code != 200 {
		t.Errorf("a key of 256 bytes: %d", code)
	}
	req, _ := http.NewRequest("GET", e.url+"/items/a", nil)
	req.Header.Set("X-Request-Id", strings.Repeat("x", 129))
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	resp.Body.Close()
	if id := resp.Header.Get("X-Request-Id"); !strings.HasPrefix(id, "sp-") {
		t.Errorf("a request id of 129 bytes was kept (%d bytes)", len(id))
	}
}

func TestStampedeCountsPerMode(t *testing.T) {
	e := newEnv(t, nil)
	cases := []struct {
		mode  string
		reads int
		want  map[string]int
	}{
		{sp.ModeNone, 20, map[string]int{"recomputed": 20}},
		{sp.ModeSingleFlight, 4, map[string]int{"recomputed": 4, "joined": 16}},
		{sp.ModeLease, 1, nil},                                // 1 recomputed, 3 lease_waited, 16 joined
		{sp.ModeXFetch, 20, map[string]int{"recomputed": 20}}, // the entry is expired: XFetch comes too late
		{sp.ModeStale, 4, map[string]int{"stale": 20}},
		{sp.ModeAll, 1, map[string]int{"stale": 20}},
	}
	for _, c := range cases {
		got := e.burst(c.mode, "item-1", 20, c.reads, nil)
		if c.want == nil {
			c.want = map[string]int{"recomputed": 1, "lease_waited": 3, "joined": 16}
		}
		if fmt.Sprint(got) != fmt.Sprint(c.want) {
			t.Errorf("%s: answers %v want %v", c.mode, got, c.want)
		}
	}
	// Every database read is counted as a recompute, and nobody waits now.
	if r, q := e.metric("cache_recomputes_total", ""), e.metric("db_queries_total", `result="ok"`); r != q || r != float64(e.db.Queries()) {
		t.Errorf("recomputes %v db ok %v db %d", r, q, e.db.Queries())
	}
	if w := e.metric("cache_waiters", ""); w != 0 {
		t.Errorf("waiters left: %v", w)
	}
	if e.metric("cache_waiters_total", `kind="singleflight"`) < 32 || e.metric("cache_waiters_total", `kind="lease"`) < 3 {
		t.Errorf("waiter totals %v %v", e.metric("cache_waiters_total", `kind="singleflight"`), e.metric("cache_waiters_total", `kind="lease"`))
	}
	if got := e.metric("cache_recomputes_total", `mode="stale",reason="stale"`); got != 4 {
		t.Errorf("background stale refreshes %v", got)
	}
	// All but the first recompute of each expiry were not needed.
	for mode, want := range map[string]float64{"none": 19, "xfetch": 19, "singleflight": 3, "stale": 3, "lease": 0, "all": 0} {
		if got := e.metric("cache_duplicate_recomputes_total", `mode="`+mode+`"`); got != want {
			t.Errorf("%s: %v duplicate recomputes, want %v", mode, got, want)
		}
	}
}

func TestMetricsShowWaitersWhileARecomputeIsInFlight(t *testing.T) {
	e := newEnv(t, nil)
	e.burst(sp.ModeSingleFlight, "item-7", 12, 4, func() {
		if w := e.metric("cache_waiters", `kind="singleflight"`); w != 8 {
			t.Errorf("singleflight waiters %v during the burst", w)
		}
		if f := e.metric("cache_flights_inflight", ""); f != 4 {
			t.Errorf("flights in flight %v", f)
		}
		if d := e.metric("db_inflight", ""); d != 4 {
			t.Errorf("db_inflight %v", d)
		}
	})
	_, _, data := e.do("GET", "/metrics")
	text := string(data)
	for _, want := range []string{"# TYPE cache_recomputes_total counter", "# TYPE cache_waiters gauge",
		"# TYPE lease_requests_total counter", "# TYPE http_request_duration_seconds histogram", `cache_entries{shard="shard-0"}`} {
		if !strings.Contains(text, want) {
			t.Errorf("metrics miss %q", want)
		}
	}
}

func TestSlowLockServiceWithTimeoutFailsOpen(t *testing.T) {
	e := newEnv(t, nil)
	e.item("/items/item-3?mode=lease") // cached while the lock service is fast
	if code, _, _ := e.do("POST", "/admin/lock?latency_ms=60&timeout_ms=10"); code != 200 {
		t.Fatal("lock admin failed")
	}
	got := e.burst(sp.ModeLease, "item-3", 8, 4, nil) // every instance gives up on the lease and recomputes
	if got["recomputed"] != 4 || got["joined"] != 4 {
		t.Fatalf("answers %v", got)
	}
	if f := e.metric("cache_fail_open_total", `mode="lease"`); f != 4 {
		t.Errorf("fail-open %v", f)
	}
	if e.svc.Lock().Timeouts() != 4 {
		t.Errorf("timeouts %d", e.svc.Lock().Timeouts())
	}
	// A lease granted after its caller gave up is released, so none is
	// left behind to block other instances until it expires.
	until(t, "a late grant released", func() bool { return e.svc.Lock().LateReleased() >= 1 })
	time.Sleep(3 * e.svc.Lock().Latency()) // let any other late reply arrive
	until(t, "no lease left", func() bool {
		_, _, held := e.svc.Leases().Holder("item-3", e.clock.Now())
		return !held
	})
}

func TestWriteDuringRecomputeIsFenced(t *testing.T) {
	e := newEnv(t, nil)
	release := e.db.Hold()
	done := make(chan sp.Item)
	go func() {
		resp, err := http.Get(e.url + "/items/item-5?mode=lease")
		if err != nil {
			t.Error(err)
			close(done)
			return
		}
		var it sp.Item
		_ = json.NewDecoder(resp.Body).Decode(&it)
		resp.Body.Close()
		done <- it
	}()
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := e.db.WaitInflight(ctx, 1); err != nil {
		t.Fatal(err)
	}
	if code, _, _ := e.do("POST", "/admin/write?key=item-5"); code != 200 { // version 2 now; the read in flight saw version 1
		t.Fatal("write failed")
	}
	release()
	old := <-done
	if old.Version != 1 {
		t.Fatalf("in-flight read answered version %d", old.Version)
	}
	if got := e.metric("cache_store_writes_total", `result="fenced"`); got != 1 {
		t.Fatalf("fenced writes %v", got)
	}
	if it := e.item("/items/item-5?mode=lease"); it.Version != 2 || it.Source != "recomputed" {
		t.Fatalf("after the write: %+v", it)
	}
}

func TestStaleIfErrorAndErrorWithoutStaleCopy(t *testing.T) {
	e := newEnv(t, nil)
	e.item("/items/item-2?mode=stale") // soft TTL 30 s, stale window 30 s more
	e.clock.Advance(31 * time.Second)
	e.do("POST", "/admin/db?fail=true")
	if it := e.item("/items/item-2?mode=lease"); it.Source != "stale_if_error" {
		t.Fatalf("source %s", it.Source)
	}
	if code, _, _ := e.do("GET", "/items/item-9?mode=lease"); code != 503 {
		t.Fatalf("missing key with the database down: %d", code)
	}
	e.do("POST", "/admin/db?fail=false")
	if it := e.item("/items/item-9?mode=lease"); it.Source != "recomputed" {
		t.Fatalf("after recovery: %+v", it)
	}
}

func TestLeaderClientGoingAwayDoesNotFailJoiners(t *testing.T) {
	e := newEnv(t, nil)
	release := e.db.Hold()
	ctx, cancel := context.WithCancel(context.Background())
	req, _ := http.NewRequestWithContext(ctx, "GET", e.url+"/items/item-4?mode=singleflight&instance=0", nil)
	go func() {
		if resp, err := http.DefaultClient.Do(req); err == nil {
			resp.Body.Close()
		}
	}()
	wctx, wcancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer wcancel()
	if err := e.db.WaitInflight(wctx, 1); err != nil {
		t.Fatal(err)
	}
	joined := make(chan sp.Item)
	go func() { joined <- e.item("/items/item-4?mode=singleflight&instance=0") }()
	until(t, "the joiner waits", func() bool { return e.metric("cache_waiters", `kind="singleflight"`) == 1 })
	cancel() // the leader's client goes away
	time.Sleep(10 * time.Millisecond)
	release()
	if it := <-joined; it.Source != "joined" || it.Version != 1 {
		t.Fatalf("joiner got %+v", it)
	}
	if e.db.Queries() != 1 {
		t.Fatalf("%d reads", e.db.Queries())
	}
}

func TestFlushThenLeaseRecomputesEachKeyOnce(t *testing.T) {
	e := newEnv(t, nil)
	for i := 0; i < 5; i++ {
		e.item(fmt.Sprintf("/items/k%d?mode=lease", i))
	}
	if code, _, body := e.do("POST", "/admin/flush"); code != 200 || !strings.Contains(string(body), "flushed 5") {
		t.Fatalf("flush: %d %s", code, body)
	}
	before := e.db.Queries()
	var wg sync.WaitGroup
	for i := 0; i < 40; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			e.item(fmt.Sprintf("/items/k%d?mode=lease&instance=%d", i%5, i%4))
		}(i)
	}
	wg.Wait()
	if got := e.db.Queries() - before; got != 5 {
		t.Fatalf("%d reads after the flush, want 5 (one per key)", got)
	}
}

// The real load test, small: every answer correct and every counter adds
// up. It checks correctness only, never speed.
func TestRealHTTPLoadRunIsCorrect(t *testing.T) {
	for _, mode := range sim.HTTPModes {
		r, err := sim.RunHTTP(mode, 8, 600)
		if err != nil {
			t.Fatal(err)
		}
		if err := r.Check(); err != nil {
			t.Fatal(err)
		}
	}
}
