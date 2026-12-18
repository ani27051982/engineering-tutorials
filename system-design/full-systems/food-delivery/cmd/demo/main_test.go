package main

import (
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"tutorials/system-design/full-systems/food-delivery/internal/clitest"
)

// httpRun matches the figures of section 8 that depend on how the real HTTP
// session's goroutines interleave: requests sent, final states, and polls
// rate limited. Its checks ("[ok  ] every order ended in a terminal
// state...") stay in the comparison.
var httpRun = regexp.MustCompile(`\d+ requests; orders created (\d+); final states map\[[^\]]*\]; rate limited \d+`)

// TestDemo runs the demo and compares what it prints with
// testdata/demo.golden, with those figures masked.
func TestDemo(t *testing.T) {
	out := clitest.Run(t, main)
	if !strings.Contains(out, "OK: every example ran and every check passed") {
		t.Errorf("the demo's own checks failed:\n%s", out)
	}
	got := httpRun.ReplaceAllString(out, "N requests; orders created $1; final states (masked); rate limited N")
	clitest.Golden(t, got, filepath.Join("testdata", "demo.golden"))
}
