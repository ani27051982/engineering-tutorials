// Unit tests for sieve.go in the sieve package.
//
// Author: Animesh Kumar Dubey

package sieve

import (
	"slices"
	"testing"
)

func TestSieve(t *testing.T) {
	cases := map[int][]int{
		-5: {},
		0:  {},
		1:  {},
		2:  {2},
		3:  {2, 3},
		10: {2, 3, 5, 7},
		30: {2, 3, 5, 7, 11, 13, 17, 19, 23, 29},
	}
	for n, want := range cases {
		if got := Sieve(n); got == nil || !slices.Equal(got, want) {
			t.Errorf("Sieve(%d) = %v, want %v", n, got, want)
		}
	}
}

// n itself is included when prime; the counts match pi(n).
func TestSieveCounts(t *testing.T) {
	if got := Sieve(97); got[len(got)-1] != 97 || len(got) != 25 {
		t.Errorf("Sieve(97) ends %d, has %d primes", got[len(got)-1], len(got))
	}
	if got := len(Sieve(100_000)); got != 9592 {
		t.Errorf("pi(100000) = %d, want 9592", got)
	}
}

func TestSieveAgreesWithTrialDivision(t *testing.T) {
	isPrime := func(x int) bool {
		if x < 2 {
			return false
		}
		for d := 2; d*d <= x; d++ {
			if x%d == 0 {
				return false
			}
		}
		return true
	}
	want := []int{}
	for x := 0; x <= 2000; x++ {
		if isPrime(x) {
			want = append(want, x)
		}
	}
	if got := Sieve(2000); !slices.Equal(got, want) {
		t.Error("Sieve(2000) differs from trial division")
	}
}
