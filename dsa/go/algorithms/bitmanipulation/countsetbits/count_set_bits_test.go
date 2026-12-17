// Unit tests for count_set_bits.go in the countsetbits package.
//
// Author: Animesh Kumar Dubey

package countsetbits

import (
	"errors"
	"math/bits"
	"math/rand"
	"testing"
)

func TestCountSetBits(t *testing.T) {
	cases := map[int64]int{0: 0, 1: 1, 2: 1, 3: 2, 7: 3, 8: 1, 255: 8, 1 << 30: 1, 1<<31 - 1: 31}
	for n, want := range cases {
		if got, err := CountSetBits(n); err != nil || got != want {
			t.Errorf("CountSetBits(%d) = %d, %v; want %d", n, got, err, want)
		}
	}
}

func TestCountSetBitsMatchesOnesCount(t *testing.T) {
	rng := rand.New(rand.NewSource(1))
	for i := 0; i < 1000; i++ {
		n := rng.Int63n(1 << 31)
		if got, _ := CountSetBits(n); got != bits.OnesCount64(uint64(n)) {
			t.Fatalf("CountSetBits(%d) = %d", n, got)
		}
	}
}

func TestCountSetBitsOutOfRange(t *testing.T) {
	for _, n := range []int64{-1, 1 << 31, -(1 << 31)} {
		if _, err := CountSetBits(n); !errors.Is(err, ErrOutOfRange) {
			t.Errorf("CountSetBits(%d) error = %v", n, err)
		}
	}
}
