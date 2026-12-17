//go:build regression

// Regression tests: helpers.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strings"
	"testing"
	"time"
)

// This file holds every helper shared by the regression suite. Later lessons
// add their own *_test.go files that CALL these helpers; they should never
// need to edit this file:
//
//	loadFixture(t, "algorithms/<category>.json", &v)       decode a fixture
//	runScripts(t, "datastructures/<topic>.json", newObj)   replay op scripts
//	  (newObj returns a dispatcher; answer an unknown op with unknown(op))
//	runSortingFixture(t, map[string]func([]int) []int{...}) sorting.json cases
//	assertJSONEqual(t, label, got, want)                   compare as JSON
//	withDeadline(t, limit, f)                              catch "went quadratic"
//
// All test files in this folder share one package, so test and helper names
// must be unique across files: name tests TestFixture<Area><Topic> and
// Test<WhatTheBugWas>.

// errorMarker is how fixtures say "this operation must fail".
const errorMarker = "error"

// errUnknownOp is returned by a dispatcher for an operation name it does not
// know. It is a bug in the test, not in the code under test, so the runner
// stops with t.Fatal instead of recording "error".
var errUnknownOp = errors.New("unknown operation")

// languageRoot returns the folder holding go.mod (dsa/go). `go test` runs
// each package in its own directory, so we walk up instead of hard-coding
// "../../" and keep fixture paths relative to the language folder, as
// CONTRIBUTING.md asks.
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

// loadFixture decodes the fixture file at relPath into v. relPath is
// relative to dsa/fixtures/regression and uses forward slashes, for example
// "algorithms/sorting.json" or "datastructures/stack.json".
//
// Decode into a struct with typed fields (int64 for big numbers) rather than
// into `any`: `any` goes through float64, which is exact only below 2^53.
func loadFixture(t *testing.T, relPath string, v any) {
	t.Helper()
	if !strings.HasSuffix(relPath, ".json") || filepath.IsAbs(relPath) {
		t.Fatalf("loadFixture: want a path like \"algorithms/sorting.json\", got %q", relPath)
	}
	path := filepath.Join(languageRoot(t), "..", "fixtures", "regression", filepath.FromSlash(relPath))
	data, err := os.ReadFile(path)
	if err != nil {
		t.Fatalf("reading fixture: %v", err)
	}
	if err := json.Unmarshal(data, v); err != nil {
		t.Fatalf("decoding %s: %v", path, err)
	}
}

// normalize turns a Go value into the shape encoding/json produces when it
// decodes into `any` (float64 numbers, []any slices, nil for null), so it can
// be compared with fixture values using reflect.DeepEqual.
func normalize(t *testing.T, v any) any {
	t.Helper()
	data, err := json.Marshal(v)
	if err != nil {
		t.Fatalf("marshal %#v: %v", v, err)
	}
	var out any
	if err := json.Unmarshal(data, &out); err != nil {
		t.Fatal(err)
	}
	return out
}

// assertJSONEqual fails the test when got and want differ after normalising.
func assertJSONEqual(t *testing.T, label string, got, want any) {
	t.Helper()
	if g, w := normalize(t, got), normalize(t, want); !reflect.DeepEqual(g, w) {
		t.Errorf("%s: got %v, want %v", label, g, w)
	}
}

// scriptFixture is the shape shared by every data-structure fixture: each
// case applies `ops` to ONE fresh object and `expected[i]` is the result of
// `ops[i]`.
type scriptFixture struct {
	Cases []struct {
		Name     string  `json:"name"`
		Ops      [][]any `json:"ops"`
		Expected []any   `json:"expected"`
	} `json:"cases"`
}

// dispatcher applies one operation (snake_case name, integer arguments) to
// the object it closes over. Mutators return (nil, nil).
type dispatcher func(op string, args []int) (any, error)

// runScripts loads the operation-script fixture at relPath (relative to
// dsa/fixtures/regression, e.g. "datastructures/stack.json") and replays
// every case against a fresh object from newObject, one subtest per case.
// An operation whose dispatcher returns a non-nil error is recorded as
// "error"; an unknown operation name stops the test (a bug in the test).
func runScripts(t *testing.T, relPath string, newObject func() dispatcher) {
	t.Helper()
	var f scriptFixture
	loadFixture(t, relPath, &f)
	if len(f.Cases) == 0 {
		t.Fatalf("fixture %s has no cases", relPath)
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			if len(c.Ops) != len(c.Expected) {
				t.Fatalf("fixture has %d ops but %d expected results", len(c.Ops), len(c.Expected))
			}
			apply := newObject()
			for i, raw := range c.Ops {
				op, args := splitOp(t, raw)
				got, err := apply(op, args)
				if errors.Is(err, errUnknownOp) {
					t.Fatalf("op %d: %v", i, err)
				}
				if err != nil {
					got = errorMarker
				}
				assertJSONEqual(t, fmt.Sprintf("op %d %v", i, raw), got, c.Expected[i])
			}
		})
	}
}

// splitOp turns ["insert", 2, 9] into ("insert", []int{2, 9}).
func splitOp(t *testing.T, raw []any) (string, []int) {
	t.Helper()
	if len(raw) == 0 {
		t.Fatal("empty operation")
	}
	op, ok := raw[0].(string)
	if !ok {
		t.Fatalf("operation name %v is not a string", raw[0])
	}
	args := make([]int, 0, len(raw)-1)
	for _, a := range raw[1:] {
		f, ok := a.(float64)
		if !ok || f != float64(int(f)) {
			t.Fatalf("argument %v of %s is not an integer", a, op)
		}
		args = append(args, int(f))
	}
	return op, args
}

// unknown builds the error for an operation a dispatcher does not support.
func unknown(op string) error { return fmt.Errorf("%w %q", errUnknownOp, op) }

// sortingFixture is the shape of algorithms/sorting.json.
type sortingFixture struct {
	Cases []struct {
		Name     string `json:"name"`
		Input    []int  `json:"input"`
		Expected []int  `json:"expected"`
	} `json:"cases"`
}

// runSortingFixture runs every case of algorithms/sorting.json against each
// function in sorters (keyed by a display name), one subtest per case, and
// checks that no sort mutates its input. A new sort's regression file calls
// it with a one-entry map.
func runSortingFixture(t *testing.T, sorters map[string]func([]int) []int) {
	t.Helper()
	var f sortingFixture
	loadFixture(t, "algorithms/sorting.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("algorithms/sorting.json has no cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			// Decoding [] gives an empty slice, but make sure of it so the
			// comparison below is about the algorithm, not the decoder.
			input := append([]int{}, c.Input...)
			original := slices.Clone(input)
			for name, sortFn := range sorters {
				assertJSONEqual(t, name, sortFn(input), c.Expected)
				if !slices.Equal(input, original) {
					t.Fatalf("%s mutated its input", name)
				}
			}
		})
	}
}

// withDeadline runs f in a goroutine and fails the test if it takes longer
// than limit. Used for "this became quadratic" bugs: without it, a regression
// would show up as a test that hangs until the global `go test` timeout.
//
// f reports a problem by returning a non-empty message instead of calling
// t.Error itself, because it may still be running after the test has ended.
func withDeadline(t *testing.T, limit time.Duration, f func() string) {
	t.Helper()
	result := make(chan string, 1) // buffered: a late f must not block forever
	go func() { result <- f() }()
	select {
	case msg := <-result:
		if msg != "" {
			t.Fatal(msg)
		}
	case <-time.After(limit):
		t.Fatalf("did not finish within %v: the algorithm has probably become quadratic", limit)
	}
}
