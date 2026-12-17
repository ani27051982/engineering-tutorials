// Crawler coordinator that runs a reproducible crawl with a worker pool,
// politeness, robots rules, URL dedup and duplicate content detection.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"net/url"
	"strings"
	"sync"
	"time"
)

// Config describes one crawl. Only Seeds and Fetcher are required.
type Config struct {
	Seeds     []string
	Fetcher   Fetcher
	UserAgent string // matched against robots.txt groups; default "TutorialBot/1.0"
	// MaxDepth is how many links away from a seed the crawl may go
	// (0 = only the seeds). It is what stops crawler traps such as an
	// endless "next month" calendar.
	MaxDepth int
	// MaxPages caps the number of pages fetched (robots.txt not counted);
	// 0 means 100.
	MaxPages int
	// Workers is the number of concurrent fetches; 0 means 4.
	Workers int
	// DefaultDelay is the wait between two requests to one host when its
	// robots.txt has no Crawl-delay; 0 means 1 s.
	DefaultDelay time.Duration
	// NearDuplicateBits is the SimHash distance at or below which a page is
	// a near duplicate; 0 means 3, negative disables near-duplicate checks.
	NearDuplicateBits int
	// InScope decides which URLs may be crawled. nil: only the seeds' hosts.
	InScope func(*url.URL) bool
	Clock   Clock // nil: SystemClock
}

// PageResult is one fetched URL.
type PageResult struct {
	URL   string `json:"url"`
	Depth int    `json:"depth"`
	// AtMs is when the fetch was dispatched, in ms since the crawl started.
	AtMs   int64  `json:"at_ms"`
	Status int    `json:"status"`
	Title  string `json:"title,omitempty"`
	// Links is the number of links found on the page (after normalisation).
	Links int `json:"links"`
	// RedirectedTo is the final URL if the server redirected.
	RedirectedTo string `json:"redirected_to,omitempty"`
	// DuplicateOf names an earlier page with exactly the same text.
	DuplicateOf string `json:"duplicate_of,omitempty"`
	// NearDuplicateOf names an earlier page whose SimHash is within
	// NearDuplicateBits; Distance is the number of differing bits.
	NearDuplicateOf string `json:"near_duplicate_of,omitempty"`
	Distance        int    `json:"distance,omitempty"`
	Error           string `json:"error,omitempty"`
}

// Skip is a URL the crawler found but did not fetch, and why.
type Skip struct {
	URL    string `json:"url"`
	Reason string `json:"reason"`
	Depth  int    `json:"depth"`
}

// Reasons a URL is skipped.
const (
	SkipOutOfScope = "out-of-scope"
	SkipTooDeep    = "too-deep"
	SkipRobots     = "robots"
	SkipPageLimit  = "page-limit"
)

// Stats summarises a crawl.
type Stats struct {
	Fetched         int   `json:"fetched"`
	RobotsFetched   int   `json:"robots_fetched"`
	SeenAgain       int   `json:"seen_again"` // links to an already-accepted URL
	Duplicates      int   `json:"duplicates"`
	NearDuplicates  int   `json:"near_duplicates"`
	Errors          int   `json:"errors"`
	LeftInFrontier  int   `json:"left_in_frontier"`
	ElapsedMs       int64 `json:"elapsed_ms"`
	DistinctURLSeen int   `json:"distinct_urls_seen"`
}

// Result is the outcome of a crawl, in a deterministic order.
type Result struct {
	Pages   []PageResult `json:"pages"`
	Skipped []Skip       `json:"skipped"`
	Stats   Stats        `json:"stats"`
}

// ErrNoSeeds is returned when the config has no usable seed.
var ErrNoSeeds = errors.New("no valid seed URLs")

// crawl holds the coordinator's state. Only the coordinator goroutine
// touches it; workers only fetch and parse.
type crawl struct {
	cfg      Config
	start    time.Time
	frontier *Frontier
	seen     *SeenSet
	robots   map[string]Policy // host -> rules for our user agent
	skipped  map[string]bool   // url + reason, so each skip is reported once
	hashes   map[string]string // content hash -> first URL
	near     *NearDupIndex
	result   Result
}

type jobResult struct {
	resp *Response
	page Page
	err  error
}

// Crawl runs a crawl to completion (or until ctx is cancelled) and returns
// what it fetched and skipped.
//
// Design: one coordinator owns every data structure (frontier, seen set,
// robots cache, duplicate indexes) and a pool of Workers goroutines does the
// slow part, fetching and parsing. The coordinator hands out a batch of
// ready URLs (at most one per host, at most Workers), waits for the whole
// batch, then processes the results in the order it dispatched them. Fetches
// still overlap, but a crawl is reproducible: the same site and config give
// the same pages, in the same order, at the same (clock) times.
func Crawl(ctx context.Context, cfg Config) (*Result, error) {
	if cfg.UserAgent == "" {
		cfg.UserAgent = "TutorialBot/1.0"
	}
	if cfg.MaxPages <= 0 {
		cfg.MaxPages = 100
	}
	if cfg.Workers <= 0 {
		cfg.Workers = 4
	}
	if cfg.DefaultDelay <= 0 {
		cfg.DefaultDelay = time.Second
	}
	if cfg.NearDuplicateBits == 0 {
		cfg.NearDuplicateBits = 3
	}
	if cfg.Clock == nil {
		cfg.Clock = SystemClock{}
	}
	if cfg.MaxDepth < 0 {
		cfg.MaxDepth = 0
	}
	c := &crawl{
		cfg:      cfg,
		start:    cfg.Clock.Now(),
		frontier: NewFrontier(cfg.Clock, cfg.DefaultDelay),
		seen:     NewSeenSet(),
		robots:   map[string]Policy{},
		skipped:  map[string]bool{},
		hashes:   map[string]string{},
	}
	if cfg.NearDuplicateBits > 0 {
		c.near = NewNearDupIndex(cfg.NearDuplicateBits)
	}
	var seeds []string
	for _, s := range cfg.Seeds {
		if n, err := Normalize(s, nil); err == nil {
			seeds = append(seeds, n)
		}
	}
	if len(seeds) == 0 {
		return nil, ErrNoSeeds
	}
	if c.cfg.InScope == nil {
		hosts := map[string]bool{}
		for _, s := range seeds {
			hosts[HostOf(s)] = true
		}
		c.cfg.InScope = func(u *url.URL) bool { return hosts[u.Host] }
	}
	for _, s := range seeds {
		c.enqueue(ctx, s, 0, "")
	}

	// The worker pool. Workers never touch crawl state; each result goes
	// back tagged with its position in the batch.
	type task struct {
		index int
		item  Item
	}
	type done struct {
		index int
		out   jobResult
	}
	work := make(chan task)
	finished := make(chan done, cfg.Workers)
	var wg sync.WaitGroup
	for i := 0; i < cfg.Workers; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for t := range work {
				finished <- done{t.index, c.fetch(ctx, t.item)}
			}
		}()
	}

	var err error
	for {
		if err = ctx.Err(); err != nil {
			break
		}
		if c.result.Stats.Fetched >= cfg.MaxPages {
			break
		}
		// Dispatch a batch: every ready host, up to the worker count and the
		// page budget. Each host appears at most once (Pop marks it busy).
		var batch []Item
		for len(batch) < cfg.Workers && c.result.Stats.Fetched+len(batch) < cfg.MaxPages {
			it, ok := c.frontier.Pop()
			if !ok {
				break
			}
			batch = append(batch, it)
		}
		if len(batch) == 0 {
			wait, ok := c.frontier.NextReady()
			if !ok {
				break // nothing queued anywhere: the crawl is complete
			}
			cfg.Clock.Sleep(wait) // every host is inside its crawl delay
			continue
		}
		at := cfg.Clock.Now().Sub(c.start).Milliseconds()
		for i, it := range batch {
			work <- task{i, it}
		}
		outs := make([]jobResult, len(batch))
		for range batch {
			d := <-finished
			outs[d.index] = d.out
		}
		for i, it := range batch {
			c.handle(ctx, it, at, outs[i])
			c.frontier.Done(it.Host)
		}
	}
	close(work)
	wg.Wait()

	// Whatever is still queued was cut off by the page limit (or ctx).
	c.result.Stats.LeftInFrontier = c.drainAll()
	c.result.Stats.ElapsedMs = cfg.Clock.Now().Sub(c.start).Milliseconds()
	c.result.Stats.DistinctURLSeen = c.seen.Len()
	if c.result.Pages == nil {
		c.result.Pages = []PageResult{}
	}
	if c.result.Skipped == nil {
		c.result.Skipped = []Skip{}
	}
	return &c.result, err
}

// drainAll reports every URL still queued when the crawl stopped (page limit
// or cancellation), host by host in first-seen order.
func (c *crawl) drainAll() int {
	f := c.frontier
	f.mu.Lock()
	var rest []Item
	for _, h := range f.order {
		rest = append(rest, f.hosts[h].items...)
		f.size -= len(f.hosts[h].items)
		f.hosts[h].items = nil
	}
	f.mu.Unlock()
	for _, it := range rest {
		c.skip(it.URL, SkipPageLimit, it.Depth)
	}
	return len(rest)
}

// fetch runs on a worker: download and, for HTML, parse.
func (c *crawl) fetch(ctx context.Context, it Item) jobResult {
	resp, err := c.cfg.Fetcher.Fetch(ctx, it.URL)
	if err != nil {
		return jobResult{err: err}
	}
	var page Page
	if resp.Status == 200 && isHTML(resp.ContentType) {
		page = ParseHTML(resp.Body)
	}
	return jobResult{resp: resp, page: page}
}

func isHTML(contentType string) bool {
	return contentType == "" || strings.HasPrefix(strings.ToLower(contentType), "text/html")
}

// handle runs on the coordinator: record the page, de-duplicate its content
// and enqueue its links.
func (c *crawl) handle(ctx context.Context, it Item, at int64, r jobResult) {
	pr := PageResult{URL: it.URL, Depth: it.Depth, AtMs: at}
	c.result.Stats.Fetched++
	if r.err != nil {
		pr.Error = r.err.Error()
		c.result.Stats.Errors++
		c.result.Pages = append(c.result.Pages, pr)
		return
	}
	pr.Status = r.resp.Status
	base := it.URL
	if final, err := Normalize(r.resp.URL, nil); err == nil && final != it.URL {
		pr.RedirectedTo = final
		base = final
		// The redirect target is now known; if it was already fetched (or
		// queued) this page adds nothing, and if not it must not be
		// fetched again later under its own name.
		if !c.seen.Add(final) {
			pr.DuplicateOf = final
			c.result.Stats.Duplicates++
			c.result.Pages = append(c.result.Pages, pr)
			return
		}
	}
	if r.resp.Status != 200 || !isHTML(r.resp.ContentType) {
		c.result.Pages = append(c.result.Pages, pr)
		return
	}
	pr.Title = r.page.Title
	h := ContentHash(r.page.Text)
	if first, dup := c.hashes[h]; dup {
		pr.DuplicateOf = first
		c.result.Stats.Duplicates++
		c.result.Pages = append(c.result.Pages, pr)
		return // a copy's links are the original's links
	}
	c.hashes[h] = it.URL
	if c.near != nil {
		fp := SimHash(r.page.Text)
		if id, d, ok := c.near.Find(fp); ok {
			pr.NearDuplicateOf, pr.Distance = id, d
			c.result.Stats.NearDuplicates++
			c.result.Pages = append(c.result.Pages, pr)
			return
		}
		c.near.Add(it.URL, fp)
	}
	links := ExtractLinks(base, r.page)
	pr.Links = len(links)
	c.result.Pages = append(c.result.Pages, pr)
	if r.page.NoFollow {
		return
	}
	for _, l := range links {
		c.enqueue(ctx, l, it.Depth+1, it.URL)
	}
}

// enqueue applies the filters in order of cost, cheapest first: scope,
// depth, the seen set, then robots.txt (which may need a fetch).
func (c *crawl) enqueue(ctx context.Context, normalized string, depth int, parent string) {
	u, err := url.Parse(normalized)
	if err != nil {
		return
	}
	if !c.cfg.InScope(u) {
		c.skip(normalized, SkipOutOfScope, depth)
		return
	}
	if depth > c.cfg.MaxDepth {
		// Not added to the seen set: the same URL may still be reached by a
		// shorter path later.
		c.skip(normalized, SkipTooDeep, depth)
		return
	}
	if !c.seen.Add(normalized) {
		c.result.Stats.SeenAgain++
		return
	}
	policy := c.policyFor(ctx, u)
	if !policy.Allowed(u.RequestURI()) {
		c.skip(normalized, SkipRobots, depth)
		return
	}
	c.frontier.Push(Item{URL: normalized, Host: u.Host, Depth: depth, Parent: parent})
}

// policyFor returns the robots.txt rules for u's host, fetching the file the
// first time the host is seen and applying its Crawl-delay to the frontier.
func (c *crawl) policyFor(ctx context.Context, u *url.URL) Policy {
	if p, ok := c.robots[u.Host]; ok {
		return p
	}
	robotsURL := u.Scheme + "://" + u.Host + "/robots.txt"
	var rb *Robots
	resp, err := c.cfg.Fetcher.Fetch(ctx, robotsURL)
	c.result.Stats.RobotsFetched++
	switch {
	case err != nil || resp.Status >= 500:
		rb = DisallowAll() // unreachable: RFC 9309 says assume complete disallow
	case resp.Status >= 400:
		rb = AllowAll() // no robots.txt: everything is allowed
	case resp.Status == 200:
		rb = ParseRobots(string(resp.Body))
	default:
		rb = AllowAll()
	}
	p := rb.For(c.cfg.UserAgent)
	if d, ok := p.CrawlDelay(); ok {
		c.frontier.SetDelay(u.Host, d)
	}
	c.robots[u.Host] = p
	return p
}

func (c *crawl) skip(u, reason string, depth int) {
	key := reason + " " + u
	if c.skipped[key] {
		return
	}
	c.skipped[key] = true
	c.result.Skipped = append(c.result.Skipped, Skip{URL: u, Reason: reason, Depth: depth})
}
