// The real-HTTP half of make load-test: several sites on loopback ports
// chosen by the OS (each port is a separate host to the crawler), crawled
// by the real Crawl with the real HTTPFetcher, the system clock and a 1 ms
// crawl delay. It prints speed numbers but checks only correctness: every
// page fetched exactly once, never two requests in flight to one host, no
// errors, and the crawler's own /metrics add up. Speed depends on the
// machine, so it is never asserted.
//
// Author: Animesh Kumar Dubey
package sim

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"sort"
	"strings"
	"sync"
	"time"

	crawler "tutorials/system-design/web-crawler"
)

// HTTPResult is what the real run measured.
type HTTPResult struct {
	Hosts, PagesPerHost, Workers int
	Pages                        int // hosts x pages per host
	Requests                     int // page requests the sites received
	RobotsRequests               int
	Fetched                      int // the crawl's own count
	Errors                       int // fetches that did not return 200
	Elapsed                      time.Duration
	RPS                          float64
	P50Ms, P95Ms, P99Ms          float64
	MaxInFlightPerHost           int     // the sites' own measurement
	RequestedTwice               int     // pages a site served more than once
	NeverRequested               int     // pages no one asked for
	MetricFetches                float64 // crawler_fetches_total{status="2xx"}
	MetricSeen                   float64 // crawler_seen_urls at the end
}

// site is one host: a chain of pages with a few extra links, and a link
// from page 0 to the next host's page 0.
type site struct {
	mu        sync.Mutex
	id        int
	pages     int
	next      func() string // base URL of the next host
	served    map[string]int
	robots    int
	inFlight  int
	maxFlight int
}

func (s *site) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	s.inFlight++
	s.maxFlight = max(s.maxFlight, s.inFlight)
	if r.URL.Path == "/robots.txt" {
		s.robots++
	} else {
		s.served[r.URL.Path]++
	}
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		s.inFlight--
		s.mu.Unlock()
	}()
	if r.URL.Path == "/robots.txt" {
		http.NotFound(w, r)
		return
	}
	var n int
	if _, err := fmt.Sscanf(r.URL.Path, "/p%d", &n); err != nil || n < 0 || n >= s.pages {
		http.NotFound(w, r)
		return
	}
	var b strings.Builder
	// The text differs on every page of every site, so no page is a
	// duplicate of another (a duplicate's links would not be followed).
	fmt.Fprintf(&b, "<html><head><title>page %d</title></head><body><p>Page %d of site %d, number %d.</p>", n, n, s.id, n*7919+s.id)
	for _, m := range []int{n + 1, n + 2, (n * 7) % s.pages, n / 2} {
		if m < s.pages {
			fmt.Fprintf(&b, `<a href="/p%d">p%d</a> `, m, m)
		}
	}
	if n == 0 {
		fmt.Fprintf(&b, `<a href="%s/p0">next site</a>`, s.next())
	}
	b.WriteString("</body></html>")
	w.Header().Set("Content-Type", "text/html")
	_, _ = w.Write([]byte(b.String()))
}

// timedFetcher records how long every fetch took.
type timedFetcher struct {
	f       crawler.Fetcher
	mu      sync.Mutex
	samples []float64
}

func (t *timedFetcher) Fetch(ctx context.Context, u string) (*crawler.Response, error) {
	start := time.Now()
	r, err := t.f.Fetch(ctx, u)
	t.mu.Lock()
	t.samples = append(t.samples, float64(time.Since(start).Microseconds())/1000)
	t.mu.Unlock()
	return r, err
}

// RunHTTP crawls hosts sites of pagesPerHost pages each with workers
// concurrent fetches.
func RunHTTP(hosts, pagesPerHost, workers int) (HTTPResult, error) {
	res := HTTPResult{Hosts: hosts, PagesPerHost: pagesPerHost, Workers: workers, Pages: hosts * pagesPerHost}
	sites := make([]*site, hosts)
	urls := make([]string, hosts)
	inScope := map[string]bool{}
	for i := range sites {
		i := i
		sites[i] = &site{id: i, pages: pagesPerHost, served: map[string]int{}, next: func() string { return urls[(i+1)%hosts] }}
		srv := httptest.NewServer(sites[i]) // 127.0.0.1, a port the OS picks
		defer srv.Close()
		urls[i] = srv.URL
		u, _ := url.Parse(srv.URL)
		inScope[u.Host] = true
	}
	client := &http.Client{Timeout: 10 * time.Second, Transport: &http.Transport{MaxIdleConnsPerHost: 4}}
	fetcher := &timedFetcher{f: &crawler.HTTPFetcher{Client: client, UserAgent: "TutorialBot/1.0"}}
	m := crawler.NewCrawlMetrics()
	start := time.Now()
	out, err := crawler.Crawl(context.Background(), crawler.Config{
		Seeds: []string{urls[0] + "/p0"}, Fetcher: fetcher, MaxDepth: 1 << 20, MaxPages: res.Pages + hosts,
		Workers: workers, DefaultDelay: time.Millisecond, NearDuplicateBits: -1, Metrics: m,
		InScope: func(u *url.URL) bool { return inScope[u.Host] },
	})
	res.Elapsed = time.Since(start)
	if err != nil {
		return res, err
	}
	res.Fetched = out.Stats.Fetched
	for _, p := range out.Pages {
		if p.Status != 200 {
			res.Errors++
		}
	}
	for _, s := range sites {
		s.mu.Lock()
		res.RobotsRequests += s.robots
		res.MaxInFlightPerHost = max(res.MaxInFlightPerHost, s.maxFlight)
		for n := 0; n < s.pages; n++ {
			switch c := s.served[fmt.Sprintf("/p%d", n)]; {
			case c == 0:
				res.NeverRequested++
			case c > 1:
				res.RequestedTwice++
			}
		}
		for _, c := range s.served {
			res.Requests += c
		}
		s.mu.Unlock()
	}
	res.RPS = float64(res.Requests) / res.Elapsed.Seconds()
	sort.Float64s(fetcher.samples)
	res.P50Ms = crawler.Percentile(fetcher.samples, 50)
	res.P95Ms = crawler.Percentile(fetcher.samples, 95)
	res.P99Ms = crawler.Percentile(fetcher.samples, 99)
	res.MetricFetches = m.Fetches.Value("2xx")
	text := m.Registry.String()
	if i := strings.Index(text, "\ncrawler_seen_urls "); i >= 0 {
		_, _ = fmt.Sscanf(text[i+len("\ncrawler_seen_urls "):], "%g", &res.MetricSeen)
	}
	return res, nil
}

// Check returns an error if the run was not correct.
func (r HTTPResult) Check() error {
	switch {
	case r.Errors != 0:
		return fmt.Errorf("%d fetches failed", r.Errors)
	case r.NeverRequested != 0 || r.RequestedTwice != 0:
		return fmt.Errorf("%d pages never requested, %d requested twice", r.NeverRequested, r.RequestedTwice)
	case r.Requests != r.Pages || r.Fetched != r.Pages:
		return fmt.Errorf("sites served %d, crawl fetched %d, want %d", r.Requests, r.Fetched, r.Pages)
	case r.RobotsRequests != r.Hosts:
		return fmt.Errorf("robots.txt fetched %d times for %d hosts", r.RobotsRequests, r.Hosts)
	case r.MaxInFlightPerHost != 1:
		return fmt.Errorf("a host had %d requests in flight at once", r.MaxInFlightPerHost)
	case int(r.MetricFetches) != r.Pages || int(r.MetricSeen) != r.Pages:
		return fmt.Errorf("/metrics: %v fetches and %v seen URLs, want %d", r.MetricFetches, r.MetricSeen, r.Pages)
	}
	return nil
}
