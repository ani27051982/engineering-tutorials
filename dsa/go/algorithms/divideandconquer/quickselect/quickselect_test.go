// Unit tests for quickselect.go in the quickselect package.
//
// Author: Animesh Kumar Dubey

package quickselect

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

func TestQuickselect(t *testing.T) {
	cases := []struct {
		in   []int
		k    int
		want int
	}{
		{[]int{3, 2, 1, 5, 6, 4}, 2, 2},
		{[]int{3, 2, 1, 5, 6, 4}, 1, 1},
		{[]int{3, 2, 1, 5, 6, 4}, 6, 6},
		{[]int{7}, 1, 7},
		{[]int{5, 5, 5, 5}, 3, 5},
		{[]int{3, 2, 3, 1, 2, 4, 5, 5, 6}, 4, 3},
		{[]int{-1, -10, 0}, 1, -10},
	}
	for _, c := range cases {
		orig := slices.Clone(c.in)
		if got, err := Quickselect(c.in, c.k); err != nil || got != c.want {
			t.Errorf("Quickselect(%v, %d) = %d, %v; want %d", c.in, c.k, got, err, c.want)
		}
		if !slices.Equal(orig, c.in) {
			t.Errorf("input %v was modified", orig)
		}
	}
}

func TestQuickselectAgreesWithSort(t *testing.T) {
	rng := rand.New(rand.NewSource(5))
	for trial := 0; trial < 300; trial++ {
		a := make([]int, 1+rng.Intn(30))
		for i := range a {
			a[i] = rng.Intn(10)
		}
		s := slices.Clone(a)
		slices.Sort(s)
		for k := 1; k <= len(a); k++ {
			if got, _ := Quickselect(a, k); got != s[k-1] {
				t.Fatalf("%v k=%d: got %d want %d", a, k, got, s[k-1])
			}
		}
	}
}

func TestQuickselectErrors(t *testing.T) {
	for _, c := range []struct {
		in []int
		k  int
	}{{[]int{1, 2, 3}, 0}, {[]int{1, 2, 3}, 4}, {nil, 1}, {[]int{1}, -1}} {
		if _, err := Quickselect(c.in, c.k); !errors.Is(err, ErrKOutOfRange) {
			t.Errorf("Quickselect(%v, %d) error = %v", c.in, c.k, err)
		}
	}
}
