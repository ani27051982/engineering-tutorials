// Package scenarios holds the deterministic scripts behind the regression
// golden files. The generator (cmd/golden) writes their output to
// tests/regression/golden, and the regression tests run them again and
// compare. Keeping the scripts in one place guarantees that the generator
// and the tests can never drift apart.
//
// Author: Animesh Kumar Dubey
package scenarios

import (
	"context"
	"fmt"
	"net/http"
	"net/url"
	"time"

	crawler "tutorials/system-design/web-crawler"
	"tutorials/system-design/web-crawler/internal/testsite"
)

// Start is the fixed start time of every scenario.
var Start = time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

// UserAgent is the crawler's user agent in every scenario.
const UserAgent = "TutorialBot/1.0"

// Golden maps a golden-file name (without .json) to the value stored in it.
type Golden map[string]any

// All runs every scenario.
func All() Golden {
	g := Golden{
		"normalize":           Normalize(),
		"robots":              Robots(),
		"extract":             Extract(),
		"simhash":             SimHash(),
		"frontier_politeness": FrontierPoliteness(),
		"crawl_site":          CrawlSite(crawler.Config{MaxDepth: 3, Workers: 4}),
		"crawl_limits":        CrawlLimits(),
	}
	for k, v := range Advanced() {
		g[k] = v
	}
	return g
}

// NormalizeCase is one row of normalize.json.
type NormalizeCase struct {
	Input  string `json:"input"`
	Base   string `json:"base,omitempty"`
	Output string `json:"output,omitempty"`
	Error  bool   `json:"error,omitempty"`
}

// Normalize spells one page in many ways.
func Normalize() []NormalizeCase {
	base := "http://Site.test/blog/post-1?ref=home"
	rows := []struct{ in, base string }{
		{"HTTP://Site.TEST:80/blog/", ""},
		{"https://site.test:443/", ""},
		{"http://site.test:8080", ""},
		{"http://site.test/about#team", ""},
		{"http://site.test/a/./b/../c/", ""},
		{"http://site.test/%7eada/%2f", ""},
		{"http://site.test/search?q=go&page=2&lang=en", ""},
		{"http://site.test/?utm_source=mail&utm_medium=email&id=7", ""},
		{"http://site.test/About", ""},
		{"post-2", base},
		{"../", base},
		{"?page=2", base},
		{"//cdn.site.test/logo.png", base},
		{"#comments", base},
		{"mailto:hello@site.test", base},
		{"javascript:void(0)", base},
		{"ftp://site.test/file", ""},
	}
	out := make([]NormalizeCase, 0, len(rows))
	for _, r := range rows {
		var b *url.URL
		if r.base != "" {
			b, _ = url.Parse(r.base)
		}
		n, err := crawler.Normalize(r.in, b)
		out = append(out, NormalizeCase{Input: r.in, Base: r.base, Output: n, Error: err != nil})
	}
	return out
}

// RobotsDecision is one path checked against one agent's rules.
type RobotsDecision struct {
	Path    string `json:"path"`
	Allowed bool   `json:"allowed"`
}

// RobotsAgent is what one user agent may do on the test site.
type RobotsAgent struct {
	Agent        string           `json:"agent"`
	CrawlDelayMs int64            `json:"crawl_delay_ms"`
	HasDelay     bool             `json:"has_delay"`
	Decisions    []RobotsDecision `json:"decisions"`
}

// Robots checks the test site's robots.txt for three agents.
func Robots() map[string]any {
	r := crawler.ParseRobots(testsite.Robots)
	paths := []string{"/", "/about", "/private/", "/private/secret.html", "/private/press.html",
		"/docs/manual.pdf", "/docs/manual.pdf?download=1", "/robots.txt"}
	var agents []RobotsAgent
	for _, ua := range []string{UserAgent, "BadBot/2.0", "Googlebot"} {
		p := r.For(ua)
		d, ok := p.CrawlDelay()
		a := RobotsAgent{Agent: ua, CrawlDelayMs: d.Milliseconds(), HasDelay: ok}
		for _, path := range paths {
			a.Decisions = append(a.Decisions, RobotsDecision{path, p.Allowed(path)})
		}
		agents = append(agents, a)
	}
	return map[string]any{"robots_txt": testsite.Robots, "agents": agents}
}

func fetchPage(path string) []byte {
	f := &crawler.HandlerFetcher{Hosts: map[string]http.Handler{"site.test": testsite.New()}}
	r, err := f.Fetch(context.Background(), "http://site.test"+path)
	if err != nil {
		panic(err)
	}
	return r.Body
}

// ExtractCase is the parse of one page.
type ExtractCase struct {
	URL       string   `json:"url"`
	Title     string   `json:"title"`
	Base      string   `json:"base,omitempty"`
	NoFollow  bool     `json:"nofollow"`
	RawLinks  []string `json:"raw_links"`
	Links     []string `json:"links"`
	TextWords int      `json:"text_words"`
}

// Extract parses three pages of the test site.
func Extract() []ExtractCase {
	var out []ExtractCase
	for _, p := range []string{"/", "/blog/", "/site-map"} {
		page := crawler.ParseHTML(fetchPage(p))
		u := "http://site.test" + p
		out = append(out, ExtractCase{URL: u, Title: page.Title, Base: page.Base, NoFollow: page.NoFollow,
			RawLinks: page.Links, Links: crawler.ExtractLinks(u, page), TextWords: len(crawler.Words(page.Text))})
	}
	return out
}

// Fingerprint is one document's duplicate-detection fingerprints.
type Fingerprint struct {
	Name        string `json:"name"`
	Words       int    `json:"words"`
	SimHash     string `json:"simhash"`      // 16 hex digits
	ContentHash string `json:"content_hash"` // first 16 hex digits of SHA-256
}

// Pair is the comparison of two fingerprints.
type Pair struct {
	A             string `json:"a"`
	B             string `json:"b"`
	Distance      int    `json:"distance"`
	SameContent   bool   `json:"same_content"`
	NearDuplicate bool   `json:"near_duplicate"`
}

// SimHash fingerprints the four blog posts and compares every pair.
func SimHash() map[string]any {
	names := []string{"/blog/post-1", "/blog/post-1-copy", "/blog/post-1-print", "/blog/post-2"}
	var fps []Fingerprint
	raw := map[string]uint64{}
	hash := map[string]string{}
	for _, n := range names {
		text := crawler.ParseHTML(fetchPage(n)).Text
		fp := crawler.SimHash(text)
		raw[n], hash[n] = fp, crawler.ContentHash(text)
		fps = append(fps, Fingerprint{Name: n, Words: len(crawler.Words(text)),
			SimHash: fmt.Sprintf("%016x", fp), ContentHash: hash[n][:16]})
	}
	var pairs []Pair
	for i := range names {
		for j := i + 1; j < len(names); j++ {
			a, b := names[i], names[j]
			d := crawler.HammingDistance(raw[a], raw[b])
			pairs = append(pairs, Pair{a, b, d, hash[a] == hash[b], d <= 3})
		}
	}
	return map[string]any{"threshold_bits": 3, "documents": fps, "pairs": pairs}
}

// Fetch is one dispatch in the politeness schedule.
type Fetch struct {
	AtMs int64  `json:"at_ms"`
	Host string `json:"host"`
	URL  string `json:"url"`
}

// FrontierPoliteness queues pages on three hosts with different delays and
// records when each would be fetched, assuming every fetch takes no time.
func FrontierPoliteness() map[string]any {
	clk := crawler.NewFakeClock(Start)
	f := crawler.NewFrontier(clk, time.Second)
	delays := []struct {
		host string
		ms   int64
	}{{"a.test", 2000}, {"b.test", 1000}, {"c.test", 500}}
	counts := map[string]int{"a.test": 4, "b.test": 4, "c.test": 6}
	for _, h := range []string{"a.test", "b.test", "c.test"} {
		for i := 1; i <= counts[h]; i++ {
			f.Push(crawler.Item{URL: fmt.Sprintf("http://%s/p%d", h, i), Host: h})
		}
	}
	f.SetDelay("a.test", 2*time.Second) // from each host's robots.txt Crawl-delay
	f.SetDelay("c.test", 500*time.Millisecond)
	var schedule []Fetch
	for f.Len() > 0 {
		for {
			it, ok := f.Pop()
			if !ok {
				break
			}
			schedule = append(schedule, Fetch{clk.Now().Sub(Start).Milliseconds(), it.Host, it.URL})
			f.Done(it.Host)
		}
		if w, ok := f.NextReady(); ok {
			clk.Sleep(w)
		}
	}
	var hosts []map[string]any
	for _, d := range delays {
		hosts = append(hosts, map[string]any{"host": d.host, "delay_ms": d.ms, "pages": counts[d.host]})
	}
	return map[string]any{"hosts": hosts, "schedule": schedule,
		"elapsed_ms": clk.Now().Sub(Start).Milliseconds()}
}

// CrawlSite crawls the test site in-process with the given limits.
func CrawlSite(cfg crawler.Config) *crawler.Result {
	cfg.Seeds = []string{"http://site.test/"}
	cfg.UserAgent = UserAgent
	cfg.Fetcher = &crawler.HandlerFetcher{Hosts: map[string]http.Handler{"site.test": testsite.New()}, UserAgent: UserAgent}
	cfg.Clock = crawler.NewFakeClock(Start)
	res, err := crawler.Crawl(context.Background(), cfg)
	if err != nil {
		panic(err)
	}
	return res
}

// LimitSummary is a crawl reduced to what the limits changed.
type LimitSummary struct {
	MaxDepth int            `json:"max_depth"`
	MaxPages int            `json:"max_pages"`
	Fetched  []string       `json:"fetched"`
	Skipped  map[string]int `json:"skipped_by_reason"`
	Stats    crawler.Stats  `json:"stats"`
}

// CrawlLimits crawls the same site under different depth and page limits.
func CrawlLimits() []LimitSummary {
	var out []LimitSummary
	for _, l := range []struct{ depth, pages int }{{0, 100}, {1, 100}, {2, 100}, {3, 100}, {6, 100}, {6, 5}} {
		res := CrawlSite(crawler.Config{MaxDepth: l.depth, MaxPages: l.pages, Workers: 4})
		s := LimitSummary{MaxDepth: l.depth, MaxPages: l.pages, Skipped: map[string]int{}, Stats: res.Stats}
		for _, p := range res.Pages {
			s.Fetched = append(s.Fetched, p.URL)
		}
		for _, sk := range res.Skipped {
			s.Skipped[sk.Reason]++
		}
		out = append(out, s)
	}
	return out
}
