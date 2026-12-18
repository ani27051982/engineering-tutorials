package main

import (
	"path/filepath"
	"testing"

	"tutorials/system-design/scalability/sticky-sessions/internal/clitest"
)

// TestDemo runs the demo and compares what it prints with testdata/demo.golden.
func TestDemo(t *testing.T) {
	clitest.Golden(t, clitest.Run(t, main), filepath.Join("testdata", "demo.golden"))
}
