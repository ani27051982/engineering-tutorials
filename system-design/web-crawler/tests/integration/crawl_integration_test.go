//go:build integration

// Package integration crawls the test site over real HTTP: httptest servers
// bound to 127.0.0.1 on an OS-chosen port, the real HTTPFetcher, robots.txt,
// the frontier, the duplicate detectors and the worker pool all together.
// Time is a FakeClock, so crawl delays are honoured in the recorded times
// without the tests waiting for them. Run with
//
//	go test -tags integration ./tests/integration/
//
// Author: Animesh Kumar Dubey
package integration

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/scenarios"
	"tutorials/system-design/web-crawler/internal/testsite"
)

const ua = scenarios.UserAgent

func serve(t *testing.T, h http.Handler) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(h) // listens on 127.0.0.1:0
	t.Cleanup(srv.Close)
	return srv
}

func crawl(t *testing.T, cfg crawler.Config) *crawler.Result {
	t.Helper()
	if cfg.Fetcher == nil {
		cfg.Fetcher = &crawler.HTTPFetcher{UserAgent: ua}
	}
	cfg.UserAgent = ua
	if cfg.Clock == nil {
		cfg.Clock = crawler.NewFakeClock(scenarios.Start)
	}
	res, err := crawler.Crawl(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	return res
}

// The same site crawled over real HTTP and in-process gives the same pages,
// in the same order, at the same times, with the same verdicts.
func TestHTTPCrawlMatchesInProcessCrawl(t *testing.T) {
	site := testsite.New()
	srv := serve(t, site)
	res := crawl(t, crawler.Config{Seeds: []string{srv.URL + "/"}, MaxDepth: 3, Workers: 4})
	want := scenarios.CrawlSite(crawler.Config{MaxDepth: 3, Workers: 4})
	fix := func(s string) string { return strings.ReplaceAll(s, srv.URL, "http://site.test") }
	if len(res.Pages) != len(want.Pages) {
		t.Fatalf("%d pages over HTTP, %d in process", len(res.Pages), len(want.Pages))
	}
	for i, p := range res.Pages {
		p.URL, p.RedirectedTo, p.DuplicateOf, p.NearDuplicateOf = fix(p.URL), fix(p.RedirectedTo), fix(p.DuplicateOf), fix(p.NearDuplicateOf)
		if p != want.Pages[i] {
			t.Errorf("page %d:\n http   %+v\n memory %+v", i, p, want.Pages[i])
		}
	}
	if res.Stats != want.Stats {
		t.Errorf("stats %+v, want %+v", res.Stats, want.Stats)
	}

	reqs := site.Requests()
	if reqs[0].Path != "/robots.txt" {
		t.Fatalf("first request %q, robots.txt must come first", reqs[0].Path)
	}
	counts := map[string]int{}
	for _, r := range reqs {
		if r.UserAgent != ua {
			t.Errorf("request %s sent User-Agent %q", r.Path, r.UserAgent)
		}
		counts[r.Path]++
		for _, banned := range []string{"/private/secret.html", "/docs/manual.pdf", "/hidden", "/ads", "/script-link", "/blog/draft"} {
			if r.Path == banned {
				t.Errorf("fetched %s, which must never be fetched", banned)
			}
		}
	}
	for p, n := range counts {
		// /about is requested twice: once for itself and once at the end of
		// the /old-about redirect, which the crawler only learns about by
		// following it.
		if n > 1 && p != "/about" {
			t.Errorf("%s requested %d times", p, n)
		}
	}
}

// Two hosts are crawled side by side, each at its own pace: the crawl takes
// as long as the slowest host, not the sum of both.
func TestTwoHostsPoliteAndInParallel(t *testing.T) {
	fast := http.NewServeMux()
	fast.HandleFunc("/robots.txt", func(w http.ResponseWriter, _ *http.Request) {
		_, _ = w.Write([]byte("User-agent: *\nCrawl-delay: 0.5\n"))
	})
	fast.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html")
		_, _ = w.Write([]byte(`<p>fast ` + r.URL.Path + `</p><a href="/1">1</a><a href="/2">2</a><a href="/3">3</a>`))
	})
	slow, fastSrv := serve(t, testsite.New()), serve(t, fast)
	res := crawl(t, crawler.Config{Seeds: []string{slow.URL + "/", fastSrv.URL + "/"}, MaxDepth: 1, Workers: 4})

	last := map[string]int64{}
	byHost := map[string]int{}
	for _, p := range res.Pages {
		h := crawler.HostOf(p.URL)
		if n, ok := last[h]; ok {
			gap := p.AtMs - n
			want := int64(2000)
			if h == crawler.HostOf(fastSrv.URL+"/") {
				want = 500
			}
			if gap < want {
				t.Errorf("%s: only %d ms after the previous request (crawl delay %d)", h, gap, want)
			}
		}
		last[h] = p.AtMs
		byHost[h]++
	}
	if byHost[crawler.HostOf(fastSrv.URL+"/")] != 4 || res.Stats.RobotsFetched != 2 {
		t.Fatalf("pages per host %v, robots %d", byHost, res.Stats.RobotsFetched)
	}
	// 7 pages on the slow host, 2 s apart = 12 s; the fast host's 4 pages
	// fit inside that time.
	if res.Stats.ElapsedMs != 12000 {
		t.Fatalf("elapsed %d ms", res.Stats.ElapsedMs)
	}
}

// The worker pool really overlaps fetches: two hosts each hold their
// response until the other host's request has arrived. With one fetch at a
// time this would never complete; the test fails (instead of hanging) if
// the second request does not arrive within 10 s.
func TestWorkerPoolFetchesConcurrently(t *testing.T) {
	var arrived sync.WaitGroup
	arrived.Add(2)
	both := make(chan struct{})
	go func() { arrived.Wait(); close(both) }()
	handler := func(name string) http.Handler {
		var once sync.Once
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.URL.Path == "/robots.txt" {
				http.NotFound(w, r)
				return
			}
			once.Do(arrived.Done)
			select {
			case <-both:
			case <-time.After(10 * time.Second):
				t.Errorf("%s: the other host's request never arrived (fetches are not concurrent)", name)
			}
			_, _ = w.Write([]byte("<p>" + name + "</p>"))
		})
	}
	a, b := serve(t, handler("a")), serve(t, handler("b"))
	res := crawl(t, crawler.Config{Seeds: []string{a.URL + "/", b.URL + "/"}, Workers: 2})
	if len(res.Pages) != 2 || res.Pages[0].Status != 200 || res.Pages[1].Status != 200 {
		t.Fatalf("%+v", res.Pages)
	}
}

// A host whose robots.txt answers 503 is not crawled at all.
func TestRobotsServerErrorOverHTTP(t *testing.T) {
	var mu sync.Mutex
	var paths []string
	srv := serve(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		mu.Lock()
		paths = append(paths, r.URL.Path)
		mu.Unlock()
		if r.URL.Path == "/robots.txt" {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		_, _ = w.Write([]byte("<p>hello</p>"))
	}))
	res := crawl(t, crawler.Config{Seeds: []string{srv.URL + "/"}})
	if len(res.Pages) != 0 || len(paths) != 1 || res.Skipped[0].Reason != crawler.SkipRobots {
		t.Fatalf("pages %v requests %v", res.Pages, paths)
	}
}

// The calendar trap would go on forever; the depth limit and the page limit
// each stop it, over real HTTP.
func TestCrawlerTrapIsBounded(t *testing.T) {
	srv := serve(t, testsite.New())
	seed := srv.URL + "/calendar?month=1"
	res := crawl(t, crawler.Config{Seeds: []string{seed}, MaxDepth: 10, MaxPages: 1000})
	if len(res.Pages) != 11 {
		t.Fatalf("depth limit 10 fetched %d calendar pages, want 11", len(res.Pages))
	}
	res = crawl(t, crawler.Config{Seeds: []string{seed}, MaxDepth: 1000, MaxPages: 25})
	if len(res.Pages) != 25 || res.Stats.LeftInFrontier != 1 {
		t.Fatalf("page limit 25: %d pages, %d left", len(res.Pages), res.Stats.LeftInFrontier)
	}
}

// A large response is cut at MaxBodyBytes and its links after the cut are
// not followed; the crawl goes on.
func TestBodyLimitOverHTTP(t *testing.T) {
	srv := serve(t, http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/":
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte(`<a href="/early">early</a>` + strings.Repeat("<p>filler</p>", 1000) + `<a href="/late">late</a>`))
		case "/robots.txt":
			http.NotFound(w, r)
		default:
			_, _ = w.Write([]byte("<p>" + r.URL.Path + "</p>"))
		}
	}))
	res := crawl(t, crawler.Config{Seeds: []string{srv.URL + "/"}, MaxDepth: 1,
		Fetcher: &crawler.HTTPFetcher{UserAgent: ua, MaxBodyBytes: 2048}})
	if len(res.Pages) != 2 || !strings.HasSuffix(res.Pages[1].URL, "/early") {
		t.Fatalf("%+v", res.Pages)
	}
}
