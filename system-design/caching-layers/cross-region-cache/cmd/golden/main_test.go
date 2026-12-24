// Tests for the golden command: they run its main as a user would.
//
// Author: Animesh Kumar Dubey
package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"

	"tutorials/system-design/caching-layers/cross-region-cache/internal/clitest"
)

// TestGoldenFilesAreUpToDate regenerates the golden files into a temporary
// folder and checks they match the committed ones byte for byte.
func TestGoldenFilesAreUpToDate(t *testing.T) {
	dir := t.TempDir()
	out := clitest.Run(t, main, "-out", dir)
	if strings.Count(out, "wrote "+dir) != 9 {
		t.Fatalf("output does not list the nine written files:\n%s", out)
	}
	clitest.SameFiles(t, filepath.Join("..", "..", "tests", "regression", "golden"), dir)
}

func TestExitStatusWhenTheFolderCannotBeMade(t *testing.T) {
	file := filepath.Join(t.TempDir(), "file")
	if err := os.WriteFile(file, nil, 0o644); err != nil {
		t.Fatal(err)
	}
	code := 0
	exit = func(c int) { code = c }
	defer func() { exit = os.Exit }()
	if out := clitest.Run(t, main, "-out", filepath.Join(file, "sub")); code != 1 || out != "" {
		t.Fatalf("exit status %d, output %q", code, out)
	}
}
