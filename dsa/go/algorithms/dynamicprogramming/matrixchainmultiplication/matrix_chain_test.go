// Unit tests for matrix_chain.go in the matrixchainmultiplication package.
//
// Author: Animesh Kumar Dubey

package matrixchainmultiplication

import (
	"errors"
	"testing"
)

func TestMatrixChain(t *testing.T) {
	cases := []struct {
		dims  []int
		cost  int
		paren string
	}{
		{[]int{10, 20}, 0, "A1"},
		{[]int{10, 20, 30}, 6000, "(A1A2)"},
		{[]int{10, 20, 30, 40, 30}, 30000, "(((A1A2)A3)A4)"},
		{[]int{40, 20, 30, 10, 30}, 26000, "((A1(A2A3))A4)"},
		{[]int{10, 10, 10, 10}, 2000, "(A1(A2A3))"},                         // tie: smallest k
		{[]int{2, 2, 2, 2, 2}, 24, "(A1(A2(A3A4)))"},                        // tie at every level
		{[]int{30, 35, 15, 5, 10, 20, 25}, 15125, "((A1(A2A3))((A4A5)A6))"}, // CLRS
	}
	for _, c := range cases {
		got, err := MatrixChain(c.dims)
		if err != nil || got.Cost != c.cost || got.Parenthesization != c.paren {
			t.Errorf("MatrixChain(%v) = %+v, %v; want %d %q", c.dims, got, err, c.cost, c.paren)
		}
	}
}

func TestMatrixChainErrors(t *testing.T) {
	cases := []struct {
		dims []int
		want error
	}{
		{nil, ErrNoMatrix},
		{[]int{}, ErrNoMatrix},
		{[]int{5}, ErrNoMatrix},
		{[]int{10, 0, 5}, ErrNonPositiveDimension},
		{[]int{-1, 3}, ErrNonPositiveDimension},
	}
	for _, c := range cases {
		if _, err := MatrixChain(c.dims); !errors.Is(err, c.want) {
			t.Errorf("MatrixChain(%v) error = %v, want %v", c.dims, err, c.want)
		}
	}
}
