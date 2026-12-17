// Unit tests for integer_sqrt.go in the binarysearchonanswer package.
//
// Author: Animesh Kumar Dubey

package binarysearchonanswer

import (
	"errors"
	"math"
	"testing"
)

func TestIntSqrt(t *testing.T) {
	cases := map[int]int{0: 0, 1: 1, 2: 1, 3: 1, 4: 2, 15: 3, 16: 4, 17: 4, 1 << 40: 1 << 20}
	for n, want := range cases {
		if got, err := IntSqrt(n); err != nil || got != want {
			t.Errorf("IntSqrt(%d) = %d, %v; want %d", n, got, err, want)
		}
	}
	// Largest input: must not overflow while squaring mid.
	if got, _ := IntSqrt(math.MaxInt64); got != 3037000499 {
		t.Errorf("IntSqrt(MaxInt64) = %d", got)
	}
	if _, err := IntSqrt(-1); !errors.Is(err, ErrNegative) {
		t.Errorf("IntSqrt(-1) error = %v", err)
	}
}
