// Unit tests for rabin_karp.go in the rabinkarp package.
//
// Author: Animesh Kumar Dubey

package rabinkarp

import (
	"errors"
	"math/rand"
	"slices"
	"strings"
	"testing"
)

func TestRabinKarpHash(t *testing.T) {
	cases := map[string]int64{
		"":            0,
		"a":           97,
		"ab":          97*256 + 98,
		"abc":         6382179,
		"hello world": 789966216,
		"cavsow":      249489309,
		"wxuuev":      249489309, // a collision with "cavsow"
	}
	for in, want := range cases {
		if got := RabinKarpHash(in); got != want {
			t.Errorf("RabinKarpHash(%q) = %d, want %d", in, got, want)
		}
	}
}

func TestRabinKarpSearch(t *testing.T) {
	cases := []struct {
		text, pattern string
		want          []int
	}{
		{"ABABDABACDABABCABAB", "ABABCABAB", []int{10}},
		{"aaaaa", "aa", []int{0, 1, 2, 3}},
		{"same", "same", []int{0}},
		{"ab", "abc", []int{}},
		{"", "a", []int{}},
		{"\xff\xfe\xff\xfe", "\xff\xfe", []int{0, 2}}, // high bytes exercise the normalisation
		{"cavsowwxuuevcavsow", "wxuuev", []int{6}},    // collisions at 0 and 12 are rejected
	}
	for _, c := range cases {
		got, err := RabinKarpSearch(c.text, c.pattern)
		if err != nil || got == nil || !slices.Equal(got, c.want) {
			t.Errorf("RabinKarpSearch(%q, %q) = %v, %v; want %v", c.text, c.pattern, got, err, c.want)
		}
	}
}

// Without verification, the colliding windows would be reported too.
func TestRabinKarpCandidatesIncludeCollisions(t *testing.T) {
	got, err := RabinKarpCandidates("cavsowwxuuevcavsow", "wxuuev")
	if err != nil || !slices.Equal(got, []int{0, 6, 12}) {
		t.Errorf("RabinKarpCandidates = %v, %v; want [0 6 12]", got, err)
	}
}

// The rolling hash of every window must equal the hash computed from scratch;
// candidates() relies on it, so compare it with a naive search.
func TestRabinKarpMatchesNaiveSearch(t *testing.T) {
	rng := rand.New(rand.NewSource(17))
	for trial := 0; trial < 300; trial++ {
		text := randomString(rng, rng.Intn(40))
		pattern := randomString(rng, 1+rng.Intn(4))
		want := []int{}
		for i := 0; i+len(pattern) <= len(text); i++ {
			if strings.HasPrefix(text[i:], pattern) {
				want = append(want, i)
			}
		}
		if got, _ := RabinKarpSearch(text, pattern); !slices.Equal(got, want) {
			t.Fatalf("%q in %q: got %v, want %v", pattern, text, got, want)
		}
	}
}

func randomString(rng *rand.Rand, n int) string {
	b := make([]byte, n)
	for i := range b {
		b[i] = "ab\xff"[rng.Intn(3)]
	}
	return string(b)
}

func TestRabinKarpEmptyPattern(t *testing.T) {
	if _, err := RabinKarpSearch("abc", ""); !errors.Is(err, ErrEmptyPattern) {
		t.Errorf("RabinKarpSearch error = %v", err)
	}
	if _, err := RabinKarpCandidates("abc", ""); !errors.Is(err, ErrEmptyPattern) {
		t.Errorf("RabinKarpCandidates error = %v", err)
	}
}
