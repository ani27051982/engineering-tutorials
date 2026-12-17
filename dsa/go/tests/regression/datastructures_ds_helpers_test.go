//go:build regression

// Regression tests: datastructures ds helpers.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"errors"
	"fmt"
	"testing"
)

// Helpers for the data-structure fixtures added in phase 2 (part DS). The
// shared runScripts in helpers_test.go reads only the "cases" key and only
// integer arguments; the new fixture files have several keys per file
// (linkedlist.json "doubly", hashtable.json "chaining", ...) and arguments
// that are strings or lists (trie words, heapify lists, constructor value
// lists). These helpers cover that, and reuse the shared loadFixture,
// assertJSONEqual and unknown. Every name starts with DS so it cannot clash
// with the other parts' helpers in this package.

// DSArgs gives typed access to the raw JSON arguments of an operation or a
// constructor. A malformed fixture stops the test with t.Fatal.
type DSArgs struct {
	t   *testing.T
	raw []json.RawMessage
}

// decode decodes argument i into v.
func (a DSArgs) decode(i int, v any) {
	a.t.Helper()
	if i >= len(a.raw) {
		a.t.Fatalf("missing argument %d (have %d)", i, len(a.raw))
	}
	if err := json.Unmarshal(a.raw[i], v); err != nil {
		a.t.Fatalf("argument %d (%s): %v", i, a.raw[i], err)
	}
}

// Int returns argument i as an int.
func (a DSArgs) Int(i int) int {
	a.t.Helper()
	var v int
	a.decode(i, &v)
	return v
}

// Bool returns argument i as a bool.
func (a DSArgs) Bool(i int) bool {
	a.t.Helper()
	var v bool
	a.decode(i, &v)
	return v
}

// Str returns argument i as a string.
func (a DSArgs) Str(i int) string {
	a.t.Helper()
	var v string
	a.decode(i, &v)
	return v
}

// Ints returns argument i as a non-nil []int.
func (a DSArgs) Ints(i int) []int {
	a.t.Helper()
	v := []int{}
	a.decode(i, &v)
	return v
}

// OptInts returns argument i as a list of ints with nulls ([]*int, nil for
// null), the shape of a level-order tree description.
func (a DSArgs) OptInts(i int) []*int {
	a.t.Helper()
	v := []*int{}
	a.decode(i, &v)
	return v
}

// DSDispatcher applies one fixture operation to the object it closes over.
// It returns (nil, nil) for a mutator, a non-nil error when the operation
// failed (recorded as "error"), and unknown(op) for an op it does not know.
type DSDispatcher func(op string, args DSArgs) (any, error)

// DSScriptCase is one operation-script case: build an object from Args,
// apply Ops in order, Expected[i] is the result of Ops[i].
type DSScriptCase struct {
	Name     string              `json:"name"`
	Args     []json.RawMessage   `json:"args"`
	Ops      [][]json.RawMessage `json:"ops"`
	Expected []any               `json:"expected"`
}

// DSLoadKey decodes the list of cases stored under key in the fixture file
// relPath (relative to dsa/fixtures/regression) into v, failing if the key
// is missing or empty.
func DSLoadKey(t *testing.T, relPath, key string, v any) {
	t.Helper()
	var file map[string]json.RawMessage
	loadFixture(t, relPath, &file)
	raw, ok := file[key]
	if !ok {
		t.Fatalf("fixture %s has no key %q", relPath, key)
	}
	if err := json.Unmarshal(raw, v); err != nil {
		t.Fatalf("decoding %s key %q: %v", relPath, key, err)
	}
	var probe []json.RawMessage
	if err := json.Unmarshal(raw, &probe); err != nil || len(probe) == 0 {
		t.Fatalf("fixture %s key %q has no cases", relPath, key)
	}
}

// DSRunKeyedScripts replays every operation-script case under key in the
// fixture file relPath, one subtest per case. newObject receives the case's
// constructor arguments (none when the case has no "args") and returns the
// dispatcher for a FRESH object. Every result is compared exactly with the
// expected value after JSON normalisation; a failed operation must produce
// an error exactly where the fixture says "error".
func DSRunKeyedScripts(t *testing.T, relPath, key string, newObject func(args DSArgs) (DSDispatcher, error)) {
	t.Helper()
	var cases []DSScriptCase
	DSLoadKey(t, relPath, key, &cases)
	for _, c := range cases {
		t.Run(c.Name, func(t *testing.T) {
			if len(c.Ops) != len(c.Expected) {
				t.Fatalf("fixture has %d ops but %d expected results", len(c.Ops), len(c.Expected))
			}
			apply, err := newObject(DSArgs{t: t, raw: c.Args})
			if err != nil {
				t.Fatalf("constructor with args %s: %v", c.Args, err)
			}
			for i, raw := range c.Ops {
				var op string
				if len(raw) == 0 || json.Unmarshal(raw[0], &op) != nil {
					t.Fatalf("op %d: missing or non-string operation name", i)
				}
				got, err := apply(op, DSArgs{t: t, raw: raw[1:]})
				if errors.Is(err, errUnknownOp) {
					t.Fatalf("op %d: %v", i, err)
				}
				if err != nil {
					got = errorMarker
				}
				assertJSONEqual(t, fmt.Sprintf("%s op %d %s", key, i, DSOpString(raw)), got, c.Expected[i])
			}
		})
	}
}

// DSCheckResult compares a function case's result with its expected value:
// an error must match "error", anything else must match exactly.
func DSCheckResult(t *testing.T, label string, got any, err error, want any) {
	t.Helper()
	if err != nil {
		got = errorMarker
	}
	assertJSONEqual(t, label, got, want)
}

// DSOpString renders a raw operation like ["insert",1,5] for messages.
func DSOpString(raw []json.RawMessage) string {
	data, _ := json.Marshal(raw)
	return string(data)
}

// DSNoValue adapts a mutator that cannot fail: it runs f and reports
// (nil, nil), the dispatcher convention for "returns nothing".
func DSNoValue(f func()) (any, error) {
	f()
	return nil, nil
}

// DSErrOnly adapts a mutator that may fail: (nil, err).
func DSErrOnly(err error) (any, error) { return nil, err }
