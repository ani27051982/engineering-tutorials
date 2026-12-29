//go:build regression

// Package regression holds the golden-file tests and the named bug
// regressions for the web-crawler lesson. Run with
//
//	go test -tags regression ./tests/regression/
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/scenarios"
)

// TestGoldenFiles runs every scenario and compares with the committed JSON.
// If a change is intended, run `make golden` and review the diff.
func TestGoldenFiles(t *testing.T) {
	for name, value := range scenarios.All() {
		t.Run(name, func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join("golden", name+".json"))
			if err != nil {
				t.Fatalf("missing golden file (run `make golden`): %v", err)
			}
			var want, got any
			if err := json.Unmarshal(raw, &want); err != nil {
				t.Fatal(err)
			}
			data, _ := json.Marshal(value)
			_ = json.Unmarshal(data, &got)
			if !reflect.DeepEqual(want, got) {
				t.Fatalf("golden mismatch\nwant %s\ngot  %s", raw, data)
			}
		})
	}
}

// site builds an in-process fetcher from path -> HTML for each host.
// Every host gets an empty robots.txt unless the map has "/robots.txt".
func site(hosts map[string]map[string]string) *crawler.HandlerFetcher {
	f := &crawler.HandlerFetcher{Hosts: map[string]http.Handler{}}
	for host, pages := range hosts {
		pages := pages
		f.Hosts[host] = http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if loc, ok := pages["redirect "+r.URL.Path]; ok {
				http.Redirect(w, r, loc, http.StatusMovedPermanently)
				return
			}
			body, ok := pages[r.URL.RequestURI()]
			if !ok {
				body, ok = pages[r.URL.Path]
			}
			if !ok {
				http.NotFound(w, r)
				return
			}
			w.Header().Set("Content-Type", "text/html")
			_, _ = w.Write([]byte(body))
		})
	}
	return f
}

func run(t *testing.T, f crawler.Fetcher, cfg crawler.Config) *crawler.Result {
	t.Helper()
	cfg.Fetcher = f
	cfg.Clock = crawler.NewFakeClock(scenarios.Start)
	res, err := crawler.Crawl(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	return res
}

func fetched(res *crawler.Result) []string {
	var out []string
	for _, p := range res.Pages {
		out = append(out, p.URL)
	}
	return out
}

// Bug: the fragment was kept, so /about and /about#team were two URLs and
// the same page was downloaded twice.
func TestRegression_FragmentLinkDoesNotCauseSecondFetch(t *testing.T) {
	f := site(map[string]map[string]string{"s.test": {
		"/":      `<a href="/about">a</a><a href="/about#team">b</a><a href="#top">c</a>`,
		"/about": `<p>about</p>`,
	}})
	if got := fetched(run(t, f, crawler.Config{Seeds: []string{"http://s.test/"}, MaxDepth: 2})); len(got) != 2 {
		t.Fatalf("fetched %v", got)
	}
}

// Bug: query parameters were compared as written, so ?a=1&b=2, ?b=2&a=1 and
// ?a=1&b=2&utm_source=x became three fetches of one page.
func TestRegression_QueryOrderAndTrackingParamsDoNotDuplicateURL(t *testing.T) {
	f := site(map[string]map[string]string{"s.test": {
		"/":  `<a href="/p?a=1&b=2">1</a><a href="/p?b=2&a=1">2</a><a href="/p?a=1&b=2&utm_source=x">3</a>`,
		"/p": `<p>p</p>`,
	}})
	if got := fetched(run(t, f, crawler.Config{Seeds: []string{"http://s.test/"}, MaxDepth: 1})); len(got) != 2 {
		t.Fatalf("fetched %v", got)
	}
}

// Bug: robots.txt rules were applied first-match-wins, so
// "Disallow: /private/" hid "Allow: /private/press.html" that follows it.
// RFC 9309: the longest matching rule wins.
func TestRegression_RobotsAllowInsideDisallowIsHonoured(t *testing.T) {
	p := crawler.ParseRobots("User-agent: *\nDisallow: /private/\nAllow: /private/press.html\n").For("bot")
	if !p.Allowed("/private/press.html") || p.Allowed("/private/other.html") {
		t.Fatal("longest match must win")
	}
}

// Bug: "Disallow:" with an empty value was read as a prefix that matches
// every path, blocking the whole site that meant to allow everything.
func TestRegression_EmptyDisallowAllowsEverything(t *testing.T) {
	if !crawler.ParseRobots("User-agent: *\nDisallow:\n").For("bot").Allowed("/any/page") {
		t.Fatal("empty Disallow blocked a page")
	}
}

// Bug: a robots.txt that failed with 503 was treated like a missing one
// (allow all), so the crawler hit an overloaded site with every page.
func TestRegression_RobotsServerErrorMeansDisallowAll(t *testing.T) {
	f := &crawler.HandlerFetcher{Hosts: map[string]http.Handler{"s.test": http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/robots.txt" {
			w.WriteHeader(http.StatusServiceUnavailable)
			return
		}
		_, _ = w.Write([]byte("<p>page</p>"))
	})}}
	if res := run(t, f, crawler.Config{Seeds: []string{"http://s.test/"}}); len(res.Pages) != 0 {
		t.Fatalf("fetched %v despite robots.txt 503", fetched(res))
	}
}

// Bug: the user agent "BadBot/2.0" was compared with the robots.txt group
// "BadBot" as a whole string, so the bot fell back to the "*" rules and
// crawled a site that had banned it.
func TestRegression_UserAgentVersionDoesNotEscapeItsGroup(t *testing.T) {
	r := crawler.ParseRobots("User-agent: BadBot\nDisallow: /\n\nUser-agent: *\nAllow: /\n")
	if r.For("BadBot/2.0 (+https://bad.example)").Allowed("/") {
		t.Fatal("versioned user agent escaped its group")
	}
}

// Bug: a URL first seen too deep was added to the seen set before the depth
// check, so when a shorter path to it turned up later it was dropped.
func TestRegression_TooDeepURLCanStillBeReachedByShorterPath(t *testing.T) {
	f := site(map[string]map[string]string{
		"a.test": { // a chain: / -> /b -> /c -> http://b.test/y (depth 3)
			"/": `<a href="/b">to b</a>`, "/b": `<a href="/c">to c</a>`, "/c": `<a href="http://b.test/y">deep link to y</a>`,
		},
		"b.test": { // slow host: its second seed "/" links to /y at depth 1
			"/robots.txt": "User-agent: *\nCrawl-delay: 10\n",
			"/first":      `<p>first</p>`,
			"/":           `<a href="/y">short link to y</a>`,
			"/y":          `<p>page y</p>`,
		},
	})
	res := run(t, f, crawler.Config{Seeds: []string{"http://a.test/", "http://b.test/first", "http://b.test/"}, MaxDepth: 2})
	got := strings.Join(fetched(res), " ")
	if !strings.Contains(got, "http://b.test/y") {
		t.Fatalf("b.test/y was never fetched: %s (skipped %v)", got, res.Skipped)
	}
}

// Bug: a redirect target was not added to the seen set, so a page that
// redirected to /new was followed by a second fetch of /new from a link. The
// other way round, /about was fetched again when /old-about led to it.
func TestRegression_RedirectTargetIsNotFetchedAgain(t *testing.T) {
	f := site(map[string]map[string]string{"s.test": {
		"/":               `<a href="/old">old</a><a href="/other">other</a><a href="/again">again</a>`,
		"redirect /old":   "/new",
		"redirect /again": "/other",
		"/new":            `<p>new</p>`,
		"/other":          `<a href="/new">new</a>`,
	}})
	rec := recorded(f)
	res := run(t, f, crawler.Config{Seeds: []string{"http://s.test/"}, MaxDepth: 3})
	for _, page := range []string{"/new", "/other"} {
		if n := strings.Count(strings.Join(rec.log, " ")+" ", "s.test"+page+" "); n != 1 {
			t.Fatalf("%s was requested %d times: %v", page, n, rec.log)
		}
	}
	if p := res.Pages[3]; p.URL != "http://s.test/again" || p.DuplicateOf != "http://s.test/other" {
		t.Fatalf("%+v", p)
	}
}

// Bug: http://s.test:80/ and http://s.test/ were two hosts to the frontier,
// so the site received two requests at once and the crawl delay was halved.
func TestRegression_DefaultPortDoesNotBypassPoliteness(t *testing.T) {
	f := site(map[string]map[string]string{"s.test": {"/a": "<p>a</p>", "/b": "<p>b</p>"}})
	res := run(t, f, crawler.Config{Seeds: []string{"http://s.test:80/a", "http://s.test/b"}, DefaultDelay: time.Second})
	if len(res.Pages) != 2 || res.Pages[1].AtMs-res.Pages[0].AtMs != 1000 {
		t.Fatalf("%+v", res.Pages)
	}
}

// Bug: the delay was counted from when a request started, so a server that
// took 3 s to answer got its next request immediately after.
func TestRegression_CrawlDelayCountsFromEndOfSlowResponse(t *testing.T) {
	clk := crawler.NewFakeClock(scenarios.Start)
	f := crawler.NewFrontier(clk, time.Second)
	f.Push(crawler.Item{URL: "http://s/1", Host: "s"})
	f.Push(crawler.Item{URL: "http://s/2", Host: "s"})
	f.Pop()
	clk.Advance(3 * time.Second)
	f.Done("s")
	if _, ok := f.Pop(); ok {
		t.Fatal("next request sent without waiting after a slow response")
	}
	if w, _ := f.NextReady(); w != time.Second {
		t.Fatalf("wait %v", w)
	}
}

// Bug: links inside HTML comments and <script> blocks were extracted, so the
// crawler requested drafts and URLs built by JavaScript string literals.
func TestRegression_CommentAndScriptLinksAreNotFollowed(t *testing.T) {
	p := crawler.ParseHTML([]byte(`<!-- <a href="/draft">d</a> --><script>s = "<a href='/js'>"</script><a href="/real">r</a>`))
	if len(p.Links) != 1 || p.Links[0] != "/real" {
		t.Fatalf("links %q", p.Links)
	}
}

// Bug: without a depth limit, the calendar's endless "next month" link kept
// the crawler busy forever on one site.
func TestRegression_CalendarTrapIsBoundedByDepth(t *testing.T) {
	res := scenarios.CrawlSite(crawler.Config{MaxDepth: 6})
	months := 0
	for _, u := range fetched(res) {
		if strings.Contains(u, "/calendar") {
			months++
		}
	}
	if months != 6 {
		t.Fatalf("fetched %d calendar months with MaxDepth 6, want 6", months)
	}
}

// Bug: near-duplicate lookup compared only fingerprints that were identical
// in the first 16 bits, so a print version whose differing bits all fell in
// that band was missed. Banding works because ANY one of the K+1 bands
// matches; all of them must be indexed.
func TestRegression_NearDuplicateFoundWhenFirstBandDiffers(t *testing.T) {
	x := crawler.NewNearDupIndex(3)
	x.Add("original", 0xABCD_EF01_2345_6789)
	if id, d, ok := x.Find(0xABCD_EF01_2345_6789 ^ 0b111); !ok || id != "original" || d != 3 {
		t.Fatalf("missed: %q %d %v", id, d, ok)
	}
}
