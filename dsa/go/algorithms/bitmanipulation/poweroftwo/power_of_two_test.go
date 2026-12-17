// Unit tests for power_of_two.go in the poweroftwo package.
//
// Author: Animesh Kumar Dubey

package poweroftwo

import "testing"

func TestIsPowerOfTwo(t *testing.T) {
	cases := map[int64]bool{
		0: false, 1: true, 2: true, 3: false, 4: true, 6: false, 1024: true,
		1 << 30: true, 1<<31 - 1: false, -1: false, -2: false, -8: false,
		-(1 << 31): false, // one bit set in two's complement, but negative
	}
	for n, want := range cases {
		if got := IsPowerOfTwo(n); got != want {
			t.Errorf("IsPowerOfTwo(%d) = %v, want %v", n, got, want)
		}
	}
}

// Every 2^k below 2^31 is accepted; its neighbours 2^k + 1 (k >= 1) and
// 2^k - 1 (k >= 2) are not.
func TestIsPowerOfTwoAllPowers(t *testing.T) {
	for k := 0; k < 31; k++ {
		p := int64(1) << k
		if !IsPowerOfTwo(p) {
			t.Errorf("IsPowerOfTwo(2^%d) = false", k)
		}
		if k >= 1 && IsPowerOfTwo(p+1) {
			t.Errorf("IsPowerOfTwo(2^%d + 1) = true", k)
		}
		if k >= 2 && IsPowerOfTwo(p-1) {
			t.Errorf("IsPowerOfTwo(2^%d - 1) = true", k)
		}
	}
}
