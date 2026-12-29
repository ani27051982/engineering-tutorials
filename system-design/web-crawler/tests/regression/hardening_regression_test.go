//go:build regression

// Named regressions for the rules a hostile, broken or unlucky site once
// slipped past: redirects around robots.txt, delays that overflowed, pages
// that took minutes to parse, robots.txt files in an unusual encoding, and
// hosts or their pauses lost when the last owner died.
//
// Author: Animesh Kumar Dubey
package regression

import (
	"context"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"reflect"
	"runtime"
	"strings"
	"sync"
	"testing"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/scenarios"
)

// recorder logs every request the hosts of a HandlerFetcher receive, with the
// crawl's clock.
type recorder struct {
	mu  sync.Mutex
	clk *crawler.FakeClock
	log []string // "ms host/path"
}

func (r *recorder) wrap(h http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, req *http.Request) {
		r.mu.Lock()
		r.log = append(r.log, fmt.Sprintf("%d %s%s", r.clk.Now().Sub(scenarios.Start).Milliseconds(), req.Host, req.URL.RequestURI()))
		r.mu.Unlock()
		h.ServeHTTP(w, req)
	})
}

func recorded(f *crawler.HandlerFetcher) *recorder {
	r := &recorder{clk: crawler.NewFakeClock(scenarios.Start)}
	for host, h := range f.Hosts {
		f.Hosts[host] = r.wrap(h)
	}
	return r
}

func reasons(res *crawler.Result) map[string]string {
	out := map[string]string{}
	for _, s := range res.Skipped {
		out[s.URL] = s.Reason
	}
	return out
}

// Bug: the fetcher followed redirects by itself, so a page could send the
// crawler to a path robots.txt forbids or to a host outside the scope (an
// internal address, say), at once and without the crawl delay.
func TestRegression_RedirectSkippedScopeRobotsAndCrawlDelay(t *testing.T) {
	f := site(map[string]map[string]string{
		"s.test": {
			"/robots.txt":   "User-agent: *\nDisallow: /private/\nCrawl-delay: 10\n",
			"/":             `<a href="/go1">1</a><a href="/go2">2</a><a href="/go3">3</a>`,
			"redirect /go1": "/private/secret", "redirect /go2": "http://intranet.test/admin", "redirect /go3": "/open",
			"/private/secret": `<p>secret</p>`, "/open": `<p>open</p>`,
		},
		"intranet.test": {"/admin": `<p>admin</p>`},
	})
	rec := recorded(f)
	res, err := crawler.Crawl(context.Background(), crawler.Config{Seeds: []string{"http://s.test/"}, Fetcher: f, MaxDepth: 1, Clock: rec.clk})
	if err != nil {
		t.Fatal(err)
	}
	want := []string{"0 s.test/robots.txt", "0 s.test/", "10000 s.test/go1", "20000 s.test/go2", "30000 s.test/go3", "40000 s.test/open"}
	if !reflect.DeepEqual(rec.log, want) {
		t.Fatalf("the hosts saw\n%q\nwant\n%q", rec.log, want)
	}
	why := reasons(res)
	if why["http://s.test/private/secret"] != crawler.SkipRobots || why["http://intranet.test/admin"] != crawler.SkipOutOfScope {
		t.Fatalf("skipped %v", why)
	}
}

// Bug: /old was redirected to /new, which answered 503. The retry got a good
// page, but /new was in the seen set since the first try, so the page was
// taken for a copy of itself and its links were lost.
func TestRegression_RedirectTargetRetriedAfter503WasTakenForACopy(t *testing.T) {
	calls := 0
	f := &crawler.HandlerFetcher{Hosts: map[string]http.Handler{"s.test": http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "text/html")
		switch r.URL.Path {
		case "/":
			_, _ = w.Write([]byte(`<a href="/old">old</a>`))
		case "/old":
			http.Redirect(w, r, "/new", http.StatusMovedPermanently)
		case "/new":
			if calls++; calls == 1 {
				w.WriteHeader(http.StatusServiceUnavailable)
				return
			}
			_, _ = w.Write([]byte(`<p>new</p><a href="/child">child</a>`))
		case "/child":
			_, _ = w.Write([]byte(`<p>child</p>`))
		default:
			http.NotFound(w, r)
		}
	})}}
	res := run(t, f, crawler.Config{Seeds: []string{"http://s.test/"}, MaxDepth: 3, Politeness: &crawler.PolitenessConfig{}})
	if got := strings.Join(fetched(res), " "); !strings.Contains(got, "/child") {
		t.Fatalf("/child was never fetched: %s", got)
	}
}

// Bug: the back-off doubled without end. After 34 failures in a row the delay
// no longer fitted in a Duration, turned negative and the crawler sent its
// requests to the struggling host with no wait at all.
func TestRegression_LongOutageOverflowedTheBackOff(t *testing.T) {
	p := crawler.NewPoliteness(crawler.PolitenessConfig{})
	now := scenarios.Start
	for i := 1; i <= 100; i++ {
		next := p.Observe("down.test", now, 50*time.Millisecond, 503, 0)
		if wait := next.Sub(now); i >= 6 && wait != time.Minute {
			t.Fatalf("after %d failures the next request goes out in %v, want the 1 min cap", i, wait)
		}
		now = next
	}
	for i := 0; i < 7; i++ {
		now = p.Observe("down.test", now, 50*time.Millisecond, 200, 0)
	}
	if d := p.Delay("down.test"); d != time.Second {
		t.Fatalf("7 good answers after the outage the delay is still %v", d)
	}
}

// Bug: a 500, 502 or 504 counted as a success, so a server that was breaking
// down got faster and faster requests.
func TestRegression_ServerErrorHalvedTheBackOff(t *testing.T) {
	p := crawler.NewPoliteness(crawler.PolitenessConfig{})
	for _, status := range []int{503, 503, 503, 500, 502, 504} {
		p.Observe("s.test", scenarios.Start, 50*time.Millisecond, status, 0)
	}
	if d := p.Delay("s.test"); d != 8*time.Second {
		t.Fatalf("delay %v after three 503s and three other 5xx, want 8 s", d)
	}
}

// Bug: a Crawl-delay or Retry-After too large for a Duration turned into a
// negative or tiny one: the host that asked for the longest pause got none.
func TestRegression_HugeCrawlDelayOrRetryAfterBecameNoDelay(t *testing.T) {
	for _, v := range []string{"9999999999", "inf", "1e300", "86400"} {
		d, ok := crawler.ParseRobots("User-agent: *\nCrawl-delay: " + v + "\n").For("bot").CrawlDelay()
		if !ok || d != 24*time.Hour {
			t.Errorf("Crawl-delay: %s gives %v, want the 24 h cap", v, d)
		}
	}
	if _, ok := crawler.ParseRobots("User-agent: *\nCrawl-delay: nan\n").For("bot").CrawlDelay(); ok {
		t.Error("Crawl-delay: nan is not a delay")
	}
	for _, v := range []string{"9999999999", "18446744074", "99999999999999999999"} {
		p := crawler.NewPoliteness(crawler.PolitenessConfig{})
		next := p.Observe("s.test", scenarios.Start, time.Millisecond, 429, crawler.ParseRetryAfter(v, scenarios.Start))
		if wait := next.Sub(scenarios.Start); wait != time.Hour {
			t.Errorf("Retry-After: %s pauses the host for %v, want the 1 h cap", v, wait)
		}
	}
}

// Bug: every <script> lower-cased and every piece of a <title> copied the
// rest of the page, so one page under the 1 MiB cap kept a worker, and with
// it the whole crawl, busy for more than a minute. The bytes allocated show
// the copies without a stopwatch.
func TestRegression_ScriptAndTitleParsingWasQuadratic(t *testing.T) {
	for name, page := range map[string]string{
		"script": strings.Repeat("<SCRIPT></SCRIPT>", 8<<10),
		"title":  "<title>" + strings.Repeat("some words<b>", 10<<10),
	} {
		var before, after runtime.MemStats
		runtime.ReadMemStats(&before)
		crawler.ParseHTML([]byte(page))
		runtime.ReadMemStats(&after)
		if used := after.TotalAlloc - before.TotalAlloc; used > 100*uint64(len(page)) {
			t.Errorf("%s: parsing %d KiB allocated %d KiB", name, len(page)>>10, used>>10)
		}
	}
}

// Bug: the end of a script was searched in a lower-cased copy, whose length
// can differ, and the position was used in the original: text and links after
// the script were lost, or links inside it were followed.
func TestRegression_ScriptEndFoundAtTheWrongPlace(t *testing.T) {
	latin1 := "<script>'" + strings.Repeat("\xe9", 40) + `'</script><a href="/one">1</a><a href="/two">2</a>`
	if got := crawler.ParseHTML([]byte(latin1)).Links; !reflect.DeepEqual(got, []string{"/one", "/two"}) {
		t.Errorf("after a script with Latin-1 bytes: links %q", got)
	}
	dotted := "<script>'" + strings.Repeat("\u0130", 60) + `'; s = "<a href='/js'>"</SCRIPT><a href="/real">r</a>`
	if got := crawler.ParseHTML([]byte(dotted)).Links; !reflect.DeepEqual(got, []string{"/real"}) {
		t.Errorf("after a script with a letter that shrinks in lower case: links %q", got)
	}
}

// Bug: Ctrl-C during a crawl delay was only noticed when the delay was over,
// which can be hours.
func TestRegression_CancelWaitedOutTheCrawlDelay(t *testing.T) {
	f := site(map[string]map[string]string{"s.test": {
		"/robots.txt": "User-agent: *\nCrawl-delay: 3600\n", "/": `<a href="/a">a</a>`, "/a": "a"}})
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	m := crawler.NewCrawlMetrics()
	type outcome struct {
		res *crawler.Result
		err error
	}
	done := make(chan outcome, 1)
	go func() {
		res, err := crawler.Crawl(ctx, crawler.Config{Seeds: []string{"http://s.test/"}, Fetcher: f, MaxDepth: 1, Metrics: m})
		done <- outcome{res, err}
	}()
	// Wait until the first page has been handled: /a is queued behind the
	// one hour delay.
	for !strings.Contains(m.Registry.String(), "crawler_frontier_urls 1\n") {
		time.Sleep(time.Millisecond)
	}
	cancel()
	select {
	case o := <-done:
		if !errors.Is(o.err, context.Canceled) || len(o.res.Pages) != 1 {
			t.Fatalf("err %v, pages %v", o.err, fetched(o.res))
		}
		// And the queued URL is reported as cancelled, not as cut off by a
		// page limit that was never reached.
		if why := reasons(o.res)["http://s.test/a"]; why != "cancelled" {
			t.Fatalf("/a skipped as %q", why)
		}
	case <-time.After(20 * time.Second):
		t.Fatal("Crawl still sleeps 20 s after the cancel")
	}
}

// Bug: a robots.txt fetch that failed only because the crawl was cancelled
// was reported as "robots": the site forbids the page.
func TestRegression_CancelledRobotsFetchWasReportedAsDisallowed(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	f := &crawler.HandlerFetcher{Hosts: map[string]http.Handler{"a.test": http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/robots.txt" {
			http.NotFound(w, r)
			return
		}
		cancel() // while the first page is being fetched
		_, _ = w.Write([]byte(`<a href="http://b.test/x">b</a>`))
	}), "b.test": http.NotFoundHandler()}}
	res, err := crawler.Crawl(ctx, crawler.Config{Seeds: []string{"http://a.test/"}, Fetcher: f, MaxDepth: 1,
		Clock: crawler.NewFakeClock(scenarios.Start), InScope: func(*url.URL) bool { return true }})
	if !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
	if why := reasons(res)["http://b.test/x"]; why != "cancelled" {
		t.Fatalf("b.test/x skipped as %q", why)
	}
}

// Bug: rules were compared byte by byte with the normalised URL, so a rule
// written with another percent-encoding never matched (RFC 9309, 2.2.2).
func TestRegression_RobotsRuleInAnotherEncodingWasIgnored(t *testing.T) {
	for rule, page := range map[string]string{
		"/%7Ejoe/":      "http://s.test/~joe/x",
		"/caf\u00e9/":   "http://s.test/caf\u00e9/x",
		"/caf%c3%a9/":   "http://s.test/caf%C3%A9/x",
		"/search?q=a b": "http://s.test/search?q=a%20b",
	} {
		n, err := crawler.Normalize(page, nil)
		if err != nil {
			t.Fatal(err)
		}
		path := strings.TrimPrefix(n, "http://s.test")
		if crawler.ParseRobots("User-agent: *\nDisallow: " + rule).For("bot").Allowed(path) {
			t.Errorf("Disallow: %s does not stop %s", rule, path)
		}
	}
}

// Bug: a byte order mark hid the first User-agent line, files with CR line
// ends were one long line, and a Sitemap line between two User-agent lines
// split their group: each time the rules were lost and everything allowed.
func TestRegression_RobotsFileFormatLostTheRules(t *testing.T) {
	for _, text := range []string{
		"\ufeffUser-agent: *\nDisallow: /",
		"User-agent: *\rDisallow: /",
		"User-agent: *\r\nDisallow: /\r\n",
		"User-agent: bot\nSitemap: http://s.test/map.xml\nUser-agent: other\nDisallow: /",
	} {
		if crawler.ParseRobots(text).For("bot").Allowed("/x") {
			t.Errorf("%q allows /x", text)
		}
	}
}

// Bug: only the text was compared, but a copy's links were dropped with it.
// Two galleries without text, or two list pages that differ in the page
// number, count as copies, so the pages behind the second were never found.
func TestRegression_LinksOfACopyWereDropped(t *testing.T) {
	words := strings.Repeat("the same long introduction stands on every list page of this shop ", 6)
	pages := map[string]string{"/": `<a href="/gallery1">1</a><a href="/gallery2">2</a><a href="/list-1">list</a>`,
		"/gallery1": `<a href="/cat"><img></a>`, "/gallery2": `<a href="/dog"><img></a>`, "/cat": "a cat", "/dog": "one dog"}
	for i := 1; i <= 10; i++ {
		pages[fmt.Sprintf("/list-%d", i)] = fmt.Sprintf(`<p>%s page %d</p><a href="/item-%d"></a><a href="/list-%d"></a>`, words, i, i, i+1)
		pages[fmt.Sprintf("/item-%d", i)] = fmt.Sprintf("<p>article number %d</p>", i*7919)
	}
	res := run(t, site(map[string]map[string]string{"s.test": pages}), crawler.Config{Seeds: []string{"http://s.test/"}, MaxDepth: 20})
	got := " " + strings.Join(fetched(res), " ") + " "
	for _, want := range []string{"/dog", "/list-10", "/item-10"} {
		if !strings.Contains(got, "http://s.test"+want+" ") {
			t.Errorf("%s was never fetched", want)
		}
	}
	if res.Stats.Duplicates == 0 || res.Stats.NearDuplicates == 0 {
		t.Errorf("the copies should still be reported: %+v", res.Stats)
	}
}

// Bug: a space in a link's query stayed in the URL. The request line then had
// four parts, the server answered 400 and its handler never saw the page.
func TestRegression_SpaceInQueryBrokeTheRequestLine(t *testing.T) {
	var query string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		query = r.URL.Query().Get("q")
	}))
	defer srv.Close()
	u, err := crawler.Normalize(srv.URL+"/search?q=web crawl\u00e9r", nil)
	if err != nil {
		t.Fatal(err)
	}
	same, _ := crawler.Normalize(srv.URL+"/search?q=web%20crawl%c3%a9r", nil)
	resp, err := (&crawler.HTTPFetcher{}).Fetch(context.Background(), u)
	if err != nil || resp.Status != 200 || query != "web crawl\u00e9r" || u != same {
		t.Fatalf("%s: %+v %v, the handler saw %q", u, resp, err, query)
	}
}

// Bug: removing "." and ".." also joined double slashes, but only in URLs
// that had a dot segment, so one page had two names and another page's name
// changed.
func TestRegression_DotSegmentsJoinedDoubleSlashes(t *testing.T) {
	for in, want := range map[string]string{
		"http://s.test/a//b/./c":        "http://s.test/a//b/c",
		"http://s.test/a//.well-known/": "http://s.test/a//.well-known/",
		"http://s.test/a/b/..":          "http://s.test/a/",
		"http://s.test/../../x/.":       "http://s.test/x/",
		"http://s.test/..":              "http://s.test/",
	} {
		if got, err := crawler.Normalize(in, nil); err != nil || got != want {
			t.Errorf("%s -> %s, want %s (%v)", in, got, want, err)
		}
	}
}

// Bug: stripping ;jsessionid= cut everything after the first semicolon, the
// segments that follow too, and turned an escaped slash into a real one, so
// the crawler fetched another page. In the last case ".." was left behind, and
// robots.txt was asked about /pub/../private/x instead of /private/x.
func TestRegression_SessionIDStrippingChangedThePage(t *testing.T) {
	g := crawler.NewTrapGuard(crawler.TrapConfig{})
	for in, want := range map[string]string{
		"http://s.test/shop;jsessionid=A1/item/5": "http://s.test/shop/item/5",
		"http://s.test/a%2Fb;jsessionid=1":        "http://s.test/a%2Fb",
		"http://s.test/p;v=1;jsessionid=A":        "http://s.test/p;v=1",
		"http://s.test/p;v=1":                     "http://s.test/p;v=1",
		"http://s.test/;jsessionid=A?sid=1&x=2":   "http://s.test/?x=2",
		"http://s.test/pub/..;sid=1/private/x":    "http://s.test/private/x",
	} {
		if got := g.Clean(in); got != want {
			t.Errorf("%s -> %s, want %s", in, got, want)
		}
	}
}

// Bug: the status server used the client's method as a metric label, so every
// new method (any word is one) added a series that is kept for ever.
func TestRegression_UnknownMethodsAddedMetricSeries(t *testing.T) {
	m := crawler.NewCrawlMetrics()
	s := crawler.NewStatusServer(m, nil)
	for i := 0; i < 300; i++ {
		s.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(fmt.Sprintf("M%d", i), "/metrics", nil))
		s.ServeHTTP(httptest.NewRecorder(), httptest.NewRequest(http.MethodGet, fmt.Sprintf("/x%d", i), nil))
	}
	if n := strings.Count(m.Registry.String(), "\ncrawler_status_http_requests_total{"); n != 2 {
		t.Fatalf("300 methods and 300 paths made %d series, want 2", n)
	}
}

type blockedWriter struct {
	http.ResponseWriter
	writing chan struct{}
	resume  chan struct{}
	once    sync.Once
}

func (b *blockedWriter) Write(p []byte) (int, error) {
	b.once.Do(func() { close(b.writing); <-b.resume })
	return b.ResponseWriter.Write(p)
}

// Bug: /metrics was written to the client while a counter's lock was held, so
// a client that stopped reading stopped the crawl at its next page.
func TestRegression_SlowMetricsReaderStoppedTheCounters(t *testing.T) {
	m := crawler.NewCrawlMetrics()
	s := crawler.NewStatusServer(m, nil)
	w := &blockedWriter{ResponseWriter: httptest.NewRecorder(), writing: make(chan struct{}), resume: make(chan struct{})}
	served := make(chan struct{})
	go func() {
		defer close(served)
		s.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/metrics", nil))
	}()
	<-w.writing // the client reads nothing from here on
	counted := make(chan struct{})
	go func() {
		defer close(counted)
		for _, c := range []*crawler.CounterVec{m.Fetches, m.RobotsFetches, m.Skipped, m.Duplicates, m.Bytes, m.Retries} {
			c.Inc("x")
		}
	}()
	select {
	case <-counted:
	case <-time.After(10 * time.Second):
		t.Error("a counter waits for the client of /metrics")
	}
	close(w.resume)
	<-served
	<-counted
}

// Bug: after a crawl that MaxPages stopped, the frontier gauge kept the
// number of URLs left over, as if they were still waiting.
func TestRegression_FrontierGaugeStayedUpAfterThePageLimit(t *testing.T) {
	m := crawler.NewCrawlMetrics()
	res := scenarios.CrawlSite(crawler.Config{MaxDepth: 3, MaxPages: 5, Metrics: m})
	if res.Stats.LeftInFrontier == 0 || !strings.Contains(m.Registry.String(), "\ncrawler_frontier_urls 0\n") {
		t.Fatalf("left %d, metrics:\n%s", res.Stats.LeftInFrontier, m.Registry.String())
	}
}

// --- the cluster -------------------------------------------------------

// drain lets node fetch everything it may in the two hours after from, and
// returns the URLs and the time of the first fetch.
func drain(t *testing.T, c *crawler.Cluster, node string, from time.Time) (urls map[string]int, first time.Time) {
	t.Helper()
	urls = map[string]int{}
	for at := from; at.Before(from.Add(2 * time.Hour)); at = at.Add(time.Second) {
		c.Heartbeat(node, at)
		if l, ok := c.Next(node, at); ok {
			if first.IsZero() {
				first = at
			}
			urls[l.Item.URL]++
			if err := c.Complete(l, crawler.Outcome{Status: 200}, at); err != nil {
				t.Fatal(err)
			}
		}
	}
	return urls, first
}

// Bug: when the last live node died nobody could take its hosts, and a node
// that joined later skipped them, so every pending URL was stuck for ever.
func TestRegression_LastNodeDiedAndItsURLsWereStuck(t *testing.T) {
	for _, joiner := range []string{"n1", "n2"} { // the same machine restarted, or a new one
		c := cluster(t, "n1")
		now := scenarios.Start
		c.Seed([]string{"http://a.test/1", "http://a.test/2", "http://b.test/1"}, now)
		if _, ok := c.Next("n1", now); !ok {
			t.Fatal("no lease")
		}
		c.Crash("n1")
		if err := c.RemoveNode("n1", now.Add(5*time.Second)); err == nil {
			t.Fatal("RemoveNode should say that no node is left")
		}
		c.Seed([]string{"http://new.test/", "http://a.test/1"}, now.Add(6*time.Second)) // found while everything was down
		if err := c.Join(joiner, now.Add(time.Minute)); err != nil {
			t.Fatal(err)
		}
		if pending, held := c.Audit(); pending != 4 || held != 4 {
			t.Fatalf("%s: pending %d, held %d, want 4 and 4", joiner, pending, held)
		}
		if got, _ := drain(t, c, joiner, now.Add(time.Minute)); len(got) != 4 || got["http://a.test/1"] != 1 {
			t.Fatalf("%s fetched %v", joiner, got)
		}
	}
}

// Bug: a host's Retry-After was only in its owner's memory. After a crash the
// new owner contacted a host that had asked for half an hour within seconds.
func TestRegression_RetryAfterForgottenWhenNodeDied(t *testing.T) {
	c := cluster(t, "n1", "n2")
	now := scenarios.Start
	c.Seed([]string{"http://a.test/1"}, now)
	owner := c.Owner("a.test")
	l, _ := c.Next(owner, now)
	if err := c.Complete(l, crawler.Outcome{Status: 429, RetryAfter: 30 * time.Minute}, now.Add(time.Second)); err != nil {
		t.Fatal(err)
	}
	c.Crash(owner)
	if err := c.RemoveNode(owner, now.Add(5*time.Second)); err != nil {
		t.Fatal(err)
	}
	if _, first := drain(t, c, c.Owner("a.test"), now.Add(5*time.Second)); first.Sub(now) < 30*time.Minute {
		t.Fatalf("the new owner contacted the host after %v", first.Sub(now))
	}
}

// Bug: a node that had been declared dead went on leasing URLs until its own
// lease ran out, next to the new owner of its hosts.
func TestRegression_RemovedNodeWentOnLeasing(t *testing.T) {
	c := cluster(t, "n1", "n2")
	now := scenarios.Start
	c.Seed([]string{"http://a.test/1", "http://a.test/2"}, now)
	old := c.Owner("a.test")
	if err := c.RemoveNode(old, now.Add(time.Second)); err != nil { // its lease lasts until 3 s
		t.Fatal(err)
	}
	if l, ok := c.Next(old, now.Add(1500*time.Millisecond)); ok {
		t.Fatalf("the removed node leased %s, which %s now owns", l.Item.URL, c.Owner("a.test"))
	}
}

// Bug: a crashed node's result was still recorded, although its memory (and
// the page) was gone.
func TestRegression_CrashedNodeCompletedAFetch(t *testing.T) {
	c := cluster(t, "n1", "n2")
	c.Seed([]string{"http://a.test/1"}, scenarios.Start)
	owner := c.Owner("a.test")
	l, _ := c.Next(owner, scenarios.Start)
	c.Crash(owner)
	if err := c.Complete(l, crawler.Outcome{Status: 200}, scenarios.Start.Add(time.Second)); err == nil || c.Stats().Committed != 0 {
		t.Fatalf("err %v, committed %d", err, c.Stats().Committed)
	}
}

// Bug: a URL given up after MaxAttempts kept its count, so a later revisit
// got one try instead of three.
func TestRegression_RevisitAfterGivingUpGotOneTry(t *testing.T) {
	c := cluster(t, "n1")
	now := scenarios.Start
	c.Seed([]string{"http://a.test/1"}, now)
	tries := func() int {
		n := 0
		for end := now.Add(10 * time.Minute); now.Before(end); now = now.Add(time.Second) {
			c.Heartbeat("n1", now)
			if l, ok := c.Next("n1", now); ok {
				n++
				_ = c.Complete(l, crawler.Outcome{Status: 503}, now)
			}
		}
		return n
	}
	first := tries()
	if !c.Revisit("http://a.test/1", 0, now) {
		t.Fatal("revisit refused")
	}
	if second := tries(); first != 3 || second != 3 {
		t.Fatalf("tried %d times, then %d times, want 3 and 3", first, second)
	}
}

// Bug: the trap guard's counts stayed with the old owner, so every move gave
// a calendar a whole new cap.
func TestRegression_PatternCapStartedAgainAfterAMove(t *testing.T) {
	c := crawler.NewCluster(crawler.ClusterConfig{Nodes: []string{"n1"}, ExpectedURLs: 1000, Seed: 1,
		Traps: &crawler.TrapConfig{MaxPerPattern: 5}}, scenarios.Start)
	now, month := scenarios.Start, 0
	seed := func() {
		var urls []string
		for i := 0; i < 20; i++ {
			month++
			urls = append(urls, fmt.Sprintf("http://cal.test/calendar?month=%d", month))
		}
		c.Seed(urls, now)
	}
	seed()
	// Join nodes until the host moves, then crash its new owner.
	for i := 2; c.Owner("cal.test") == "n1"; i++ {
		if err := c.Join(fmt.Sprintf("n%d", i), now); err != nil {
			t.Fatal(err)
		}
	}
	seed()
	owner := c.Owner("cal.test")
	c.Crash(owner)
	if err := c.RemoveNode(owner, now); err != nil {
		t.Fatal(err)
	}
	seed()
	if n := c.Stats().Accepted; n != 5 {
		t.Fatalf("accepted %d months on three owners, the cap is 5", n)
	}
}

// Bug: a host first linked to while its owner was down was taken over as if
// its robots.txt had been read, so its Crawl-delay was never applied.
func TestRegression_HostFoundDuringACrashSkippedRobots(t *testing.T) {
	asked := 0
	c := crawler.NewCluster(crawler.ClusterConfig{Nodes: []string{"n1", "n2"}, ExpectedURLs: 100, Seed: 1,
		RobotsDelay: func(string) (time.Duration, bool) { asked++; return 20 * time.Second, true }}, scenarios.Start)
	owner := c.Owner("new.test")
	c.Crash(owner)
	c.Seed([]string{"http://new.test/1", "http://new.test/2"}, scenarios.Start)
	if err := c.RemoveNode(owner, scenarios.Start.Add(5*time.Second)); err != nil {
		t.Fatal(err)
	}
	if asked != 1 || c.Stats().RobotsFetches != 1 {
		t.Fatalf("robots.txt asked for %d times (%+v), want once", asked, c.Stats())
	}
}
