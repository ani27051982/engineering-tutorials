//go:build regression

// Regression tests: datastructures string fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"testing"

	dsstring "tutorials/dsa/datastructures/string"
)

// TestDSFixtureStringBuilder replays datastructures/string.json key
// "builder" (operation scripts).
func TestDSFixtureStringBuilder(t *testing.T) {
	DSRunKeyedScripts(t, "datastructures/string.json", "builder", func(DSArgs) (DSDispatcher, error) {
		b := dsstring.NewBuilder()
		return func(op string, a DSArgs) (any, error) {
			switch op {
			case "append":
				return DSNoValue(func() { b.Append(a.Str(0)) })
			case "insert":
				return DSErrOnly(b.Insert(a.Int(0), a.Str(1)))
			case "delete":
				return DSErrOnly(b.Delete(a.Int(0), a.Int(1)))
			case "char_at":
				c, err := b.CharAt(a.Int(0))
				return string(c), err
			case "reverse":
				return DSNoValue(b.Reverse)
			case "clear":
				return DSNoValue(b.Clear)
			case "length":
				return b.Length(), nil
			case "capacity":
				return b.Capacity(), nil
			case "to_string":
				return b.String(), nil
			}
			return nil, unknown(op)
		}, nil
	})
}

// DSStringCase is the shape of every function key of string.json; each key
// uses only some of the input fields.
type DSStringCase struct {
	S        string   `json:"s"`
	A        string   `json:"a"`
	B        string   `json:"b"`
	Strings  []string `json:"strings"`
	Expected any      `json:"expected"`
}

// TestDSFixtureStringFunctions replays the function keys of string.json.
func TestDSFixtureStringFunctions(t *testing.T) {
	functions := map[string]func(c DSStringCase) (any, error){
		"reverse_words": func(c DSStringCase) (any, error) { return dsstring.ReverseWords(c.S), nil },
		"is_anagram":    func(c DSStringCase) (any, error) { return dsstring.IsAnagram(c.A, c.B), nil },
		"rle_encode":    func(c DSStringCase) (any, error) { return dsstring.RLEEncode(c.S) },
		"rle_decode":    func(c DSStringCase) (any, error) { return dsstring.RLEDecode(c.S) },
		"longest_common_prefix": func(c DSStringCase) (any, error) {
			return dsstring.LongestCommonPrefix(c.Strings), nil
		},
	}
	for key, fn := range functions {
		t.Run(key, func(t *testing.T) {
			var cases []DSStringCase
			DSLoadKey(t, "datastructures/string.json", key, &cases)
			for i, c := range cases {
				got, err := fn(c)
				DSCheckResult(t, fmt.Sprintf("%s case %d %+v", key, i, c), got, err, c.Expected)
			}
		})
	}
}
