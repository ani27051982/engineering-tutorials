// Unit tests for matrix.go in the matrix package.
//
// Author: Animesh Kumar Dubey

package matrix

import (
	"errors"
	"math/rand"
	"reflect"
	"slices"
	"testing"
)

func TestShape(t *testing.T) {
	for _, bad := range [][][]int{{{}}, {{1, 2}, {3}}, {{1}, {}}} {
		if _, _, err := Shape(bad); !errors.Is(err, ErrNotRectangular) {
			t.Errorf("Shape(%v): %v", bad, err)
		}
	}
	if m, n, err := Shape([][]int{}); m != 0 || n != 0 || err != nil {
		t.Errorf("Shape([]) = %d %d %v", m, n, err)
	}
	if m, n, _ := Shape([][]int{{1, 2, 3}, {4, 5, 6}}); m != 2 || n != 3 {
		t.Errorf("Shape(2x3) = %d %d", m, n)
	}
}

func TestEveryFunctionRejectsInvalidInput(t *testing.T) {
	bad := [][]int{{1, 2}, {3}}
	ok := [][]int{{1}}
	checks := map[string]error{}
	_, checks["Add a"] = Add(bad, ok)
	_, checks["Add b"] = Add(ok, bad)
	_, checks["Multiply a"] = Multiply(bad, ok)
	_, checks["Multiply b"] = Multiply(ok, bad)
	_, checks["Transpose"] = Transpose(bad)
	_, checks["Rotate"] = RotateClockwise(bad)
	_, checks["Spiral"] = SpiralOrder(bad)
	_, _, checks["Search"] = SearchSorted(bad, 1)
	for name, err := range checks {
		if !errors.Is(err, ErrNotRectangular) {
			t.Errorf("%s: %v", name, err)
		}
	}
}

func TestAddAndShapeMismatch(t *testing.T) {
	got, err := Add([][]int{{1, 2}, {3, 4}}, [][]int{{10, 20}, {30, 40}})
	if err != nil || !reflect.DeepEqual(got, [][]int{{11, 22}, {33, 44}}) {
		t.Fatalf("Add = %v, %v", got, err)
	}
	if _, err := Add([][]int{{1, 2}}, [][]int{{1}, {2}}); !errors.Is(err, ErrShapeMismatch) {
		t.Fatalf("Add 1x2 + 2x1: %v", err)
	}
	if got, err := Add([][]int{}, [][]int{}); err != nil || got == nil || len(got) != 0 {
		t.Fatalf("Add([], []) = %#v, %v", got, err)
	}
}

func TestMultiply(t *testing.T) {
	got, err := Multiply([][]int{{1, 2}, {3, 4}}, [][]int{{5, 6}, {7, 8}})
	if err != nil || !reflect.DeepEqual(got, [][]int{{19, 22}, {43, 50}}) {
		t.Fatalf("Multiply = %v, %v", got, err)
	}
	if got, err := Multiply([][]int{{1, 2, 3}}, [][]int{{4}, {5}, {6}}); err != nil || !reflect.DeepEqual(got, [][]int{{32}}) {
		t.Fatalf("1x3 * 3x1 = %v, %v", got, err)
	}
	if got, err := Multiply([][]int{}, [][]int{}); err != nil || len(got) != 0 {
		t.Fatalf("[] * [] = %v, %v", got, err)
	}
	if _, err := Multiply([][]int{{1}}, [][]int{}); !errors.Is(err, ErrInnerDimension) {
		t.Fatalf("1x1 * []: %v", err)
	}
}

func TestTransposeAndRotate(t *testing.T) {
	a := [][]int{{1, 2, 3}, {4, 5, 6}}
	if got, _ := Transpose(a); !reflect.DeepEqual(got, [][]int{{1, 4}, {2, 5}, {3, 6}}) {
		t.Fatalf("Transpose = %v", got)
	}
	if got, _ := RotateClockwise(a); !reflect.DeepEqual(got, [][]int{{4, 1}, {5, 2}, {6, 3}}) {
		t.Fatalf("RotateClockwise = %v", got)
	}
	if a[0][0] != 1 {
		t.Fatal("input modified")
	}
	// Four clockwise turns give back the original.
	m := [][]int{{1, 2}, {3, 4}, {5, 6}}
	r := m
	for i := 0; i < 4; i++ {
		r, _ = RotateClockwise(r)
	}
	if !reflect.DeepEqual(r, m) {
		t.Fatalf("four rotations = %v", r)
	}
}

func TestSpiralOrder(t *testing.T) {
	cases := []struct {
		a    [][]int
		want []int
	}{
		{[][]int{}, []int{}},
		{[][]int{{7}}, []int{7}},
		{[][]int{{1, 2, 3}}, []int{1, 2, 3}},
		{[][]int{{1}, {2}, {3}}, []int{1, 2, 3}},
		{[][]int{{1, 2, 3}, {4, 5, 6}, {7, 8, 9}}, []int{1, 2, 3, 6, 9, 8, 7, 4, 5}},
		{[][]int{{1, 2}, {3, 4}, {5, 6}}, []int{1, 2, 4, 6, 5, 3}},
	}
	for _, c := range cases {
		if got, _ := SpiralOrder(c.a); !slices.Equal(got, c.want) {
			t.Errorf("SpiralOrder(%v) = %v, want %v", c.a, got, c.want)
		}
	}
}

func TestSearchSorted(t *testing.T) {
	a := [][]int{{1, 4, 7, 11}, {2, 5, 8, 12}, {3, 6, 9, 16}, {10, 13, 14, 17}}
	for i, row := range a {
		for j, v := range row {
			if r, c, _ := SearchSorted(a, v); r != i || c != j {
				t.Fatalf("SearchSorted(%d) = (%d, %d), want (%d, %d)", v, r, c, i, j)
			}
		}
	}
	for _, missing := range []int{0, 15, 20} {
		if r, c, err := SearchSorted(a, missing); r != -1 || c != -1 || err != nil {
			t.Fatalf("SearchSorted(%d) = (%d, %d), %v", missing, r, c, err)
		}
	}
	if r, c, _ := SearchSorted([][]int{}, 1); r != -1 || c != -1 {
		t.Fatal("SearchSorted on []")
	}
	// Duplicates: the staircase walk meets the top-right-most copy first.
	if r, c, _ := SearchSorted([][]int{{1, 2, 2}, {2, 2, 3}}, 2); r != 0 || c != 2 {
		t.Fatalf("first met copy = (%d, %d), want (0, 2)", r, c)
	}
}

// TestSearchSortedFindsEveryValueOnRandomMatrices builds sorted matrices
// as prefix sums of non-negative steps.
func TestSearchSortedFindsEveryValueOnRandomMatrices(t *testing.T) {
	rng := rand.New(rand.NewSource(18))
	for round := 0; round < 100; round++ {
		m, n := 1+rng.Intn(5), 1+rng.Intn(5)
		a := make([][]int, m)
		for i := range a {
			a[i] = make([]int, n)
			for j := range a[i] {
				up, left := 0, 0
				if i > 0 {
					up = a[i-1][j]
				}
				if j > 0 {
					left = a[i][j-1]
				}
				a[i][j] = max(up, left) + rng.Intn(3)
			}
		}
		for target := -1; target <= a[m-1][n-1]+1; target++ {
			r, c, _ := SearchSorted(a, target)
			present := slices.ContainsFunc(a, func(row []int) bool { return slices.Contains(row, target) })
			if present != (r >= 0) || (r >= 0 && a[r][c] != target) {
				t.Fatalf("SearchSorted(%v, %d) = (%d, %d)", a, target, r, c)
			}
		}
	}
}
