// Tests of the golden files: they are up to date, and errors are reported.
//
// Author: Animesh Kumar Dubey

package main

import (
	"os"
	"path/filepath"
	"testing"

	"tutorials/system-design/scalability/cell-based-architecture/internal/clitest"
	"tutorials/system-design/scalability/cell-based-architecture/internal/scenarios"
)

// It writes the files somewhere else and compares them with the committed
// ones, byte for byte.
func TestGoldenFilesAreUpToDate(t *testing.T) {
	dir := filepath.Join(t.TempDir(), "new")
	clitest.Run(t, main, "-out", dir)
	for _, name := range scenarios.Names {
		got, err := os.ReadFile(filepath.Join(dir, name+".json"))
		if err != nil {
			t.Fatal(err)
		}
		want, err := os.ReadFile(filepath.Join("..", "..", "tests", "regression", "golden", name+".json"))
		if err != nil || string(got) != string(want) {
			t.Errorf("%s.json has changed (%v); run make golden if that is intended", name, err)
		}
	}
}

func TestGoldenReportsABadFolder(t *testing.T) {
	file := filepath.Join(t.TempDir(), "file")
	if err := os.WriteFile(file, nil, 0o600); err != nil {
		t.Fatal(err)
	}
	if write(file) == nil {
		t.Error("wrote into a file")
	}
	dir := t.TempDir()
	if err := os.Mkdir(filepath.Join(dir, scenarios.Names[0]+".json"), 0o755); err != nil {
		t.Fatal(err)
	}
	if write(dir) == nil {
		t.Error("wrote over a folder")
	}
}
