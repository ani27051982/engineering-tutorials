//go:build regression

package regression

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"reflect"
	"testing"
)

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

// loadFixture decodes ../fixtures/regression/<name>.json (relative to the
// language folder) into v.
func loadFixture(t *testing.T, name string, v any) {
	t.Helper()
	path := filepath.Join(languageRoot(t), "..", "fixtures", "regression", name+".json")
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

// runScripts loads the named fixture and replays every case against a fresh
// object from newObject, one subtest per case.
func runScripts(t *testing.T, fixture string, newObject func() dispatcher) {
	var f scriptFixture
	loadFixture(t, fixture, &f)
	if len(f.Cases) == 0 {
		t.Fatalf("fixture %s has no cases", fixture)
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
