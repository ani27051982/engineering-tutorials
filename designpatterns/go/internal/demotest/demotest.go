// Package demotest checks a lesson's demo: it runs the demo's main, captures
// what it prints and compares that with the golden file testdata/demo.golden
// next to the demo. A demo is part of the lesson, so a change to what it
// prints should be as visible in review as a change to the code.
//
// Refresh the golden files after an intended change with
//
//	UPDATE_GOLDEN=1 go test ./...
//
// then review the diff.
//
// Author: Animesh Kumar Dubey
package demotest

import (
	"io"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

// GoldenPath is where Check reads (and, with UPDATE_GOLDEN=1, writes) the
// expected output, relative to the demo's folder.
var GoldenPath = filepath.Join("testdata", "demo.golden")

// Capture runs fn and returns everything it wrote to os.Stdout.
func Capture(t testing.TB, fn func()) string {
	t.Helper()
	r, w, err := os.Pipe()
	if err != nil {
		t.Fatalf("pipe: %v", err)
	}
	saved := os.Stdout
	os.Stdout = w
	done := make(chan string)
	go func() {
		b, _ := io.ReadAll(r)
		done <- string(b)
	}()
	defer func() {
		os.Stdout = saved
	}()
	fn()
	w.Close()
	out := <-done
	r.Close()
	return out
}

// Check runs the demo's main and compares its output with the golden file.
func Check(t testing.TB, main func()) {
	t.Helper()
	got := Capture(t, main)
	if strings.TrimSpace(got) == "" {
		t.Fatalf("the demo printed nothing")
	}
	if os.Getenv("UPDATE_GOLDEN") != "" {
		if err := os.MkdirAll(filepath.Dir(GoldenPath), 0o755); err != nil {
			t.Fatal(err)
		}
		if err := os.WriteFile(GoldenPath, []byte(got), 0o644); err != nil {
			t.Fatal(err)
		}
		return
	}
	want, err := os.ReadFile(GoldenPath)
	if err != nil {
		t.Fatalf("read %s: %v (create it with UPDATE_GOLDEN=1 go test)", GoldenPath, err)
	}
	if got != string(want) {
		t.Errorf("the demo's output differs from %s (refresh it with UPDATE_GOLDEN=1 go test if the change is intended)\n%s",
			GoldenPath, Diff(string(want), got))
	}
}

// Diff returns the first line where want and got differ, with its number.
func Diff(want, got string) string {
	w, g := strings.Split(want, "\n"), strings.Split(got, "\n")
	for i := 0; i < len(w) || i < len(g); i++ {
		var wl, gl string
		if i < len(w) {
			wl = w[i]
		}
		if i < len(g) {
			gl = g[i]
		}
		if wl != gl {
			return "line " + strconv.Itoa(i+1) + ":\n  want: " + wl + "\n  got:  " + gl
		}
	}
	return "(no difference)"
}
