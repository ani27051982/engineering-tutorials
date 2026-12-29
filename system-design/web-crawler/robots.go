// Parser for robots.txt with user-agent groups, Allow and Disallow wildcard
// patterns and the Crawl-delay extension, yielding per-agent policies.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"math"
	"strconv"
	"strings"
	"time"
)

// Robots is a parsed robots.txt file (the Robots Exclusion Protocol,
// RFC 9309) with the widely supported Crawl-delay extension.
//
// It understands the four directives a polite crawler needs:
//
//	User-agent: <product token or *>   starts (or extends) a group
//	Disallow: <path pattern>           do not fetch matching paths
//	Allow: <path pattern>              exception inside a Disallow
//	Crawl-delay: <seconds>             wait between requests (not in RFC 9309)
//
// Unknown lines (Sitemap, Host, typos) are ignored, as the RFC requires.
type Robots struct {
	groups []robotsGroup
}

type robotsGroup struct {
	agents     []string // lower-cased product tokens, "*" for everyone
	rules      []robotsRule
	crawlDelay time.Duration
	hasDelay   bool
}

type robotsRule struct {
	allow   bool
	pattern string // percent-encoded the way Normalize writes a path
}

// MaxCrawlDelay caps a Crawl-delay: one request a day bothers no server, and
// a typo such as "Crawl-delay: 9999999999" must not overflow (which would
// turn the longest wait into none) or park the crawl for 300 years.
const MaxCrawlDelay = 24 * time.Hour

// ParseRobots parses the text of a robots.txt file. It never fails: a
// garbled line is skipped, so a typo cannot turn into "disallow everything".
func ParseRobots(text string) *Robots {
	r := &Robots{}
	var cur *robotsGroup
	lastWasAgent := false
	text = strings.TrimPrefix(text, "\ufeff") // a byte order mark is not part of "User-agent"
	// RFC 9309 allows CR, LF and CRLF as the end of a line.
	for _, line := range strings.FieldsFunc(text, func(r rune) bool { return r == '\n' || r == '\r' }) {
		if i := strings.IndexByte(line, '#'); i >= 0 {
			line = line[:i]
		}
		key, value, ok := strings.Cut(line, ":")
		if !ok {
			continue
		}
		key = strings.ToLower(strings.TrimSpace(key))
		value = strings.TrimSpace(value)
		switch key {
		case "user-agent":
			// Consecutive User-agent lines share one group; a User-agent
			// after rules starts a new group.
			if cur == nil || !lastWasAgent {
				r.groups = append(r.groups, robotsGroup{})
				cur = &r.groups[len(r.groups)-1]
			}
			cur.agents = append(cur.agents, strings.ToLower(value))
			lastWasAgent = true
			continue
		case "allow", "disallow":
			// Rules before any User-agent line belong to no group.
			if cur != nil {
				cur.rules = append(cur.rules, robotsRule{allow: key == "allow", pattern: robotsPath(value)})
			}
			lastWasAgent = false
		case "crawl-delay":
			if cur != nil {
				if secs, err := strconv.ParseFloat(value, 64); err == nil && secs >= 0 {
					cur.crawlDelay = time.Duration(math.Min(secs, MaxCrawlDelay.Seconds()) * float64(time.Second))
					cur.hasDelay = true
				}
			}
			lastWasAgent = false
		}
		// Any other line (Sitemap, a typo) is ignored and does not end a
		// list of User-agent lines.
	}
	return r
}

// robotsPath brings a pattern or a path to one percent-encoding (RFC 9309
// section 2.2.2), so that /%7Ejoe/ and /~joe/, or /café/ and /caf%C3%A9/,
// are the same rule.
func robotsPath(s string) string { return normalizePercent(escapeUnsafe(s)) }

// AllowAll is the policy for a host whose robots.txt is missing (4xx).
func AllowAll() *Robots { return &Robots{} }

// DisallowAll is the policy for a host whose robots.txt could not be fetched
// (5xx or a network error). RFC 9309 says to assume complete disallow: the
// site may be overloaded, and its rules are unknown.
func DisallowAll() *Robots {
	return &Robots{groups: []robotsGroup{{agents: []string{"*"}, rules: []robotsRule{{pattern: "/"}}}}}
}

// Policy is the set of rules that applies to one user agent.
type Policy struct {
	rules      []robotsRule
	crawlDelay time.Duration
	hasDelay   bool
}

// For selects the rules for userAgent. Its product token (the part before
// "/", case-insensitive, so "TutorialBot/1.0" is "tutorialbot") is matched
// against each group's User-agent lines. Every group that names the token is
// combined; only if none does are the "*" groups used. A crawler never mixes
// its own group with "*": a site that writes a group for you means it.
func (r *Robots) For(userAgent string) Policy {
	token := strings.ToLower(userAgent)
	if i := strings.IndexAny(token, "/ "); i >= 0 {
		token = token[:i]
	}
	pick := func(match func(string) bool) (Policy, bool) {
		var p Policy
		found := false
		for _, g := range r.groups {
			for _, a := range g.agents {
				if match(a) {
					found = true
					p.rules = append(p.rules, g.rules...)
					if g.hasDelay && (!p.hasDelay || g.crawlDelay > p.crawlDelay) {
						p.crawlDelay, p.hasDelay = g.crawlDelay, true
					}
					break
				}
			}
		}
		return p, found
	}
	if p, ok := pick(func(a string) bool { return a == token }); ok {
		return p
	}
	p, _ := pick(func(a string) bool { return a == "*" })
	return p
}

// Allowed reports whether the path (with its query, e.g. "/a?b=1") may be
// fetched. The most specific rule wins: the matching pattern with the most
// characters. If an Allow and a Disallow pattern are equally long, Allow
// wins. No matching rule means allowed. "/robots.txt" is always allowed.
func (p Policy) Allowed(pathAndQuery string) bool {
	if pathAndQuery == "" {
		pathAndQuery = "/"
	}
	pathAndQuery = robotsPath(pathAndQuery)
	if pathAndQuery == "/robots.txt" {
		return true
	}
	best, allowed := -1, true
	for _, r := range p.rules {
		if r.pattern == "" { // "Disallow:" with no value disallows nothing
			continue
		}
		if !matchPattern(r.pattern, pathAndQuery) {
			continue
		}
		n := len(r.pattern)
		if n > best || (n == best && r.allow) {
			best, allowed = n, r.allow
		}
	}
	return allowed
}

// CrawlDelay returns the Crawl-delay for this agent, if the site set one.
func (p Policy) CrawlDelay() (time.Duration, bool) { return p.crawlDelay, p.hasDelay }

// matchPattern matches a robots.txt path pattern: a prefix match where "*"
// matches any run of characters and a trailing "$" anchors the end.
func matchPattern(pattern, s string) bool {
	anchored := strings.HasSuffix(pattern, "$")
	if anchored {
		pattern = pattern[:len(pattern)-1]
	}
	parts := strings.Split(pattern, "*")
	// The first part must be a prefix; the rest are found left to right
	// (greedy-leftmost is correct for "*" globbing with literal parts).
	if !strings.HasPrefix(s, parts[0]) {
		return false
	}
	pos := len(parts[0])
	for i, part := range parts[1:] {
		last := i == len(parts)-2
		if last && anchored {
			// The final literal must sit at the very end.
			return len(s)-len(part) >= pos && strings.HasSuffix(s, part)
		}
		j := strings.Index(s[pos:], part)
		if j < 0 {
			return false
		}
		pos += j + len(part)
	}
	return !anchored || pos == len(s)
}
