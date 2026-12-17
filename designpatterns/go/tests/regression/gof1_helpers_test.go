//go:build regression

// Regression tests: gof1 helpers.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"testing"
)

// gof1ScriptCase is the shape shared by the gof1 fixtures (abstractfactory,
// bridge, composite, flyweight): an operation script and its results. Ops
// mix strings, numbers and booleans, so they decode as []any.
type gof1ScriptCase struct {
	Name     string            `json:"name"`
	Device   string            `json:"device"`
	Remote   string            `json:"remote"`
	Ops      [][]any           `json:"ops"`
	Expected []json.RawMessage `json:"expected"`
}

// checkResult compares got (nil, "error", an int, a string or a []string)
// with the fixture's expected value by their JSON encodings, so 5 equals
// 5.0 and an empty slice equals [].
func checkResult(t *testing.T, c gof1ScriptCase, i int, got any) {
	t.Helper()
	enc, err := json.Marshal(got)
	if err != nil {
		t.Fatalf("%s: op %d: encode %v: %v", c.Name, i, got, err)
	}
	var want, have any
	_ = json.Unmarshal(c.Expected[i], &want)
	_ = json.Unmarshal(enc, &have)
	if string(mustJSON(t, want)) != string(mustJSON(t, have)) {
		t.Errorf("%s: op %d %v = %s, want %s", c.Name, i, c.Ops[i], enc, c.Expected[i])
	}
}

func mustJSON(t *testing.T, v any) []byte {
	t.Helper()
	b, err := json.Marshal(v)
	if err != nil {
		t.Fatal(err)
	}
	return b
}

// gof1Str and gof1Num read an op argument; JSON numbers decode as float64.
func gof1Str(op []any, i int) string { return op[i].(string) }
func gof1Num(op []any, i int) int    { return int(op[i].(float64)) }
