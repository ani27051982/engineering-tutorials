// Unit tests for crawler.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"testing"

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
	if p := got["/old-about"]; p.Status != 301 || p.RedirectedTo != "http://site.test/about" || p.DuplicateOf == "" {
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
	requested := map[string]bool{}
	for _, p := range site.Paths() {
		if requested[p] {
			t.Errorf("%s was requested twice", p)
		}
		requested[p] = true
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
}

// A chain /r0 -> /r1 -> ... is followed for MaxRedirects hops, each hop a
// request of its own after the crawl delay. A loop ends at the seen set.
func TestCrawlRedirectChainAndLoop(t *testing.T) {
	h := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var n int
		switch _, err := fmt.Sscanf(r.URL.Path, "/r%d", &n); {
		case err == nil:
			http.Redirect(w, r, fmt.Sprintf("/r%d", n+1), http.StatusFound)
		case r.URL.Path == "/a":
			http.Redirect(w, r, "/b", http.StatusFound)
		case r.URL.Path == "/b":
			http.Redirect(w, r, "/a", http.StatusFound)
		case r.URL.Path == "/self":
			http.Redirect(w, r, "/self", http.StatusFound)
		case r.URL.Path == "/mail":
			http.Redirect(w, r, "mailto:x@site.test", http.StatusFound)
		default:
			http.NotFound(w, r)
		}
	})
	crawl := func(seed string) *Result {
		res, err := Crawl(context.Background(), Config{Seeds: []string{"http://site.test" + seed}, Fetcher: siteFetcher(h), Clock: NewFakeClock(t0)})
		if err != nil {
			t.Fatal(err)
		}
		return res
	}
	chain := crawl("/r0")
	if len(chain.Pages) != MaxRedirects+1 || chain.Stats.Errors != 1 || chain.Stats.LeftInFrontier != 0 {
		t.Fatalf("%+v", chain)
	}
	for i, p := range chain.Pages {
		if p.Depth != 0 || p.AtMs != int64(i)*1000 || p.RedirectedTo != fmt.Sprintf("http://site.test/r%d", i+1) {
			t.Errorf("hop %d: %+v", i, p)
		}
	}
	if last := chain.Pages[MaxRedirects]; last.Error != ErrTooManyRedirects.Error() {
		t.Errorf("last hop: %+v", last)
	}
	loop := crawl("/a")
	if len(loop.Pages) != 2 || loop.Pages[1].DuplicateOf != "http://site.test/a" {
		t.Errorf("loop: %+v", loop.Pages)
	}
	if self := crawl("/self"); len(self.Pages) != 1 || self.Pages[0].Error == "" || self.Stats.Errors != 1 {
		t.Errorf("self: %+v", self)
	}
	if mail := crawl("/mail"); len(mail.Pages) != 1 || mail.Pages[0].Status != 302 || mail.Pages[0].RedirectedTo != "" {
		t.Errorf("mailto: %+v", mail)
	}
}

// robots.txt is the exception: its redirects are followed on the spot, also
// to another host, and the rules found count for the host that was asked.
func TestCrawlFollowsRobotsRedirects(t *testing.T) {
	for target, wantPages := range map[string]int{
		"http://www.site.test/robots.txt": 0, // it says Disallow: /
		"/robots.txt":                     0, // a loop: unreachable, so disallow all
		"mailto:x@site.test":              0,
		"/moved":                          1, // a 404: no rules
	} {
		f := siteFetcher(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch r.URL.Path {
			case "/robots.txt":
				http.Redirect(w, r, target, http.StatusMovedPermanently)
			case "/":
				_, _ = w.Write([]byte("<p>hi</p>"))
			default:
				http.NotFound(w, r)
			}
		}))
		f.Hosts["www.site.test"] = http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
			_, _ = w.Write([]byte("User-agent: *\nDisallow: /\n"))
		})
		res, err := Crawl(context.Background(), Config{Seeds: []string{"http://site.test/"}, Fetcher: f, Clock: NewFakeClock(t0)})
		if err != nil || len(res.Pages) != wantPages {
			t.Errorf("robots.txt -> %s: %d pages, want %d (%v)", target, len(res.Pages), wantPages, err)
		}
	}
}

// followingFetcher is a Fetcher that breaks the contract and follows a
// redirect by itself.
type followingFetcher struct{ inner Fetcher }

func (f followingFetcher) Fetch(ctx context.Context, u string) (*Response, error) {
	r, err := f.inner.Fetch(ctx, u)
	if err == nil && r.Location != "" {
		return f.inner.Fetch(ctx, r.Location)
	}
	return r, err
}

func TestCrawlDoesNotTrustAFetcherThatFollowsRedirects(t *testing.T) {
	res, err := Crawl(context.Background(), Config{Seeds: []string{"http://site.test/old"}, Clock: NewFakeClock(t0),
		Fetcher: followingFetcher{siteFetcher(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			switch r.URL.Path {
			case "/robots.txt":
				_, _ = w.Write([]byte("User-agent: *\nDisallow: /secret\n"))
			case "/old":
				http.Redirect(w, r, "/secret", http.StatusFound)
			default:
				w.Header().Set("Content-Type", "text/html")
				_, _ = w.Write([]byte("<title>secret</title>"))
			}
		}))}})
	if err != nil || len(res.Pages) != 1 || res.Pages[0].Title != "" || skips(res)["/secret"] != SkipRobots {
		t.Fatalf("%+v %v", res, err)
	}
}

// With the trap guard on, a link loses its session id, but the target of a
// redirect keeps it: that is where the server serves the page.
func TestCrawlFollowsARedirectThatAddsASessionID(t *testing.T) {
	f := siteFetcher(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch {
		case r.URL.Path == "/robots.txt":
			http.NotFound(w, r)
		case !strings.Contains(r.URL.Path, ";"):
			http.Redirect(w, r, r.URL.Path+";jsessionid=A1", http.StatusFound)
		default:
			_, _ = w.Write([]byte(`<p>` + r.URL.Path + `</p><a href="/shop;jsessionid=A1">shop</a>`))
		}
	}))
	res, err := Crawl(context.Background(), Config{Seeds: []string{"http://site.test/"}, Fetcher: f, MaxDepth: 5,
		Clock: NewFakeClock(t0), Traps: &TrapConfig{}})
	if err != nil {
		t.Fatal(err)
	}
	if got := urls(res); len(got) != 4 || got["/shop;jsessionid=A1"].Status != 200 {
		t.Fatalf("%+v", res.Pages)
	}
}

// A timeout or refused connection (status 0) counts like a 503: the host's
// delay doubles and the URL is tried again.
func TestCrawlRetriesAFetchErrorWithBackOff(t *testing.T) {
	calls := 0
	f := fetcherFunc(func(ctx context.Context, u string) (*Response, error) {
		if strings.HasSuffix(u, "/robots.txt") {
			return &Response{URL: u, Status: 404}, nil
		}
		if calls++; calls <= 2 {
			return nil, errors.New("i/o timeout")
		}
		return &Response{URL: u, Status: 200, Body: []byte("<p>back</p>")}, nil
	})
	res, err := Crawl(context.Background(), Config{Seeds: []string{"http://site.test/"}, Fetcher: f,
		Clock: NewFakeClock(t0), Politeness: &PolitenessConfig{}})
	if err != nil || len(res.Pages) != 3 || res.Stats.Retried != 2 || res.Stats.Errors != 2 {
		t.Fatalf("%+v %v", res, err)
	}
	// 2 s after the first error, 4 s after the second.
	if res.Pages[1].AtMs != 2000 || res.Pages[2].AtMs != 6000 || res.Pages[2].Status != 200 {
		t.Fatalf("%+v", res.Pages)
	}
}

type fetcherFunc func(ctx context.Context, u string) (*Response, error)

func (f fetcherFunc) Fetch(ctx context.Context, u string) (*Response, error) { return f(ctx, u) }
