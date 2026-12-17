// Unit tests for traps.go: session ids, deep and repeating paths, and the
// per-pattern cap that stops an endless calendar.
//
// Author: Animesh Kumar Dubey

package crawler

import (
	"fmt"
	"strings"
	"testing"
)

func TestCleanRemovesSessionIDs(t *testing.T) {
	g := NewTrapGuard(TrapConfig{})
	cases := map[string]string{
		"http://s.test/cart?PHPSESSID=abc123&item=7":    "http://s.test/cart?item=7",
		"http://s.test/page;jsessionid=0A1B2C3D":        "http://s.test/page",
		"http://s.test/?sid=99":                         "http://s.test/",
		"http://s.test/list?page=2&sort=asc":            "http://s.test/list?page=2&sort=asc",
		"http://s.test/a;jsessionid=X?sessionid=Y&id=1": "http://s.test/a?id=1",
	}
	for in, want := range cases {
		if got := g.Clean(in); got != want {
			t.Errorf("Clean(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestStructureRefusesDeepRepeatingAndLongURLs(t *testing.T) {
	g := NewTrapGuard(TrapConfig{MaxPathDepth: 6})
	cases := map[string]string{
		"http://s.test/a/b/c/":                       "",
		"http://s.test/1/2/3/4/5/6/7/":               SkipTrapDepth,
		"http://s.test/docs/img/docs/img/docs/img/":  SkipTrapRepeat,
		"http://s.test/" + strings.Repeat("x", 300):  SkipTrapLength,
		"http://s.test/2026/01/01/post-about-crawls": "",
	}
	for in, want := range cases {
		if got := g.Structure(in); got != want {
			t.Errorf("Structure(%q) = %q, want %q", in[:min(len(in), 60)], got, want)
		}
	}
	if g.Trapped[SkipTrapDepth] != 1 || g.Trapped[SkipTrapRepeat] != 1 || g.Trapped[SkipTrapLength] != 1 {
		t.Fatalf("counts %v", g.Trapped)
	}
}

func TestShapeGroupsGeneratedPages(t *testing.T) {
	a := Shape("http://s.test/calendar?month=7&year=2026")
	b := Shape("http://s.test/calendar?month=12&year=2031")
	if a != b || a != "/calendar?month=#&year=#" {
		t.Fatalf("shapes %q %q", a, b)
	}
	if s := Shape("http://s.test/events/2026/07/"); s != "/events/#/#/" {
		t.Fatal(s)
	}
}

func TestShapeKeepsIDsInsideSegments(t *testing.T) {
	g := NewTrapGuard(TrapConfig{MaxPerPattern: 10})
	for i := 0; i < 100; i++ {
		if r := g.Admit(fmt.Sprintf("http://s.test/p%d", i)); r != "" {
			t.Fatalf("/p%d refused: ordinary pages with ids are not a trap", i)
		}
	}
	if Shape("http://s.test/blog/post-1") != "/blog/post-1" {
		t.Fatal(Shape("http://s.test/blog/post-1"))
	}
}

func TestPatternCapStopsAnEndlessCalendar(t *testing.T) {
	g := NewTrapGuard(TrapConfig{MaxPerPattern: 10})
	admitted := 0
	for m := 1; m <= 1000; m++ {
		if g.Admit(fmt.Sprintf("http://s.test/calendar?month=%d", m)) == "" {
			admitted++
		}
	}
	if admitted != 10 || g.Trapped[SkipTrapPattern] != 990 {
		t.Fatalf("admitted %d trapped %v", admitted, g.Trapped)
	}
	// Another host has its own budget for the same shape.
	if g.Admit("http://other.test/calendar?month=1") != "" {
		t.Fatal("cap must be per host")
	}
}
