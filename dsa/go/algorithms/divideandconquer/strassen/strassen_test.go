// Unit tests for strassen.go in the strassen package.
//
// Author: Animesh Kumar Dubey

package strassen

import (
	"errors"
	"math/rand"
	"reflect"
	"testing"
)

func naive(a, b [][]int) [][]int {
	c := make([][]int, len(a))
	for i := range a {
		c[i] = make([]int, len(b[0]))
		for j := range b[0] {
			for k := range b {
				c[i][j] += a[i][k] * b[k][j]
			}
		}
	}
	return c
}

func TestStrassen(t *testing.T) {
	cases := []struct {
		name string
		a, b [][]int
		want [][]int
	}{
		{"1x1", [][]int{{3}}, [][]int{{-4}}, [][]int{{-12}}},
		{"2x2", [][]int{{1, 2}, {3, 4}}, [][]int{{5, 6}, {7, 8}}, [][]int{{19, 22}, {43, 50}}},
		{"3x3 padded to 4", [][]int{{1, 2, 3}, {4, 5, 6}, {7, 8, 9}}, [][]int{{9, 8, 7}, {6, 5, 4}, {3, 2, 1}},
			[][]int{{30, 24, 18}, {84, 69, 54}, {138, 114, 90}}},
		{"row times column", [][]int{{1, 2, 3}}, [][]int{{4}, {5}, {6}}, [][]int{{32}}},
		{"column times row", [][]int{{1}, {2}}, [][]int{{3, 4, 5}}, [][]int{{3, 4, 5}, {6, 8, 10}}},
	}
	for _, c := range cases {
		got, err := Strassen(c.a, c.b)
		if err != nil || !reflect.DeepEqual(got, c.want) {
			t.Errorf("%s: got %v, %v; want %v", c.name, got, err, c.want)
		}
	}
}

func TestStrassenMatchesNaive(t *testing.T) {
	rng := rand.New(rand.NewSource(9))
	for trial := 0; trial < 100; trial++ {
		r, k, c := 1+rng.Intn(9), 1+rng.Intn(9), 1+rng.Intn(9)
		a, b := make([][]int, r), make([][]int, k)
		for i := range a {
			a[i] = make([]int, k)
			for j := range a[i] {
				a[i][j] = rng.Intn(21) - 10
			}
		}
		for i := range b {
			b[i] = make([]int, c)
			for j := range b[i] {
				b[i][j] = rng.Intn(21) - 10
			}
		}
		got, err := Strassen(a, b)
		if err != nil || !reflect.DeepEqual(got, naive(a, b)) {
			t.Fatalf("%v x %v: got %v, %v; want %v", a, b, got, err, naive(a, b))
		}
	}
}

func TestStrassenErrors(t *testing.T) {
	cases := []struct {
		a, b [][]int
		want error
	}{
		{nil, [][]int{{1}}, ErrEmptyMatrix},
		{[][]int{{}}, [][]int{{1}}, ErrEmptyMatrix},
		{[][]int{{1}}, nil, ErrEmptyMatrix},
		{[][]int{{1, 2}, {3}}, [][]int{{1}, {2}}, ErrRaggedMatrix},
		{[][]int{{1}}, [][]int{{1, 2}, {3}}, ErrRaggedMatrix},
		{[][]int{{1, 2}}, [][]int{{1, 2}}, ErrDimensionMismatch},
	}
	for _, c := range cases {
		if _, err := Strassen(c.a, c.b); !errors.Is(err, c.want) {
			t.Errorf("Strassen(%v, %v) error = %v, want %v", c.a, c.b, err, c.want)
		}
	}
}
