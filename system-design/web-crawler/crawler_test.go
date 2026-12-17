// Unit tests for crawler.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"net/http"
	"net/url"
	"strings"
	"testing"
	"time"

	"tutorials/system-design/web-crawler/internal/testsite"
)

func siteFetcher(site http.Handler) *HandlerFetcher {
	return &HandlerFetcher{Hosts: map[string]http.Handler{"site.test": site}, UserAgent: "TutorialBot/1.0"}
}

func crawlSite(t *testing.T, cfg Config) (*Result, *testsite.Site) {
	t.Helper()
	site := testsite.New()
	cfg.Seeds = []string{"http://site.test/"}
	cfg.Fetcher = siteFetcher(site)
	cfg.Clock = NewFakeClock(t0)
	res, err := Crawl(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	return res, site
}

func urls(res *Result) map[string]PageResult {
	out := map[string]PageResult{}
	for _, p := range res.Pages {
		out[strings.TrimPrefix(p.URL, "http://site.test")] = p
	}
	return out
}

func skips(res *Result) map[string]string {
	out := map[string]string{}
	for _, s := range res.Skipped {
		out[strings.TrimPrefix(s.URL, "http://site.test")] = s.Reason
	}
	return out
}

func TestCrawlSite(t *testing.T) {
	res, site := crawlSite(t, Config{MaxDepth: 3})
	got := urls(res)
	for _, p := range []string{"/", "/about", "/blog/", "/blog/post-1", "/private/press.html", "/calendar?month=3"} {
		if got[p].Status != 200 {
			t.Errorf("%s not fetched: %+v", p, got[p])
		}
	}
	if got["/missing"].Status != 404 {
		t.Error("404 page recorded with its status")
	}
	if got["/blog/post-1-copy"].DuplicateOf != "http://site.test/blog/post-1" {
		t.Error("exact duplicate not detected")
	}
	if p := got["/blog/post-1-print"]; p.NearDuplicateOf != "http://site.test/blog/post-1" || p.Distance > 3 {
		t.Errorf("near duplicate: %+v", p)
	}
	if p := got["/old-about"]; p.RedirectedTo != "http://site.test/about" || p.DuplicateOf == "" {
		t.Errorf("redirect: %+v", p)
	}
	sk := skips(res)
	want := map[string]string{"/private/secret.html": SkipRobots, "/docs/manual.pdf": SkipRobots,
		"https://example.org/": SkipOutOfScope, "/calendar?month=4": SkipTooDeep, "/blog/archive/2019/old-post": SkipTooDeep}
	for u, reason := range want {
		if sk[u] != reason {
			t.Errorf("skip %s = %q, want %q (%v)", u, sk[u], reason, res.Skipped)
		}
	}
	for _, p := range site.Paths() {
		if strings.HasPrefix(p, "/private/secret") || p == "/hidden" || p == "/ads" || p == "/script-link" || strings.Contains(p, "draft") {
			t.Errorf("fetched %s", p)
		}
	}
	if site.Paths()[0] != "/robots.txt" {
		t.Error("robots.txt must be fetched before any page")
	}
	// Crawl-delay 2: one page every 2 s on the only host.
	for i, p := range res.Pages {
		if p.AtMs != int64(i)*2000 {
			t.Fatalf("page %d at %d ms", i, p.AtMs)
		}
	}
	if res.Stats.Fetched != len(res.Pages) || res.Stats.RobotsFetched != 1 {
		t.Errorf("stats %+v", res.Stats)
	}
}

func TestCrawlPageLimit(t *testing.T) {
	res, _ := crawlSite(t, Config{MaxDepth: 5, MaxPages: 3})
	if len(res.Pages) != 3 || res.Stats.LeftInFrontier == 0 {
		t.Fatalf("pages %d left %d", len(res.Pages), res.Stats.LeftInFrontier)
	}
	n := 0
	for _, s := range res.Skipped {
		if s.Reason == SkipPageLimit {
			n++
		}
	}
	if n != res.Stats.LeftInFrontier {
		t.Fatalf("%d page-limit skips, %d left", n, res.Stats.LeftInFrontier)
	}
}

func TestCrawlDepthZeroFetchesOnlySeeds(t *testing.T) {
	res, _ := crawlSite(t, Config{MaxDepth: 0})
	if len(res.Pages) != 1 || res.Pages[0].URL != "http://site.test/" {
		t.Fatalf("%+v", res.Pages)
	}
}

func TestCrawlRobotsForAnotherAgent(t *testing.T) {
	res, site := crawlSite(t, Config{MaxDepth: 3, UserAgent: "BadBot/2.0"})
	if len(res.Pages) != 0 || len(site.Paths()) != 1 {
		t.Fatalf("BadBot is disallowed everywhere: %v", site.Paths())
	}
}

func TestCrawlRobotsUnavailable(t *testing.T) {
	for status, wantPages := range map[int]int{404: 1, 410: 1, 500: 0, 503: 0} {
		h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.URL.Path == "/robots.txt" {
				w.WriteHeader(status)
				return
			}
			_, _ = w.Write([]byte("<p>hi</p>"))
		})
		res, err := Crawl(context.Background(), Config{Seeds: []string{"http://site.test/"}, Fetcher: siteFetcher(h), Clock: NewFakeClock(t0)})
		if err != nil || len(res.Pages) != wantPages {
			t.Errorf("robots %d: %d pages, want %d (%v)", status, len(res.Pages), wantPages, err)
		}
	}
}

func TestCrawlErrorsAndNonHTML(t *testing.T) {
	f := &HandlerFetcher{Hosts: map[string]http.Handler{"a.test": http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/":
			_, _ = w.Write([]byte(`<a href="/img.png">img</a><a href="http://gone.test/">x</a>`))
		case "/img.png":
			w.Header().Set("Content-Type", "image/png")
			_, _ = w.Write([]byte(`<a href="/never">not html</a>`))
		default:
			http.NotFound(w, r)
		}
	})}}
	scope := func(u *url.URL) bool { return u.Host == "a.test" || u.Host == "gone.test" }
	res, err := Crawl(context.Background(), Config{Seeds: []string{"http://a.test/", "mailto:x@y"}, Fetcher: f,
		MaxDepth: 2, InScope: scope, Clock: NewFakeClock(t0)})
	if err != nil {
		t.Fatal(err)
	}
	if len(res.Pages) != 2 || res.Pages[1].Links != 0 {
		t.Fatalf("%+v", res.Pages)
	}
	// gone.test fails its robots.txt fetch (no such host): treated as
	// disallow-all, so its page is never fetched.
	if res.Stats.RobotsFetched != 2 || skips(res)["http://gone.test/"] != SkipRobots {
		t.Fatalf("%+v %v", res.Stats, res.Skipped)
	}
}

func TestCrawlFetchErrorIsRecorded(t *testing.T) {
	f := &failingFetcher{inner: siteFetcher(testsite.New())}
	res, err := Crawl(context.Background(), Config{Seeds: []string{"http://site.test/"}, Fetcher: f, MaxDepth: 1, Clock: NewFakeClock(t0)})
	if err != nil {
		t.Fatal(err)
	}
	if p := urls(res)["/about"]; p.Error == "" || res.Stats.Errors != 1 {
		t.Fatalf("%+v", p)
	}
}

type failingFetcher struct{ inner Fetcher }

func (f *failingFetcher) Fetch(ctx context.Context, u string) (*Response, error) {
	if strings.HasSuffix(u, "/about") {
		return nil, errors.New("connection reset")
	}
	return f.inner.Fetch(ctx, u)
}

func TestCrawlNoSeeds(t *testing.T) {
	if _, err := Crawl(context.Background(), Config{Seeds: []string{"mailto:x@y"}, Fetcher: &HandlerFetcher{}}); !errors.Is(err, ErrNoSeeds) {
		t.Fatal(err)
	}
}

func TestCrawlCancelled(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	site := testsite.New()
	res, err := Crawl(ctx, Config{Seeds: []string{"http://site.test/"}, Fetcher: siteFetcher(site), Clock: NewFakeClock(t0)})
	if !errors.Is(err, context.Canceled) || len(res.Pages) != 0 {
		t.Fatal(err)
	}
}

func TestCrawlIsDeterministicWithManyWorkers(t *testing.T) {
	a, _ := crawlSite(t, Config{MaxDepth: 3, Workers: 1})
	for i := 0; i < 5; i++ {
		b, _ := crawlSite(t, Config{MaxDepth: 3, Workers: 8})
		if len(a.Pages) != len(b.Pages) {
			t.Fatal("different page count")
		}
		for j := range a.Pages {
			if a.Pages[j] != b.Pages[j] {
				t.Fatalf("page %d differs: %+v vs %+v", j, a.Pages[j], b.Pages[j])
			}
		}
	}
}

func TestCrawlNearDuplicatesCanBeDisabled(t *testing.T) {
	res, _ := crawlSite(t, Config{MaxDepth: 3, NearDuplicateBits: -1})
	if res.Stats.NearDuplicates != 0 || urls(res)["/blog/post-1-print"].Links == 0 {
		t.Fatalf("%+v", res.Stats)
	}
	_ = time.Second
}
