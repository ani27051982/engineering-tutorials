//go:build regression

// Regression tests: fixtures.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

// languageRoot walks up from the test's working directory (the package
// directory, by Go's rules) to the folder holding go.mod, i.e. designpatterns/go.
func languageRoot(t *testing.T) string {
	t.Helper()
	dir, err := os.Getwd()
	if err != nil {
		t.Fatal(err)
	}
	for {
		if _, err := os.Stat(filepath.Join(dir, "go.mod")); err == nil {
			return dir
		}
		parent := filepath.Dir(dir)
		if parent == dir {
			t.Fatal("go.mod not found above the test directory")
		}
		dir = parent
	}
}

// loadFixture decodes ../fixtures/regression/<name>.json (relative to the
// language folder, as CONTRIBUTING.md specifies) into v.
func loadFixture(t *testing.T, name string, v any) {
	t.Helper()
	path := filepath.Join(languageRoot(t), "..", "fixtures", "regression", name+".json")
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("read fixture: %v", err)
	}
	if err := json.Unmarshal(data, v); err != nil {
		t.Fatalf("decode %s: %v", path, err)
	}
}

// errorMarker is the fixture encoding of "the operation must fail".
const errorMarker = "error"
