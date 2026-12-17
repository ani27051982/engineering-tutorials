// Unit tests for robots.go in the web-crawler package.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"testing"
	"time"
)

const sampleRobots = `# comment line
User-agent: *
Disallow: /private/
Allow: /private/press.html
Disallow: /*.pdf$
Disallow: /search
Crawl-delay: 2

User-agent: BadBot
User-agent: OtherBot
Disallow: /

User-agent: FastBot
Disallow:
Crawl-delay: 0.5

Sitemap: http://example.com/sitemap.xml
`

func TestRobotsLongestMatchWins(t *testing.T) {
	p := ParseRobots(sampleRobots).For("TutorialBot/1.0")
	cases := map[string]bool{
		"/":                    true,
		"/private/":            false,
		"/private/secret.html": false,
		"/private/press.html":  true, // Allow is longer than Disallow: /private/
		"/docs/manual.pdf":     false,
		"/docs/manual.pdf?v=2": true, // "$" anchors the end
		"/search":              false,
		"/search?q=go":         false,
		"/searching":           false, // a prefix match, as the RFC says
		"/robots.txt":          true,
		"":                     true,
	}
	for path, want := range cases {
		if got := p.Allowed(path); got != want {
			t.Errorf("Allowed(%q) = %v, want %v", path, got, want)
		}
	}
	if d, ok := p.CrawlDelay(); !ok || d != 2*time.Second {
		t.Errorf("crawl delay %v %v", d, ok)
	}
}

func TestRobotsGroupSelection(t *testing.T) {
	r := ParseRobots(sampleRobots)
	for _, ua := range []string{"BadBot", "badbot/2.1", "OtherBot"} {
		if r.For(ua).Allowed("/") {
			t.Errorf("%s should be disallowed everywhere", ua)
		}
	}
	fast := r.For("FastBot")
	if !fast.Allowed("/private/secret.html") {
		t.Error("an empty Disallow allows everything, and FastBot must not inherit the * rules")
	}
	if d, _ := fast.CrawlDelay(); d != 500*time.Millisecond {
		t.Errorf("fractional crawl delay = %v", d)
	}
}

func TestRobotsTieGoesToAllow(t *testing.T) {
	p := ParseRobots("User-agent: *\nDisallow: /page\nAllow: /page\n").For("x")
	if !p.Allowed("/page") {
		t.Fatal("equal-length Allow and Disallow: Allow must win")
	}
}

func TestRobotsEdgeCases(t *testing.T) {
	if !ParseRobots("").For("x").Allowed("/anything") {
		t.Error("empty file allows everything")
	}
	if !ParseRobots("Disallow: /\n").For("x").Allowed("/") {
		t.Error("rules before any User-agent belong to no group")
	}
	if !ParseRobots("User-agent: *\nDisalow: /\nnonsense\n").For("x").Allowed("/") {
		t.Error("typos are ignored")
	}
	if _, ok := ParseRobots("User-agent: *\nCrawl-delay: soon\n").For("x").CrawlDelay(); ok {
		t.Error("an invalid crawl delay is ignored")
	}
	p := ParseRobots("User-agent: a\nDisallow: /x\n\nUser-agent: a\nDisallow: /y\nCrawl-delay: 3\n").For("a")
	if p.Allowed("/x") || p.Allowed("/y") {
		t.Error("two groups for the same agent are combined")
	}
	if DisallowAll().For("x").Allowed("/") || !AllowAll().For("x").Allowed("/") {
		t.Error("DisallowAll / AllowAll")
	}
	if !DisallowAll().For("x").Allowed("/robots.txt") {
		t.Error("robots.txt itself is always allowed")
	}
}

func TestMatchPattern(t *testing.T) {
	cases := []struct {
		pattern, s string
		want       bool
	}{
		{"/a", "/a/b", true},
		{"/a$", "/a", true},
		{"/a$", "/a/b", false},
		{"/*.php", "/x/y.php?z", true},
		{"/*.php$", "/x/y.php?z", false},
		{"/a*b*c", "/a1b2c3", true},
		{"/a*b*c$", "/a1b2c3", false},
		{"/a*b*c$", "/a1b2cc", true},
		{"*", "/anything", true},
		{"/fish*", "/Fish", false},
	}
	for _, c := range cases {
		if got := matchPattern(c.pattern, c.s); got != c.want {
			t.Errorf("matchPattern(%q, %q) = %v", c.pattern, c.s, got)
		}
	}
}
