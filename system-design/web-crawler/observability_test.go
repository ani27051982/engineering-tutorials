// Unit tests for observability.go and the optional Crawl features: the
// metrics add up to the crawl's stats, one log line per fetch with a
// request id, the status server, the trap guard and adaptive politeness
// inside Crawl.
//
// Author: Animesh Kumar Dubey

package crawler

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
	"testing"
	"time"
)

func smallSite() *HandlerFetcher {
	pages := map[string]string{
		"/":       `<a href="/a">a</a> <a href="/b">b</a> <a href="/missing">gone</a> <a href="/a-copy">copy</a>`,
		"/a":      `<p>alpha page text</p><a href="/">home</a>`,
		"/a-copy": `<p>alpha page text</p><a href="/">home</a>`,
		"/b":      `<p>beta page</p>`,
	}
	return &HandlerFetcher{Hosts: map[string]http.Handler{"s.test": http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, ok := pages[r.URL.Path]
		if !ok {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html")
		_, _ = io.WriteString(w, body)
	})}}
}

func TestCrawlMetricsAndLogsAddUp(t *testing.T) {
	m := NewCrawlMetrics()
	var logs bytes.Buffer
	res, err := Crawl(context.Background(), Config{Seeds: []string{"http://s.test/"}, Fetcher: smallSite(),
		MaxDepth: 2, Clock: NewFakeClock(t0), Metrics: m, CrawlID: "c1",
		Logger: slog.New(slog.NewJSONHandler(&logs, nil))})
	if err != nil {
		t.Fatal(err)
	}
	if got := m.Fetches.Total(); int(got) != res.Stats.Fetched || res.Stats.Fetched != 5 {
		t.Fatalf("fetches metric %v, stats %d", got, res.Stats.Fetched)
	}
	if m.Fetches.Value("2xx") != 4 || m.Fetches.Value("4xx") != 1 || m.Duplicates.Value("exact") != 1 {
		t.Fatalf("metrics:\n%s", m.Registry.String())
	}
	if m.RobotsFetches.Value("4xx") != 1 || m.FetchDuration.Count() != 5 {
		t.Fatalf("robots %v durations %d", m.RobotsFetches.Value("4xx"), m.FetchDuration.Count())
	}
	text := m.Registry.String()
	for _, want := range []string{
		`crawler_fetches_total{status="2xx"} 4`,
		"crawler_frontier_urls 0",
		"crawler_seen_urls 5",
		"crawler_crawls_running 0",
		`crawler_fetch_duration_seconds_count 5`,
	} {
		if !strings.Contains(text, want+"\n") {
			t.Fatalf("missing %q in\n%s", want, text)
		}
	}
	lines := strings.Split(strings.TrimSpace(logs.String()), "\n")
	if len(lines) != 5 {
		t.Fatalf("%d log lines", len(lines))
	}
	ids := map[string]bool{}
	for _, l := range lines {
		var rec map[string]any
		if err := json.Unmarshal([]byte(l), &rec); err != nil {
			t.Fatal(err)
		}
		if rec["crawl_id"] != "c1" || rec["msg"] != "fetch" {
			t.Fatalf("log line %s", l)
		}
		ids[rec["request_id"].(string)] = true
	}
	if len(ids) != 5 || !ids["c1-000001"] {
		t.Fatalf("request ids %v", ids)
	}
}

func TestStatusServerServesMetricsAndStatus(t *testing.T) {
	m := NewCrawlMetrics()
	m.Fetches.Inc("2xx")
	var logs bytes.Buffer
	s := NewStatusServer(m, slog.New(slog.NewJSONHandler(&logs, nil)))
	s.Record(Stats{Fetched: 7})
	get := func(path string, hdr ...string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(http.MethodGet, path, nil)
		if len(hdr) > 0 {
			req.Header.Set("X-Request-Id", hdr[0])
		}
		rec := httptest.NewRecorder()
		s.ServeHTTP(rec, req)
		return rec
	}
	r := get("/metrics", "abc")
	if r.Code != 200 || !strings.Contains(r.Body.String(), `crawler_fetches_total{status="2xx"} 1`) ||
		!strings.HasPrefix(r.Header().Get("Content-Type"), "text/plain") || r.Header().Get("X-Request-Id") != "abc" {
		t.Fatalf("metrics: %d %q", r.Code, r.Body.String())
	}
	r = get("/status")
	var st struct {
		Finished int   `json:"crawls_finished"`
		Last     Stats `json:"last"`
	}
	if err := json.Unmarshal(r.Body.Bytes(), &st); err != nil || st.Finished != 1 || st.Last.Fetched != 7 {
		t.Fatalf("status %s %v", r.Body.String(), err)
	}
	if id := get("/healthz", strings.Repeat("x", 5000)).Header().Get("X-Request-Id"); len(id) != 16 {
		t.Fatalf("a 5,000 character request id was kept: %d characters", len(id))
	}
	if get("/healthz").Code != 200 || get("/nope").Code != 404 {
		t.Fatal("healthz or 404")
	}
	if !strings.Contains(m.Registry.String(), `crawler_status_http_requests_total{route="GET /metrics",code="200"} 1`) {
		t.Fatalf("status server metrics:\n%s", m.Registry.String())
	}
	if !strings.Contains(logs.String(), `"request_id":"abc"`) {
		t.Fatalf("request id not logged: %s", logs.String())
	}
}

// trapSite has a session id on every link and an endless calendar.
func trapSite() *HandlerFetcher {
	return &HandlerFetcher{Hosts: map[string]http.Handler{"s.test": http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html")
		switch r.URL.Path {
		case "/":
			_, _ = io.WriteString(w, `<a href="/shop?sid=1">shop</a><a href="/calendar?month=1">cal</a><a href="a/">a</a>`)
		case "/shop":
			_, _ = fmt.Fprintf(w, `<p>shop</p><a href="/shop?sid=%d">again</a>`, len(r.URL.RawQuery)*7)
		case "/calendar":
			var m int
			_, _ = fmt.Sscanf(r.URL.Query().Get("month"), "%d", &m)
			_, _ = fmt.Fprintf(w, `<p>month %d</p><a href="/calendar?month=%d">next</a>`, m, m+1)
		default: // a relative link that nests forever: /a/a/a/...
			_, _ = fmt.Fprintf(w, `<p>%s</p><a href="a/">deeper</a>`, r.URL.Path)
		}
	})}}
}

func TestTrapGuardInCrawlSavesTheBudget(t *testing.T) {
	without, err := Crawl(context.Background(), Config{Seeds: []string{"http://s.test/"}, Fetcher: trapSite(),
		MaxDepth: 1000, MaxPages: 200, Clock: NewFakeClock(t0)})
	if err != nil {
		t.Fatal(err)
	}
	with, err := Crawl(context.Background(), Config{Seeds: []string{"http://s.test/"}, Fetcher: trapSite(),
		MaxDepth: 1000, MaxPages: 200, Clock: NewFakeClock(t0), Traps: &TrapConfig{MaxPerPattern: 5}})
	if err != nil {
		t.Fatal(err)
	}
	if without.Stats.Fetched != 200 {
		t.Fatalf("without the guard the traps should eat the budget, fetched %d", without.Stats.Fetched)
	}
	reasons := map[string]int{}
	for _, s := range with.Skipped {
		reasons[s.Reason]++
	}
	// /, /shop (session id removed, so its own link is a repeat), 5 calendar
	// months, /a/ and /a/a/ (the third "a" is a repeated segment).
	if with.Stats.Fetched != 9 || reasons[SkipTrapPattern] != 1 || reasons[SkipTrapRepeat] != 1 {
		t.Fatalf("with the guard: fetched %d, skipped %v", with.Stats.Fetched, reasons)
	}
}

func TestAdaptivePolitenessInCrawlHonoursRetryAfter(t *testing.T) {
	calls := map[string]int{}
	f := &HandlerFetcher{Hosts: map[string]http.Handler{"s.test": http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		calls[r.URL.Path]++
		if r.URL.Path == "/b" && calls["/b"] == 1 {
			w.Header().Set("Retry-After", "30")
			w.WriteHeader(http.StatusTooManyRequests)
			return
		}
		w.Header().Set("Content-Type", "text/html")
		_, _ = io.WriteString(w, `<p>`+r.URL.Path+`</p><a href="/a">a</a><a href="/b">b</a><a href="/c">c</a>`)
	})}}
	res, err := Crawl(context.Background(), Config{Seeds: []string{"http://s.test/"}, Fetcher: f, MaxDepth: 2,
		Clock: NewFakeClock(t0), Politeness: &PolitenessConfig{}})
	if err != nil {
		t.Fatal(err)
	}
	var at []string
	for _, p := range res.Pages {
		at = append(at, fmt.Sprintf("%s@%d:%d", strings.TrimPrefix(p.URL, "http://s.test"), p.AtMs, p.Status))
	}
	// / at 0, /a at 1 s, /b at 2 s gets 429 + Retry-After 30: the host
	// pauses until 32 s. The back-off doubled the delay to 2 s; the success
	// of /c halves it back to 1 s, so /b is retried at 33 s.
	want := "/@0:200 /a@1000:200 /b@2000:429 /c@32000:200 /b@33000:200"
	if strings.Join(at, " ") != want || res.Stats.Retried != 1 {
		t.Fatalf("got  %s (retried %d)\nwant %s", strings.Join(at, " "), res.Stats.Retried, want)
	}
}

func TestDelayAfterOverloadIsNotShorterThanTheRetryAfter(t *testing.T) {
	p := NewPoliteness(PolitenessConfig{})
	next := p.Observe("x", t0, time.Millisecond, 429, 30*time.Second)
	if next.Before(t0.Add(30 * time.Second)) {
		t.Fatal(next)
	}
}
