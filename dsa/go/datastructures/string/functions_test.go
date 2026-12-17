// Unit tests for functions.go in the string package.
//
// Author: Animesh Kumar Dubey

package string

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

func TestReverseWords(t *testing.T) {
	cases := map[string]string{
		"the sky is blue": "blue is sky the", "  hello   world  ": "world hello",
		"": "", "   ": "", "one": "one", "a,b c\td": "c\td a,b", // only ' ' separates
	}
	for in, want := range cases {
		if got := ReverseWords(in); got != want {
			t.Errorf("ReverseWords(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestIsAnagram(t *testing.T) {
	cases := []struct {
		a, b string
		want bool
	}{
		{"listen", "silent", true}, {"Listen", "silent", false}, {"", "", true},
		{"a b", "ba ", true}, {"ab", "abc", false}, {"aab", "abb", false}, {"!x", "x!", true},
	}
	for _, c := range cases {
		if got := IsAnagram(c.a, c.b); got != c.want {
			t.Errorf("IsAnagram(%q, %q) = %v", c.a, c.b, got)
		}
	}
}

// sortedEqual is the O(n log n) reference for IsAnagram.
func sortedEqual(a, b string) bool {
	x, y := []byte(a), []byte(b)
	slices.Sort(x)
	slices.Sort(y)
	return string(x) == string(y)
}

func TestIsAnagramAgainstSorting(t *testing.T) {
	rng := rand.New(rand.NewSource(16))
	for i := 0; i < 2000; i++ {
		a := make([]byte, rng.Intn(6))
		for j := range a {
			a[j] = "abAB "[rng.Intn(5)]
		}
		b := slices.Clone(a)
		rng.Shuffle(len(b), func(i, j int) { b[i], b[j] = b[j], b[i] })
		if len(b) > 0 && rng.Intn(2) == 0 {
			b[0] = "abAB "[rng.Intn(5)]
		}
		if IsAnagram(string(a), string(b)) != sortedEqual(string(a), string(b)) {
			t.Fatalf("IsAnagram(%q, %q) disagrees with sorting", a, b)
		}
	}
}

func TestRLEEncode(t *testing.T) {
	cases := map[string]string{"": "", "a": "1a", "aaabcc": "3a1b2c", "aaaaaaaaaaaa": "12a", "aAa": "1a1A1a", "  ": "2 "}
	for in, want := range cases {
		if got, err := RLEEncode(in); got != want || err != nil {
			t.Errorf("RLEEncode(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	if _, err := RLEEncode("ab1"); !errors.Is(err, ErrContainsDigit) {
		t.Errorf("RLEEncode with a digit: %v", err)
	}
}

func TestRLEDecode(t *testing.T) {
	cases := map[string]string{"": "", "1a": "a", "3a1b2c": "aaabcc", "12a": "aaaaaaaaaaaa", "2a1a": "aaa", "10 ": "          "}
	for in, want := range cases {
		if got, err := RLEDecode(in); got != want || err != nil {
			t.Errorf("RLEDecode(%q) = %q, %v; want %q", in, got, err, want)
		}
	}
	for _, bad := range []string{"a", "0a", "01a", "3", "2a3", "3ab", "99999999999999999999a"} {
		if _, err := RLEDecode(bad); !errors.Is(err, ErrMalformedRLE) {
			t.Errorf("RLEDecode(%q): %v", bad, err)
		}
	}
}

func TestRLERoundTrip(t *testing.T) {
	rng := rand.New(rand.NewSource(17))
	for i := 0; i < 500; i++ {
		s := make([]byte, rng.Intn(30))
		for j := range s {
			s[j] = "aab "[rng.Intn(4)]
		}
		enc, err := RLEEncode(string(s))
		if err != nil {
			t.Fatal(err)
		}
		if dec, err := RLEDecode(enc); dec != string(s) || err != nil {
			t.Fatalf("round trip of %q via %q = %q, %v", s, enc, dec, err)
		}
	}
}

func TestLongestCommonPrefix(t *testing.T) {
	cases := []struct {
		in   []string
		want string
	}{
		{nil, ""}, {[]string{}, ""}, {[]string{"alone"}, "alone"},
		{[]string{"flower", "flow", "flight"}, "fl"}, {[]string{"dog", "car"}, ""},
		{[]string{"Abc", "abc"}, ""}, {[]string{"same", "same"}, "same"}, {[]string{"ab", ""}, ""},
	}
	for _, c := range cases {
		if got := LongestCommonPrefix(c.in); got != c.want {
			t.Errorf("LongestCommonPrefix(%q) = %q, want %q", c.in, got, c.want)
		}
	}
}
