//go:build integration

// Package integration tests the three-region service over real HTTP on
// 127.0.0.1 (port 0). The clock is manual: time spent on the simulated
// network moves it, so every number below is exact. Run with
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
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	cr "tutorials/system-design/caching-layers/cross-region-cache"
	"tutorials/system-design/caching-layers/cross-region-cache/internal/sim"
)

// syncBuffer collects log lines from the server's goroutines.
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

type world struct {
	t     *testing.T
	svc   *cr.Service
	clock *cr.ManualClock
	url   string
	logs  *syncBuffer
}

func start(t *testing.T, cfg cr.ServiceConfig) *world {
	t.Helper()
	w := &world{t: t, clock: cr.NewManualClock(cr.Epoch), logs: &syncBuffer{}}
	cfg.Clock, cfg.Items, cfg.Logger = w.clock, 5, slog.New(slog.NewJSONHandler(w.logs, nil))
	cfg.Sleep = func(_ context.Context, d time.Duration) { w.pass(d) }
	svc, err := cr.NewService(cfg)
	if err != nil {
		t.Fatal(err)
	}
	w.svc = svc
	srv := httptest.NewServer(svc.Handler())
	t.Cleanup(srv.Close)
	w.url = srv.URL
	return w
}

// pass moves the clock by d and lets the streams deliver.
func (w *world) pass(d time.Duration) {
	w.clock.Advance(d)
	w.svc.Pump()
}

type reply struct {
	cr.Answer
	code   int
	header http.Header
	text   string
}

func (w *world) do(method, path, body string, header ...string) reply {
	w.t.Helper()
	req, err := http.NewRequest(method, w.url+path, strings.NewReader(body))
	if err != nil {
		w.t.Fatal(err)
	}
	for i := 0; i < len(header); i += 2 {
		req.Header.Set(header[i], header[i+1])
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		w.t.Fatal(err)
	}
	defer resp.Body.Close()
	data, _ := io.ReadAll(resp.Body)
	r := reply{code: resp.StatusCode, header: resp.Header, text: string(data)}
	_ = json.Unmarshal(data, &r.Answer)
	return r
}

func (w *world) get(region, key, mode string, token int64) reply {
	w.t.Helper()
	r := w.do("GET", "/regions/"+region+"/items/"+key+"?mode="+mode, "", "X-Freshness-Token", strconv.FormatInt(token, 10))
	if r.code != http.StatusOK {
		w.t.Fatalf("GET %s in %s: %d %s", key, region, r.code, r.text)
	}
	return r
}

func (w *world) put(region, key, mode string) reply {
	w.t.Helper()
	r := w.do("PUT", "/regions/"+region+"/items/"+key+"?mode="+mode, "new value")
	if r.code != http.StatusOK {
		w.t.Fatalf("PUT %s in %s: %d %s", key, region, r.code, r.text)
	}
	return r
}

func (w *world) admin(path string) {
	w.t.Helper()
	if r := w.do("POST", "/admin/"+path, ""); r.code != http.StatusOK {
		w.t.Fatalf("POST /admin/%s: %d %s", path, r.code, r.text)
	}
}

func (w *world) metric(name, filter string) float64 {
	w.t.Helper()
	r := w.do("GET", "/metrics", "")
	if ct := r.header.Get("Content-Type"); !strings.HasPrefix(ct, "text/plain") {
		w.t.Fatalf("metrics content type %q", ct)
	}
	return sim.SumMetricWhere(r.text, name, filter)
}

func TestHeadersHealthAndLogs(t *testing.T) {
	w := start(t, cr.ServiceConfig{})
	if r := w.do("GET", "/health", ""); r.code != 200 || r.text != "ok\n" {
		t.Fatalf("health: %d %q", r.code, r.text)
	}
	r := w.do("GET", "/regions/eu-west/items/item-3", "", "X-Request-Id", "my-id")
	if r.header.Get("X-Request-Id") != "my-id" || r.header.Get("X-Source") != "local" || r.header.Get("X-Freshness-Token") != "4" || r.Version != 4 {
		t.Fatalf("headers %v, body %s", r.header, r.text)
	}
	if id := w.do("GET", "/regions/eu-west/items/item-3", "").header.Get("X-Request-Id"); id != "xr-00000001" {
		t.Fatalf("generated request id %q", id)
	}
	if id := w.do("GET", "/regions/eu-west/items/item-3", "", "X-Request-Id", strings.Repeat("x", 129)).header.Get("X-Request-Id"); id != "xr-00000002" {
		t.Fatalf("a request id that is too long was kept: %q", id)
	}
	var line map[string]any
	first, _, _ := strings.Cut(w.logs.String(), "\n")
	if err := json.Unmarshal([]byte(first), &line); err != nil {
		t.Fatal(err)
	}
	if line["request_id"] != "my-id" || line["region"] != "eu-west" || line["source"] != "local" || line["status"] != 200.0 {
		t.Fatalf("log line %v", line)
	}
}

func TestBadRequests(t *testing.T) {
	w := start(t, cr.ServiceConfig{Mode: cr.ModeNone})
	for _, c := range []struct {
		method, path, token, body string
		code                      int
	}{
		{"GET", "/regions/mars/items/item-1", "", "", 400},
		{"GET", "/regions/eu-west/items/item-1?mode=maybe", "", "", 400},
		{"GET", "/regions/eu-west/items/item-1", "soon", "", 400},
		{"GET", "/regions/eu-west/items/missing", "", "", 404},
		{"GET", "/regions/eu-west/items/missing?mode=main", "", "", 404},
		{"HEAD", "/regions/eu-west/items/missing", "", "", 404},
		{"PUT", "/regions/eu-west/items/item-1", "", strings.Repeat("x", 64<<10+1), 413},
		{"POST", "/admin/stream", "", "", 400},
		{"POST", "/admin/stream?region=us-east", "", "", 400},
		{"POST", "/admin/stream?region=eu-west&lag_ms=soon", "", "", 400},
		{"POST", "/admin/stream?region=eu-west&lag_ms=-1", "", "", 400},
		{"POST", "/admin/stream?region=eu-west&lag_ms=9300000000000", "", "", 400}, // in nanoseconds this wraps round to a negative lag
		{"POST", "/admin/stream?region=eu-west&paused=perhaps", "", "", 400},
		{"POST", "/admin/link?region=eu-west&down=perhaps", "", "", 400},
		{"POST", "/admin/warm?region=eu-west&from=eu-west", "", "", 400},
		{"POST", "/admin/warm?region=eu-west&from=mars", "", "", 400},
	} {
		if r := w.do(c.method, c.path, c.body, "X-Freshness-Token", c.token); r.code != c.code {
			t.Errorf("%s %s: %d %s, want %d", c.method, c.path, r.code, r.text, c.code)
		}
	}
	if w.svc.Main().Pos() != 5 || w.svc.Link("eu-west").Down() {
		t.Error("a refused request changed something")
	}
}

// TestPanicIsAnsweredAndLogged lets one request panic in the middle of a far
// read: the client gets a 500, and nothing stays locked behind it.
func TestPanicIsAnsweredAndLogged(t *testing.T) {
	var once sync.Once
	logs := &syncBuffer{}
	svc, err := cr.NewService(cr.ServiceConfig{Items: 1, Clock: cr.NewManualClock(cr.Epoch), Logger: slog.New(slog.NewJSONHandler(logs, nil)),
		Sleep: func(context.Context, time.Duration) { once.Do(func() { panic("boom") }) }})
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	w := &world{t: t, svc: svc, url: srv.URL}
	if r := w.do("GET", "/regions/eu-west/items/item-0?mode=main", ""); r.code != 500 || r.text != "{\"error\":\"internal error\"}\n" {
		t.Fatalf("%d %q", r.code, r.text)
	}
	if !strings.Contains(logs.String(), `"panic":"boom"`) {
		t.Fatalf("not logged: %s", logs.String())
	}
	if n := w.metric("http_requests_total", `code="500"`); n != 1 {
		t.Fatalf("%v answers with 500 counted", n)
	}
	w.put("eu-west", "item-0", cr.ModeBoth)
}

func TestAdminTokenGuardsTheAdminRoutes(t *testing.T) {
	w := start(t, cr.ServiceConfig{AdminToken: "secret"})
	if r := w.do("POST", "/admin/flush?region=eu-west", ""); r.code != http.StatusUnauthorized {
		t.Fatalf("without a token: %d", r.code)
	}
	if r := w.do("POST", "/admin/flush?region=eu-west", "", "Authorization", "Bearer wrong"); r.code != http.StatusUnauthorized {
		t.Fatalf("with a wrong token: %d", r.code)
	}
	if r := w.do("POST", "/admin/flush?region=eu-west", "", "Authorization", "Bearer secret"); r.code != http.StatusOK {
		t.Fatalf("with the token: %d", r.code)
	}
	if r := w.do("GET", "/regions/eu-west/items/item-1", ""); r.code != http.StatusOK {
		t.Fatalf("items need no admin token: %d", r.code)
	}
}

func TestEveryModeAfterAWriteInTheSameRegion(t *testing.T) {
	for mode, want := range map[string]struct {
		source, why string
		version     int64
	}{
		cr.ModeNone:   {"local", "", 2},
		cr.ModeMarker: {"main", "marker", 6},
		cr.ModeToken:  {"main", "token", 6},
		cr.ModeBoth:   {"main", "marker", 6},
		cr.ModeMain:   {"main", "always", 6},
	} {
		t.Run(mode, func(t *testing.T) {
			w := start(t, cr.ServiceConfig{})
			w.get("eu-west", "item-1", mode, 0)
			p := w.put("eu-west", "item-1", mode)
			if p.Token != 6 || p.Version != 6 {
				t.Fatalf("the write answered %s", p.text)
			}
			r := w.get("eu-west", "item-1", mode, p.Token)
			if r.Source != want.source || r.Why != want.why || r.Version != want.version || r.Stale != (want.version != 6) {
				t.Fatalf("read after the write: %s", r.text)
			}
			w.pass(3 * time.Second)
			if r := w.get("eu-west", "item-1", mode, p.Token); r.Version != 6 || r.Stale {
				t.Fatalf("after the replication: %s", r.text)
			}
			if n := w.metric("region_markers", ""); n != 0 {
				t.Fatalf("%v markers left", n)
			}
		})
	}
}

func TestAWriteInTheMainRegionIsSeenThereAtOnce(t *testing.T) {
	w := start(t, cr.ServiceConfig{})
	w.get("us-east", "item-1", cr.ModeBoth, 0)
	p := w.put("us-east", "item-1", cr.ModeBoth)
	if r := w.get("us-east", "item-1", cr.ModeBoth, p.Token); r.Source != "local" || r.Version != 6 {
		t.Fatalf("%s", r.text)
	}
	if r := w.get("us-east", "item-1", cr.ModeBoth, p.Token); r.Source != "cache" || r.Version != 6 {
		t.Fatalf("%s", r.text)
	}
}

func TestTokenWaitsForAReplicaThatIsAlmostThere(t *testing.T) {
	w := start(t, cr.ServiceConfig{Regions: cr.DefaultRegions(100 * time.Millisecond)})
	p := w.put("eu-west", "item-1", cr.ModeToken) // commits at 40 ms, answered at 80 ms
	before := w.clock.Now()
	r := w.get("ap-south", "item-1", cr.ModeToken, p.Token)
	if r.Source != "local" || r.Why != "token" || r.Version != 6 {
		t.Fatalf("%s", r.text)
	}
	if took := w.clock.Now().Sub(before); took != 60*time.Millisecond {
		t.Fatalf("waited %v, the change was 60 ms away", took)
	}
	if n := w.metric("cache_token_waits_total", `region="ap-south"`); n != 12 {
		t.Fatalf("%v polls", n)
	}
}

func TestATokenNeverLetsAUserGoBackInTime(t *testing.T) {
	w := start(t, cr.ServiceConfig{})
	w.put("us-east", "item-1", cr.ModeToken)
	w.get("ap-south", "item-1", cr.ModeToken, 0)          // caches the old value there
	r := w.get("eu-west", "item-1", cr.ModeMain, 0)       // another user sees the new one
	next := w.get("ap-south", "item-1", "none", 0)        // and moves without the token
	safe := w.get("ap-south", "item-1", "token", r.Token) // or with it
	if r.Version != 6 || next.Version != 2 || safe.Version != 6 {
		t.Fatalf("saw %d, then %d without and %d with the token", r.Version, next.Version, safe.Version)
	}
}

func TestALongerLagKeepsTheOldValueLonger(t *testing.T) {
	w := start(t, cr.ServiceConfig{})
	w.admin("stream?region=eu-west&lag_ms=10000")
	w.put("us-east", "item-1", cr.ModeNone)
	w.pass(9 * time.Second)
	eu, ap := w.get("eu-west", "item-1", cr.ModeNone, 0), w.get("ap-south", "item-1", cr.ModeNone, 0)
	if eu.Version != 2 || ap.Version != 6 {
		t.Fatalf("after 9 s eu-west answers %d and ap-south %d", eu.Version, ap.Version)
	}
	if age := w.metric("region_age_seconds", `region="eu-west"`); age != 10 {
		t.Fatalf("age %v", age)
	}
	w.pass(time.Second)
	if eu := w.get("eu-west", "item-1", cr.ModeNone, 0); eu.Version != 6 {
		t.Fatalf("after 10 s: %s", eu.text)
	}
}

func TestWarmingOverHTTP(t *testing.T) {
	w := start(t, cr.ServiceConfig{})
	w.get("eu-west", "item-2", cr.ModeNone, 0)
	w.admin("warm?region=ap-south&from=eu-west")
	if r := w.get("ap-south", "item-2", cr.ModeNone, 0); r.Source != "warm" || r.Version != 3 {
		t.Fatalf("%s", r.text)
	}
	w.admin("warm?region=ap-south&from=")
	w.admin("flush?region=ap-south")
	if r := w.get("ap-south", "item-2", cr.ModeNone, 0); r.Source != "local" {
		t.Fatalf("%s", r.text)
	}
}

// TestFailure_MarkerNodeLostDuringALagSpike is the failure test of the
// lesson: replication to eu-west stalls, five keys are written from there,
// and the node with the markers dies. Users without a token then read old
// values until the replica catches up, or, when the catch-up's deletes are
// lost as well, until the TTL of what was cached. Writers with a token
// never do.
func TestFailure_MarkerNodeLostDuringALagSpike(t *testing.T) {
	const ttl = 20 * time.Second
	for _, deletesLost := range []bool{false, true} {
		t.Run(fmt.Sprintf("stream deletes lost %v", deletesLost), func(t *testing.T) {
			regions := cr.DefaultRegions(200 * time.Millisecond)
			regions[1].TTL = ttl
			w := start(t, cr.ServiceConfig{Regions: regions})
			w.admin("stream?region=eu-west&paused=true")
			tokens := make([]int64, 5)
			for i := range tokens {
				tokens[i] = w.put("eu-west", fmt.Sprintf("item-%d", i), cr.ModeBoth).Token
			}
			// round reads every key once as anyone and once as its writer.
			round := func() (stale, ownStale int) {
				for i, token := range tokens {
					key := fmt.Sprintf("item-%d", i)
					if r := w.get("eu-west", key, cr.ModeMarker, 0); r.Stale {
						stale++
					}
					if r := w.get("eu-west", key, cr.ModeBoth, token); r.Version < token {
						ownStale++
					}
				}
				return stale, ownStale
			}
			if stale, own := round(); stale != 0 || own != 0 {
				t.Fatalf("with markers: %d stale, %d own", stale, own)
			}

			if r := w.do("POST", "/admin/lose-markers?region=eu-west", ""); !strings.Contains(r.text, "lost 5 markers") {
				t.Fatalf("%s", r.text)
			}
			w.admin("flush?region=eu-west") // the same node held the entries
			staleFirst := 0
			for i := range tokens {
				if r := w.get("eu-west", fmt.Sprintf("item-%d", i), cr.ModeMarker, 0); r.Stale && r.Source == "local" {
					staleFirst++
				}
			}
			if staleFirst != 5 {
				t.Fatalf("%d of 5 first reads after the loss are stale; without a marker each asks the replica", staleFirst)
			}
			// Without tokens, the old values stay in the cache.
			for i := range tokens {
				if r := w.get("eu-west", fmt.Sprintf("item-%d", i), cr.ModeMarker, 0); !r.Stale || r.Source != "cache" {
					t.Fatalf("second read: %s", r.text)
				}
			}
			cachedAt := w.clock.Now()
			if deletesLost {
				w.admin("stream?region=eu-west&drop_deletes=true")
			}
			w.admin("stream?region=eu-west&paused=false")
			w.pass(200 * time.Millisecond) // everything has been replayed
			w.admin("stream?region=eu-west&drop_deletes=false")
			if n := w.metric("region_backlog_records", `region="eu-west"`); n != 0 {
				t.Fatalf("backlog %v", n)
			}
			last := time.Duration(0)
			for w.clock.Now().Sub(cachedAt) < 2*ttl {
				for i := range tokens {
					if r := w.get("eu-west", fmt.Sprintf("item-%d", i), cr.ModeMarker, 0); r.Stale {
						last = w.clock.Now().Sub(cachedAt)
					}
				}
				w.pass(500 * time.Millisecond)
			}
			if !deletesLost && last != 0 {
				t.Fatalf("still stale %v after the replica caught up", last)
			}
			if deletesLost && (last < ttl/2 || last >= ttl) {
				t.Fatalf("last stale read %v after the values were cached; the TTL of %v is the bound, and the only one", last, ttl)
			}
		})
	}
}

func TestFailure_TokensProtectTheWriterWithoutMarkers(t *testing.T) {
	w := start(t, cr.ServiceConfig{})
	w.admin("stream?region=eu-west&paused=true")
	token := w.put("eu-west", "item-1", cr.ModeBoth).Token
	w.admin("lose-markers?region=eu-west")
	w.admin("flush?region=eu-west")
	if r := w.get("eu-west", "item-1", cr.ModeBoth, 0); !r.Stale {
		t.Fatalf("somebody else: %s", r.text)
	}
	for i := 0; i < 5; i++ {
		if r := w.get("eu-west", "item-1", cr.ModeBoth, token); r.Stale || r.Version != token {
			t.Fatalf("the writer, read %d: %s", i, r.text)
		}
		w.admin("flush?region=eu-west")
	}
	// Replayed without its delete: the cache can no longer prove anything,
	// so the writer is served from the replica, which can.
	if r := w.get("eu-west", "item-1", cr.ModeBoth, 0); !r.Stale {
		t.Fatalf("%s", r.text)
	}
	w.admin("stream?region=eu-west&paused=false&drop_deletes=true")
	w.pass(3 * time.Second)
	if r := w.get("eu-west", "item-1", cr.ModeBoth, 0); !r.Stale || r.Source != "cache" {
		t.Fatalf("the test needs a stuck entry: %s", r.text)
	}
	if r := w.get("eu-west", "item-1", cr.ModeBoth, token); r.Stale || r.Source != "local" {
		t.Fatalf("the writer against a stuck entry: %s", r.text)
	}
	if n := w.metric("region_lost_deletes", `region="eu-west"`); n != 1 {
		t.Fatalf("%v lost deletes counted", n)
	}
}

// TestFailure_RegionCutOff cuts eu-west off from the main region: what it
// answers, for how long, and how it recovers.
func TestFailure_RegionCutOff(t *testing.T) {
	regions := cr.DefaultRegions(200 * time.Millisecond)
	regions[1].StaleLimit = 10 * time.Second
	w := start(t, cr.ServiceConfig{Regions: regions})
	w.pass(time.Second)
	w.get("eu-west", "item-1", cr.ModeBoth, 0)
	token := w.put("eu-west", "item-4", cr.ModeBoth).Token // the last write before the cut
	w.admin("stream?region=eu-west&paused=true")
	w.admin("link?region=eu-west&down=true")
	w.put("us-east", "item-1", cr.ModeBoth) // the world moves on
	w.pass(time.Second)

	if r := w.get("eu-west", "item-1", cr.ModeBoth, 0); r.Source != "cache" || !r.Stale {
		t.Fatalf("a cached key: %s", r.text)
	}
	if r := w.get("eu-west", "item-2", cr.ModeBoth, 0); r.Source != "local" {
		t.Fatalf("an uncached key: %s", r.text)
	}
	if r := w.get("eu-west", "item-4", cr.ModeBoth, token); r.Source != "stale" || r.Why != "marker" || r.Token != token {
		t.Fatalf("a key that needs the main region: %s", r.text)
	}
	if r := w.do("GET", "/regions/eu-west/items/item-4?strict=1", ""); r.code != 503 {
		t.Fatalf("strict: %d %s", r.code, r.text)
	}
	if r := w.do("PUT", "/regions/eu-west/items/item-3", "x"); r.code != 503 || !strings.Contains(r.text, "cannot be reached") {
		t.Fatalf("a write: %d %s", r.code, r.text)
	}
	if n := w.metric("region_markers", `region="eu-west"`); n != 1 {
		t.Fatalf("%v markers: only item-4 waits for a write, the refused one never left", n)
	}
	if w.metric("region_link_breaker_open", `region="eu-west"`) != 1 || w.metric("region_link_breaker_open", `region="ap-south"`) != 0 {
		t.Fatal("three failed calls must open eu-west's breaker and only that one")
	}

	w.pass(9 * time.Second) // beyond the staleness limit
	if r := w.do("GET", "/regions/eu-west/items/item-1", ""); r.code != 503 {
		t.Fatalf("past the limit: %d %s", r.code, r.text)
	}
	if r := w.get("ap-south", "item-1", cr.ModeBoth, 0); r.Version != 7 {
		t.Fatalf("the other regions are not affected: %s", r.text)
	}

	w.admin("link?region=eu-west&down=false")
	w.admin("stream?region=eu-west&paused=false")
	w.pass(time.Second) // breaker cool-down and replay
	for i := 0; i < 5; i++ {
		key := fmt.Sprintf("item-%d", i)
		want, _ := w.svc.Main().Read(key)
		if r := w.get("eu-west", key, cr.ModeNone, 0); r.Version != want.Version {
			t.Errorf("%s after the recovery: %s", key, r.text)
		}
	}
	if r := w.put("eu-west", "item-4", cr.ModeBoth); r.Version != 8 {
		t.Fatalf("writes work again: %s", r.text)
	}
	if n := w.metric("cache_writes_total", `result="refused"`); n != 1 {
		t.Fatalf("%v refused writes counted", n)
	}
}

func TestLostAnswerToAWriteIsReportedAsUnknown(t *testing.T) {
	var w *world
	var once sync.Once
	regions := cr.DefaultRegions(2 * time.Second)
	w = &world{t: t, clock: cr.NewManualClock(cr.Epoch)}
	svc, err := cr.NewService(cr.ServiceConfig{Regions: regions, Items: 5, Clock: w.clock, Sleep: func(_ context.Context, d time.Duration) {
		w.pass(d)
		if w.svc.Main().Pos() > 5 { // committed: cut the way back
			once.Do(func() { w.svc.Link("eu-west").SetDown(true) })
		}
	}})
	if err != nil {
		t.Fatal(err)
	}
	w.svc = svc
	srv := httptest.NewServer(svc.Handler())
	defer srv.Close()
	w.url = srv.URL
	if r := w.do("PUT", "/regions/eu-west/items/item-1", "x"); r.code != http.StatusGatewayTimeout {
		t.Fatalf("%d %s", r.code, r.text)
	}
	if n := w.metric("cache_writes_total", `result="unknown"`); n != 1 {
		t.Fatalf("%v unknown writes counted", n)
	}
	if n := w.metric("region_markers", `region="eu-west"`); n != 1 {
		t.Fatalf("%v markers: the row may have changed", n)
	}
}

func TestRealHTTPLoadRunIsCorrect(t *testing.T) {
	for _, mode := range cr.Modes {
		r, err := sim.RunHTTP(mode, 8, 800)
		if err == nil {
			err = r.Check()
		}
		if err != nil {
			t.Error(err)
		}
	}
}
