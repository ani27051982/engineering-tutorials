// Package testsite is the small web site the crawler is tested against. The
// integration tests serve it over real HTTP with httptest; the golden files
// serve it in-process (crawler.HandlerFetcher) so their URLs have no random
// port. Both crawl the very same pages.
//
// The site contains every case a crawler must handle: robots.txt rules
// (with an Allow inside a Disallow and a "$" pattern), a fragment and a
// tracking parameter that do not create new URLs, an off-site link, a
// mailto: link, a redirect to a page already known, a 404, an exact copy
// and a near copy of a blog post, a nofollow link and a nofollow page, a
// deep archive, and a calendar trap whose "next month" link never ends.
//
// Author: Animesh Kumar Dubey
package testsite

import (
	"fmt"
	"net/http"
	"strconv"
	"strings"
	"sync"
)

// Robots is the site's robots.txt.
const Robots = `# robots.txt for the tutorial site
User-agent: *
Disallow: /private/
Allow: /private/press.html
Disallow: /*.pdf$
Crawl-delay: 2

User-agent: BadBot
Disallow: /
`

// PostOne is the body text of /blog/post-1. The copy and the printer
// friendly page reuse it.
const PostOne = `Our first post explains how a web crawler decides what to fetch next.
The crawler keeps a frontier of URLs grouped by host and waits between two
requests to the same host so that a small server is never overloaded. Every
link is normalised before it is stored, which means that a fragment, a
default port or a different order of query parameters does not create a new
page. Pages with the same text are recognised by a content hash, and pages
that are almost the same are recognised by a similarity hash.`

// PostTwo is the body text of /blog/post-2.
const PostTwo = `The second post is about robots.txt. A site lists the paths a crawler
may not visit, can make an exception with an Allow line, and may ask for a
delay between requests. The most specific rule wins, and when no rule
matches the path may be fetched. If the file cannot be fetched because the
server fails, a careful crawler assumes that nothing is allowed.`

var pages = map[string]string{
	"/": page("Tutorial site", `<h1>Welcome</h1>
<p>A small site for testing the crawler.</p>
<ul>
<li><a href="/about">About</a></li>
<li><a href="/about#team">The team</a></li>
<li><a href="/blog/">Blog</a></li>
<li><a href="/private/secret.html">Secret</a></li>
<li><a href="/private/press.html">Press kit</a></li>
<li><a href="/docs/manual.pdf">Manual (PDF)</a></li>
<li><a href="https://example.org/">Somewhere else</a></li>
<li><a href="mailto:hello@site.test">Write to us</a></li>
<li><a href="/old-about">Old about page</a></li>
<li><a href="/missing">A broken link</a></li>
<li><a href="/calendar?month=1">Calendar</a></li>
<li><a href="/ads" rel="nofollow">Sponsored</a></li>
</ul>`),
	"/about": page("About us", `<h1>About us</h1>
<p>We write tutorials about system design. The team is small.</p>
<a href="/">Home</a> <a href="/blog/?utm_source=about">Our blog</a>
<a href="/site-map">Site map</a>`),
	"/site-map": `<!doctype html><html><head><title>Site map</title>
<meta name="robots" content="noindex, nofollow"></head>
<body><p>Every page of the site.</p><a href="/hidden">Hidden page</a></body></html>`,
	"/blog/": `<!doctype html><html><head><title>Blog</title><base href="/blog/"></head><body>
<h1>Blog</h1>
<!-- <a href="draft">a commented-out draft is not a link</a> -->
<a href="post-1">First post</a>
<a href="post-2">Second post</a>
<a href="post-1-copy">First post (mirror)</a>
<a href="post-1-print">First post (print)</a>
<a href="archive/">Archive</a>
<script>var next = "<a href='/script-link'>";</script>
</body></html>`,
	"/blog/post-1":      page("How a crawler decides", "<article><p>"+PostOne+"</p></article>\n<a href=\"/blog/\">Back</a>"),
	"/blog/post-1-copy": page("Mirror", "<div>\n<p>"+strings.ReplaceAll(PostOne, "\n", " ")+"</p>\n</div>\n<a href='/blog/'>Back</a>"),
	"/blog/post-1-print": page("How a crawler decides (print)",
		"<p>Printer friendly version. Printed on 1 December.</p><p>"+PostOne+"</p>\n<a href=\"/blog/\">Back</a>"),
	"/blog/post-2":                page("Robots", "<article><p>"+PostTwo+"</p></article>\n<a href=\"/blog/\">Back</a>"),
	"/blog/archive/":              page("Archive", `<h1>Archive</h1><a href="2019/">2019</a>`),
	"/blog/archive/2019/":         page("2019", `<h1>2019</h1><a href="old-post">An old post</a>`),
	"/blog/archive/2019/old-post": page("Old post", `<p>From long ago.</p>`),
	"/private/press.html":         page("Press kit", `<p>Logos and photos for the press.</p><a href="/">Home</a>`),
	"/private/secret.html":        page("Secret", `<p>Nobody should crawl this.</p>`),
	"/hidden":                     page("Hidden", `<p>Only linked from a nofollow page.</p>`),
	"/ads":                        page("Ads", `<p>Only linked with rel=nofollow.</p>`),
	"/docs/manual.pdf":            "%PDF-1.4 not really a pdf",
}

func page(title, body string) string {
	return "<!doctype html>\n<html><head><title>" + title + "</title></head>\n<body>\n" + body + "\n</body></html>\n"
}

// Site serves the pages and records every request it receives.
type Site struct {
	mu       sync.Mutex
	requests []Request
}

// Request is one request the site received.
type Request struct {
	Path      string // path and query
	UserAgent string
	RequestID string // the crawler's X-Request-Id, to join the two logs
}

// New returns the site.
func New() *Site { return &Site{} }

// Requests returns every request received so far, in order.
func (s *Site) Requests() []Request {
	s.mu.Lock()
	defer s.mu.Unlock()
	return append([]Request(nil), s.requests...)
}

// Paths returns just the paths of Requests.
func (s *Site) Paths() []string {
	var out []string
	for _, r := range s.Requests() {
		out = append(out, r.Path)
	}
	return out
}

// ServeHTTP implements http.Handler.
func (s *Site) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	s.requests = append(s.requests, Request{Path: r.URL.RequestURI(), UserAgent: r.Header.Get("User-Agent"),
		RequestID: r.Header.Get("X-Request-Id")})
	s.mu.Unlock()

	switch p := r.URL.Path; {
	case p == "/robots.txt":
		w.Header().Set("Content-Type", "text/plain")
		fmt.Fprint(w, Robots)
	case p == "/old-about":
		http.Redirect(w, r, "/about", http.StatusMovedPermanently)
	case p == "/calendar":
		// The trap: every month links to the next one, forever.
		month, err := strconv.Atoi(r.URL.Query().Get("month"))
		if err != nil {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		fmt.Fprint(w, page(fmt.Sprintf("Calendar, month %d", month),
			fmt.Sprintf(`<p>Month %d: talk %d, workshop %d, meetup %d.</p><a href="/calendar?month=%d">Next month</a>`,
				month, month*7, month*11+3, month*13+5, month+1)))
	case p == "/docs/manual.pdf":
		w.Header().Set("Content-Type", "application/pdf")
		fmt.Fprint(w, pages[p])
	default:
		body, ok := pages[p]
		if !ok {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		fmt.Fprint(w, body)
	}
}
