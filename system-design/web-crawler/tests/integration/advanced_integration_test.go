//go:build integration

// Integration tests for the advanced parts over real HTTP on 127.0.0.1
// (port 0): the status server's /metrics, conditional GET, a 429 with
// Retry-After, request ids reaching the server, the DNS cache in the
// dialer, and a short real load run that checks correctness only.
//
// Author: Animesh Kumar Dubey
package integration

import (
	"bytes"
	"context"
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

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/scenarios"
	"tutorials/system-design/web-crawler/internal/sim"
	"tutorials/system-design/web-crawler/internal/testsite"
)

func get(t *testing.T, url string) (int, string) {
	t.Helper()
	resp, err := http.Get(url)
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(b)
}

func TestStatusServerMetricsAfterARealCrawl(t *testing.T) {
	site := testsite.New()
	srv := serve(t, site)
	m := crawler.NewCrawlMetrics()
	var logs bytes.Buffer
	logger := slog.New(slog.NewJSONHandler(&logs, nil))
	res := crawl(t, crawler.Config{Seeds: []string{srv.URL + "/"}, MaxDepth: 3, Workers: 4,
		Metrics: m, Logger: logger, CrawlID: "it"})
	status := crawler.NewStatusServer(m, logger)
	status.Record(res.Stats)
	api := serve(t, status)

	code, body := get(t, api.URL+"/metrics")
	if code != 200 {
		t.Fatalf("/metrics: %d", code)
	}
	ok2xx := 0
	for _, line := range strings.Split(body, "\n") {
		if strings.HasPrefix(line, `crawler_fetches_total{status="2xx"} `) {
			ok2xx, _ = strconv.Atoi(strings.Fields(line)[1])
		}
	}
	if ok2xx == 0 || ok2xx > res.Stats.Fetched {
		t.Fatalf("2xx fetches %d, crawl fetched %d", ok2xx, res.Stats.Fetched)
	}
	for _, want := range []string{"crawler_fetch_duration_seconds_bucket", `crawler_robots_fetches_total{status="2xx"} 1`,
		"crawler_seen_urls ", `crawler_urls_skipped_total{reason="robots"}`} {
		if !strings.Contains(body, want) {
			t.Fatalf("/metrics lacks %q", want)
		}
	}
	if code, body := get(t, api.URL+"/status"); code != 200 || !strings.Contains(body, `"crawls_finished":1`) {
		t.Fatalf("/status: %d %s", code, body)
	}
	// Every page request carried a request id that is also in the log.
	for _, r := range site.Requests() {
		if r.Path == "/robots.txt" {
			continue
		}
		if !strings.HasPrefix(r.RequestID, "it-") || !strings.Contains(logs.String(), `"request_id":"`+r.RequestID+`"`) {
			t.Fatalf("request %s has id %q not found in the log", r.Path, r.RequestID)
		}
	}
}

func TestConditionalGetOverHTTPReturns304(t *testing.T) {
	const etag = `"v1"`
	var mu sync.Mutex
	full, notModified := 0, 0
	srv := serve(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		w.Header().Set("ETag", etag)
		w.Header().Set("Last-Modified", "Thu, 01 Jan 2026 00:00:00 GMT")
		if r.Header.Get("If-None-Match") == etag {
			notModified++
			w.WriteHeader(http.StatusNotModified)
			return
		}
		full++
		w.Header().Set("Content-Type", "text/html")
		_, _ = w.Write([]byte(strings.Repeat("<p>page</p>", 1000)))
	}))
	f := &crawler.HTTPFetcher{UserAgent: ua}
	first, err := f.FetchIf(context.Background(), srv.URL+"/a", crawler.Validators{})
	if err != nil || first.Status != 200 || first.ETag != etag || len(first.Body) == 0 {
		t.Fatalf("first fetch: %+v %v", first.Status, err)
	}
	second, err := f.FetchIf(context.Background(), srv.URL+"/a", crawler.Validators{ETag: first.ETag, LastModified: first.LastModified})
	if err != nil || second.Status != 304 || len(second.Body) != 0 {
		t.Fatalf("revisit: status %d, %d bytes, %v", second.Status, len(second.Body), err)
	}
	if full != 1 || notModified != 1 {
		t.Fatalf("server saw %d full and %d conditional answers", full, notModified)
	}
}

func TestCrawlWaitsForRetryAfterOverHTTP(t *testing.T) {
	var mu sync.Mutex
	hits := map[string]int{}
	srv := serve(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		defer mu.Unlock()
		hits[r.URL.Path]++
		switch {
		case r.URL.Path == "/robots.txt":
			http.NotFound(w, r)
		case r.URL.Path == "/busy" && hits["/busy"] == 1:
			w.Header().Set("Retry-After", "45")
			w.WriteHeader(http.StatusTooManyRequests)
		default:
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte(`<a href="/busy">busy</a> ` + r.URL.Path))
		}
	}))
	clock := crawler.NewFakeClock(scenarios.Start)
	res := crawl(t, crawler.Config{Seeds: []string{srv.URL + "/"}, MaxDepth: 2, Clock: clock,
		Politeness: &crawler.PolitenessConfig{}})
	if hits["/busy"] != 2 || res.Stats.Retried != 1 {
		t.Fatalf("busy hit %d times, retried %d", hits["/busy"], res.Stats.Retried)
	}
	var atMs int64 = -1
	for _, p := range res.Pages {
		if strings.HasSuffix(p.URL, "/busy") && p.Status == 200 {
			atMs = p.AtMs
		}
	}
	// The 429 came at about 1 s (after "/" and the crawl delay), so the
	// successful retry must be at least 45 s after that.
	if atMs < 46_000 {
		t.Fatalf("the 200 for /busy came at %d ms, the server asked for 45 s", atMs)
	}
}

type mapResolver map[string]string

func (m mapResolver) LookupHost(_ context.Context, host string) ([]string, error) {
	if ip, ok := m[host]; ok {
		return []string{ip}, nil
	}
	return nil, &net.DNSError{Err: "no such host", Name: host, IsNotFound: true}
}

func TestDNSCacheResolvesOncePerHostInTheDialer(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/robots.txt" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html")
		_, _ = w.Write([]byte(`<a href="/1">1</a><a href="/2">2</a><a href="/3">3</a>` + r.URL.Path))
	}))
	t.Cleanup(srv.Close)
	_, port, _ := net.SplitHostPort(strings.TrimPrefix(srv.URL, "http://"))
	dns := crawler.NewDNSCache(mapResolver{"site.test": "127.0.0.1"}, crawler.NewFakeClock(scenarios.Start))
	// No keep-alive, so every request dials (a crawler with millions of
	// hosts cannot keep a connection open to each one).
	client := &http.Client{Transport: &http.Transport{DisableKeepAlives: true,
		DialContext: dns.DialContext(&net.Dialer{Timeout: 5 * time.Second})}}
	res := crawl(t, crawler.Config{Seeds: []string{"http://site.test:" + port + "/"}, MaxDepth: 2,
		Fetcher: &crawler.HTTPFetcher{UserAgent: ua, Client: client}})
	if res.Stats.Fetched != 4 {
		t.Fatalf("fetched %d pages, want 4", res.Stats.Fetched)
	}
	st := dns.Stats()
	if st.Resolved != 1 || st.Lookups != 5 || st.Hits != 4 {
		t.Fatalf("dns stats %+v: want one resolution for 5 requests", st)
	}
}

func TestRealHTTPLoadRunIsCorrect(t *testing.T) {
	res, err := sim.RunHTTP(4, 60, 8)
	if err != nil {
		t.Fatal(err)
	}
	if err := res.Check(); err != nil {
		t.Fatal(err)
	}
}
