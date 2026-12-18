package main

import (
	"path/filepath"
	"strings"
	"testing"

	"tutorials/system-design/databases/replication-read-replicas/internal/clitest"
)

// TestGoldenFilesAreUpToDate regenerates the golden files into a temporary
// folder and checks they match the committed ones byte for byte.
func TestGoldenFilesAreUpToDate(t *testing.T) {
	dir := t.TempDir()
	out := clitest.Run(t, main, "-out", dir)
	if !strings.Contains(out, "wrote "+dir) {
		t.Fatalf("output does not list the written files:\n%s", out)
	}
	clitest.SameFiles(t, filepath.Join("..", "..", "tests", "regression", "golden"), dir)
}
