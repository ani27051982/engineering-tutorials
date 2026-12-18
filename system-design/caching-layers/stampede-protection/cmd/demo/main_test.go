package main

import (
	"path/filepath"
	"regexp"
	"testing"

	"tutorials/system-design/caching-layers/stampede-protection/internal/clitest"
)

// busyPolls is the one figure in the demo that depends on timing: how often
// waiting requests polled a lease that another request still held.
var busyPolls = regexp.MustCompile(`(lease_requests_total\{result="busy"\}) \d+`)

// TestDemo runs the demo and compares what it prints with
// testdata/demo.golden, with the busy-poll count masked.
func TestDemo(t *testing.T) {
	got := busyPolls.ReplaceAllString(clitest.Run(t, main), "$1 N")
	clitest.Golden(t, got, filepath.Join("testdata", "demo.golden"))
}
