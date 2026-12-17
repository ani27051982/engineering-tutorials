// Unit tests for fibonacci.go in the fibonacci package.
//
// Author: Animesh Kumar Dubey

package fibonacci

import (
	"errors"
	"testing"
)

func TestFibonacciBothVariantsAgree(t *testing.T) {
	known := map[int]int64{0: 0, 1: 1, 2: 1, 10: 55, 30: 832040, 70: 190392490709135, 92: 7540113804746346429}
	for n, want := range known {
		memo, err1 := FibonacciMemo(n)
		bottom, err2 := FibonacciBottomUp(n)
		if err1 != nil || err2 != nil || memo != want || bottom != want {
			t.Errorf("F(%d): memo=%d (%v) bottom-up=%d (%v), want %d", n, memo, err1, bottom, err2, want)
		}
	}
}

func TestFibonacciErrors(t *testing.T) {
	for _, fib := range []func(int) (int64, error){FibonacciMemo, FibonacciBottomUp} {
		if _, err := fib(-1); !errors.Is(err, ErrNegativeInput) {
			t.Errorf("fib(-1) error = %v", err)
		}
		if _, err := fib(MaxFibonacci + 1); !errors.Is(err, ErrOverflow) {
			t.Errorf("fib(93) error = %v", err)
		}
	}
}
