//go:build regression

// Regression tests: algorithms more helpers.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"testing"
)

// Helpers for the "more algorithms" fixture files (dynamic programming new
// keys, greedy, backtracking, divide and conquer, three sum, sliding window,
// string matching, bit manipulation, math). Their expected values are either
// a JSON value or the string "error", so the test structs keep them as
// json.RawMessage and these helpers decide which case applies. The names
// start with "more" because every file in this folder shares one package.

// moreIsError reports whether a raw fixture value is the "error" marker.
func moreIsError(raw json.RawMessage) bool {
	var s string
	return json.Unmarshal(raw, &s) == nil && s == errorMarker
}

// moreCheck compares one call's outcome with a fixture value: when want is
// "error" the call must have failed; otherwise it must have succeeded and
// got must equal want as JSON (so int, int64 and nested slices all compare
// like the fixture's numbers and lists).
func moreCheck(t *testing.T, label string, got any, err error, want json.RawMessage) {
	t.Helper()
	if moreIsError(want) {
		if err == nil {
			t.Errorf("%s: got %v, want an error", label, got)
		}
		return
	}
	if err != nil {
		t.Errorf("%s: unexpected error %v, want %s", label, err, want)
		return
	}
	var w any
	if err := json.Unmarshal(want, &w); err != nil {
		t.Fatalf("%s: decoding expected value %s: %v", label, want, err)
	}
	assertJSONEqual(t, label, got, w)
}
