// Crawler coordinator that runs a reproducible crawl with a worker pool,
// politeness, robots rules, URL dedup and duplicate content detection.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"context"
	"errors"
	"fmt"
	"log/slog"
	"net/url"
	"strings"
	"sync"
	"time"
)

// Config describes one crawl. Only Seeds and Fetcher are required.
type Config struct {
	Seeds   []string
	Fetcher Fetcher
	// UserAgent picks the robots.txt group; default "TutorialBot/1.0". Give
	// the Fetcher the same one, or the crawler sends one name and obeys the
	// rules written for another.
	UserAgent string
	// MaxDepth is how many links away from a seed the crawl may go
	// (0 = only the seeds). It is what stops crawler traps such as an
	// endless "next month" calendar. A page's depth is that of the first
	// path that led to it. Within one host the crawl is breadth first, so
	// that is the shortest path; with several hosts of different speed a
	// longer path can win, and pages near the limit are then cut as too deep.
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

	// The options below are off when nil; the basic lesson uses none.

	// Traps turns on the trap guard: session ids removed, deep, repeating
	// and over-long paths refused, and at most MaxPerPattern URLs of one
	// shape per host.
	Traps *TrapConfig
	// Politeness replaces the fixed per-host delay with the adaptive one
	// (it follows response time and backs off on 429 and 503, honouring
	// Retry-After) and re-queues a URL that got 429, 503 or an error, up to
	// MaxAttempts times.
	Politeness  *PolitenessConfig
	MaxAttempts int // default 3
	// Metrics records counters, gauges and the fetch latency histogram.
	Metrics *CrawlMetrics
	// Logger writes one structured line per fetch with the crawl id and
	// the fetch's request id (also sent to the site as X-Request-Id).
	Logger  *slog.Logger
	CrawlID string // default "crawl"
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
	// RedirectedTo is where the server sent us instead of answering. The
	// target goes through the same filters and queue as a link.
	RedirectedTo string `json:"redirected_to,omitempty"`
	// DuplicateOf names an earlier page with exactly the same text, or the
	// target of a redirect that was already known.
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
	SkipCancelled  = "cancelled" // the crawl's context ended first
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
	Retried         int   `json:"retried,omitempty"` // re-queued after 429, 503 or an error (Politeness on)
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
	traps    *TrapGuard
	polite   *Politeness
	attempts map[string]int
	seq      int
	result   Result
}

type jobResult struct {
	resp    *Response
	page    Page
	err     error
	id      string
	latency time.Duration // on the crawl's clock
	wall    time.Duration // real time, for the latency histogram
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
	if cfg.MaxAttempts <= 0 {
		cfg.MaxAttempts = 3
	}
	if cfg.CrawlID == "" {
		cfg.CrawlID = "crawl"
	}
	c := &crawl{
		cfg:      cfg,
		start:    cfg.Clock.Now(),
		frontier: NewFrontier(cfg.Clock, cfg.DefaultDelay),
		seen:     NewSeenSet(),
		robots:   map[string]Policy{},
		skipped:  map[string]bool{},
		hashes:   map[string]string{},
		attempts: map[string]int{},
	}
	if cfg.Traps != nil {
		c.traps = NewTrapGuard(*cfg.Traps)
	}
	if cfg.Politeness != nil {
		c.polite = NewPoliteness(*cfg.Politeness)
	}
	if m := cfg.Metrics; m != nil {
		m.running.Add(1)
		defer m.running.Add(-1)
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
		c.enqueue(ctx, Item{URL: s})
	}

	// The worker pool. Workers never touch crawl state; each result goes
	// back tagged with its position in the batch.
	type task struct {
		index int
		item  Item
		id    string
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
				finished <- done{t.index, c.fetch(ctx, t.item, t.id)}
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
			sleepContext(ctx, cfg.Clock, wait) // every host is inside its crawl delay
			continue
		}
		at := cfg.Clock.Now().Sub(c.start).Milliseconds()
		c.gauges(len(batch))
		for i, it := range batch {
			c.seq++
			work <- task{i, it, fmt.Sprintf("%s-%06d", cfg.CrawlID, c.seq)}
		}
		outs := make([]jobResult, len(batch))
		for range batch {
			d := <-finished
			outs[d.index] = d.out
		}
		for i, it := range batch {
			c.handle(ctx, it, at, outs[i])
			c.done(it, outs[i])
		}
		c.gauges(0)
	}
	close(work)
	wg.Wait()

	// Whatever is still queued was cut off by the page limit or by ctx.
	reason := SkipPageLimit
	if err != nil {
		reason = SkipCancelled
	}
	c.result.Stats.LeftInFrontier = c.drainAll(reason)
	c.gauges(0)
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
func (c *crawl) drainAll(reason string) int {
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
		c.skip(it.URL, reason, it.Depth)
	}
	return len(rest)
}

// fetch runs on a worker: download and, for HTML, parse.
func (c *crawl) fetch(ctx context.Context, it Item, id string) jobResult {
	start, wall := c.cfg.Clock.Now(), time.Now()
	resp, err := c.cfg.Fetcher.Fetch(WithRequestID(ctx, id), it.URL)
	out := jobResult{err: err, id: id, latency: c.cfg.Clock.Now().Sub(start), wall: time.Since(wall)}
	if err != nil {
		return out
	}
	out.resp = resp
	if resp.Status == 200 && isHTML(resp.ContentType) {
		out.page = ParseHTML(resp.Body)
	}
	return out
}

// done ends a fetch on the coordinator: the host's next allowed time, and
// with adaptive politeness a retry of an overloaded or failed URL.
func (c *crawl) done(it Item, r jobResult) {
	if c.polite == nil {
		c.frontier.Done(it.Host)
		return
	}
	status, retryAfter := 0, time.Duration(0)
	now := c.cfg.Clock.Now()
	if r.resp != nil {
		status, retryAfter = r.resp.Status, ParseRetryAfter(r.resp.RetryAfter, now)
	}
	if Overloaded(status) {
		c.attempts[it.URL]++
		if c.attempts[it.URL] < c.cfg.MaxAttempts {
			c.frontier.Push(it)
			c.result.Stats.Retried++
			if m := c.cfg.Metrics; m != nil {
				m.Retries.Inc(StatusClass(status, r.err))
			}
		}
	}
	c.frontier.DoneUntil(it.Host, c.polite.Observe(it.Host, now, r.latency, status, retryAfter))
}

// gauges publishes the crawl's sizes to the metrics: the coordinator calls
// it when a batch starts and when the batch has been handled.
func (c *crawl) gauges(inFlight int) {
	m := c.cfg.Metrics
	if m == nil {
		return
	}
	m.frontierURLs.Store(int64(c.frontier.Len()))
	m.frontierHosts.Store(int64(c.frontier.Hosts()))
	m.seenURLs.Store(int64(c.seen.Len()))
	m.inFlight.Store(int64(inFlight))
}

// observe records one fetch in the metrics and the log.
func (c *crawl) observe(it Item, r jobResult, pr PageResult) {
	status := 0
	if r.resp != nil {
		status = r.resp.Status
	}
	if m := c.cfg.Metrics; m != nil {
		m.Fetches.Inc(StatusClass(status, r.err))
		m.FetchDuration.Observe(r.wall.Seconds())
		if r.resp != nil {
			m.Bytes.Add(float64(len(r.resp.Body)), "page")
		}
		switch {
		case pr.RedirectedTo != "" && pr.DuplicateOf != "":
			m.Duplicates.Inc("redirect")
		case pr.DuplicateOf != "":
			m.Duplicates.Inc("exact")
		case pr.NearDuplicateOf != "":
			m.Duplicates.Inc("near")
		}
	}
	if l := c.cfg.Logger; l != nil {
		attrs := []any{"crawl_id", c.cfg.CrawlID, "request_id", r.id, "url", it.URL, "host", it.Host,
			"depth", it.Depth, "status", status, "duration_ms", float64(r.wall.Microseconds()) / 1000}
		if it.Parent != "" {
			attrs = append(attrs, "parent", it.Parent)
		}
		if pr.DuplicateOf != "" {
			attrs = append(attrs, "duplicate_of", pr.DuplicateOf)
		}
		if pr.NearDuplicateOf != "" {
			attrs = append(attrs, "near_duplicate_of", pr.NearDuplicateOf)
		}
		if r.err != nil {
			l.Warn("fetch", append(attrs, "error", r.err.Error())...)
		} else {
			l.Info("fetch", attrs...)
		}
	}
}

func isHTML(contentType string) bool {
	return contentType == "" || strings.HasPrefix(strings.ToLower(contentType), "text/html")
}

// handle runs on the coordinator: record the page, de-duplicate its content
// and enqueue its links.
func (c *crawl) handle(ctx context.Context, it Item, at int64, r jobResult) {
	pr := PageResult{URL: it.URL, Depth: it.Depth, AtMs: at}
	c.result.Stats.Fetched++
	if c.cfg.Metrics != nil || c.cfg.Logger != nil {
		defer func() { c.observe(it, r, c.result.Pages[len(c.result.Pages)-1]) }()
	}
	if r.err != nil {
		pr.Error = r.err.Error()
		c.result.Stats.Errors++
		c.result.Pages = append(c.result.Pages, pr)
		return
	}
	pr.Status = r.resp.Status
	if target := c.redirect(r.resp, it.URL); target != "" {
		c.handleRedirect(ctx, it, pr, target)
		return
	}
	if r.resp.Status != 200 || !isHTML(r.resp.ContentType) {
		c.result.Pages = append(c.result.Pages, pr)
		return
	}
	pr.Title = r.page.Title
	c.markDuplicate(&pr, r.page.Text)
	// A copy's links are followed too: only the text was compared, and two
	// galleries without text, or two list pages that differ in the page
	// number, lead to different pages. The seen set drops links already known.
	links := ExtractLinks(it.URL, r.page)
	pr.Links = len(links)
	c.result.Pages = append(c.result.Pages, pr)
	if r.page.NoFollow {
		return
	}
	for _, l := range links {
		c.enqueue(ctx, Item{URL: l, Depth: it.Depth + 1, Parent: it.URL})
	}
}

// redirect returns the normalised URL the answer sends us to, "" if none. A
// Fetcher that followed a redirect by itself (it should not) reports another
// URL than the one asked for; that counts as a redirect too, so the page is
// only recorded once it has been through the filters.
func (c *crawl) redirect(resp *Response, asked string) string {
	to := resp.Location
	if to == "" {
		to = resp.URL
	}
	if target, err := Normalize(to, nil); err == nil && (resp.Location != "" || target != asked) {
		return target
	}
	return ""
}

// handleRedirect records the redirect and queues its target like a link (at
// the same depth): it must be in scope, new and allowed by robots.txt, and it
// waits for its host's crawl delay like any other URL.
func (c *crawl) handleRedirect(ctx context.Context, it Item, pr PageResult, target string) {
	pr.RedirectedTo = target
	known := c.seen.Contains(target)
	switch {
	case target == it.URL:
		pr.Error = "redirects to itself"
		c.result.Stats.Errors++
	case known:
		pr.DuplicateOf = target
		c.result.Stats.Duplicates++
	case it.Hops >= MaxRedirects:
		pr.Error = ErrTooManyRedirects.Error()
		c.result.Stats.Errors++
	}
	c.result.Pages = append(c.result.Pages, pr)
	if !known && it.Hops < MaxRedirects {
		c.enqueue(ctx, Item{URL: target, Depth: it.Depth, Parent: it.URL, Hops: it.Hops + 1})
	}
}

// markDuplicate compares the page's text with every page before it, first
// exactly, then by SimHash.
func (c *crawl) markDuplicate(pr *PageResult, text string) {
	h := ContentHash(text)
	if first, dup := c.hashes[h]; dup {
		pr.DuplicateOf = first
		c.result.Stats.Duplicates++
		return
	}
	c.hashes[h] = pr.URL
	if c.near == nil {
		return
	}
	fp := SimHash(text)
	if id, d, ok := c.near.Find(fp); ok {
		pr.NearDuplicateOf, pr.Distance = id, d
		c.result.Stats.NearDuplicates++
		return
	}
	c.near.Add(pr.URL, fp)
}

// enqueue applies the filters in order of cost, cheapest first: scope,
// depth, the seen set, then robots.txt (which may need a fetch). it.URL is
// normalised; its host is filled in here.
func (c *crawl) enqueue(ctx context.Context, it Item) {
	normalized, depth := it.URL, it.Depth
	u, err := url.Parse(normalized)
	if err != nil {
		return
	}
	if c.traps != nil && it.Hops == 0 {
		// A redirect target keeps its session id: a site that answers /shop
		// with "go to /shop;jsessionid=1" would otherwise never be read.
		if cleaned := c.traps.Clean(normalized); cleaned != normalized {
			normalized = cleaned
			if u, err = url.Parse(normalized); err != nil {
				return
			}
		}
	}
	if !c.cfg.InScope(u) {
		c.skip(normalized, SkipOutOfScope, depth)
		return
	}
	if c.traps != nil {
		if reason := c.traps.Structure(normalized); reason != "" {
			c.skip(normalized, reason, depth)
			return
		}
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
	if c.traps != nil {
		if reason := c.traps.Admit(normalized); reason != "" {
			c.skip(normalized, reason, depth)
			return
		}
	}
	policy, ok := c.policyFor(ctx, u)
	if !ok {
		c.skip(normalized, SkipCancelled, depth)
		return
	}
	if !policy.Allowed(u.RequestURI()) {
		c.skip(normalized, SkipRobots, depth)
		return
	}
	it.URL, it.Host = normalized, u.Host
	c.frontier.Push(it)
}

// policyFor returns the robots.txt rules for u's host, fetching the file the
// first time the host is seen and applying its Crawl-delay to the frontier.
// ok is false when the crawl was cancelled before the rules were known.
func (c *crawl) policyFor(ctx context.Context, u *url.URL) (p Policy, ok bool) {
	if p, ok := c.robots[u.Host]; ok {
		return p, true
	}
	robotsURL := u.Scheme + "://" + u.Host + "/robots.txt"
	var rb *Robots
	resp, err := c.fetchRobots(ctx, robotsURL)
	c.result.Stats.RobotsFetched++
	if m := c.cfg.Metrics; m != nil {
		st := 0
		if resp != nil {
			st = resp.Status
		}
		m.RobotsFetches.Inc(StatusClass(st, err))
	}
	if err != nil && ctx.Err() != nil {
		return Policy{}, false
	}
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
	p = rb.For(c.cfg.UserAgent)
	if d, ok := p.CrawlDelay(); ok {
		c.frontier.SetDelay(u.Host, d)
		if c.polite != nil {
			c.polite.SetRobotsDelay(u.Host, d)
		}
	}
	c.robots[u.Host] = p
	return p, true
}

// fetchRobots downloads a robots.txt. It is the one fetch that follows
// redirects on the spot, because RFC 9309 (section 2.3.1.2) asks for at least
// five hops, also to another host: example.org/robots.txt often moves to
// www.example.org/robots.txt, and the rules found there are the rules for the
// host that was asked. After MaxRedirects the file counts as unreachable.
func (c *crawl) fetchRobots(ctx context.Context, robotsURL string) (*Response, error) {
	for hop := 0; ; hop++ {
		resp, err := c.cfg.Fetcher.Fetch(ctx, robotsURL)
		if err != nil || resp.Location == "" {
			return resp, err
		}
		if hop == MaxRedirects {
			return nil, ErrTooManyRedirects
		}
		if robotsURL, err = Normalize(resp.Location, nil); err != nil {
			return nil, err
		}
	}
}

func (c *crawl) skip(u, reason string, depth int) {
	key := reason + " " + u
	if c.skipped[key] {
		return
	}
	c.skipped[key] = true
	if m := c.cfg.Metrics; m != nil {
		m.Skipped.Inc(reason)
	}
	c.result.Skipped = append(c.result.Skipped, Skip{URL: u, Reason: reason, Depth: depth})
}
