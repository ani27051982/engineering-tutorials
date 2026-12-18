package main

import (
	"path/filepath"
	"regexp"
	"strings"
	"testing"

	"tutorials/system-design/databases/replication-read-replicas/internal/clitest"
)

// realTime matches the two figures of the failover step that depend on the
// real clock: how many writes were refused and how long the failover took.
var realTime = regexp.MustCompile(`after \d+ refused attempt\(s\)(.*), \d+ ms after the crash`)

// TestDemo runs the demo and compares what it prints with
// testdata/demo.golden, with the real-time figures masked. The demo checks
// itself, so the golden output also has no CHECK FAILED line.
func TestDemo(t *testing.T) {
	out := clitest.Run(t, main)
	if strings.Contains(out, "CHECK FAILED") {
		t.Errorf("the demo's own checks failed:\n%s", out)
	}
	got := realTime.ReplaceAllString(out, "after N refused attempt(s)$1, N ms after the crash")
	clitest.Golden(t, got, filepath.Join("testdata", "demo.golden"))
}
