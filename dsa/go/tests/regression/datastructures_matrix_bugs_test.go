//go:build regression

// Regression tests: datastructures matrix bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"errors"
	"reflect"
	"slices"
	"testing"

	"tutorials/dsa/datastructures/matrix"
)

// Named bug regressions for the matrix lesson.

// Bug (spiral_single_row_or_column_not_repeated): without the guards for a
// single remaining row or column, its elements came out twice.
func TestDSSpiralSingleRowOrColumnNotRepeated(t *testing.T) {
	wide := [][]int{{1, 2, 3, 4}, {5, 6, 7, 8}, {9, 10, 11, 12}}
	if got, _ := matrix.SpiralOrder(wide); !slices.Equal(got, []int{1, 2, 3, 4, 8, 12, 11, 10, 9, 5, 6, 7}) {
		t.Fatalf("SpiralOrder(3x4) = %v", got)
	}
	tall := [][]int{{1, 2, 3}, {4, 5, 6}, {7, 8, 9}, {10, 11, 12}}
	if got, _ := matrix.SpiralOrder(tall); !slices.Equal(got, []int{1, 2, 3, 6, 9, 12, 11, 10, 7, 4, 5, 8}) {
		t.Fatalf("SpiralOrder(4x3) = %v", got)
	}
}

// Bug (rotate_clockwise_rectangular_swaps_dimensions): rotating in place (or
// into an m x n result) only works for square matrices.
func TestDSRotateClockwiseRectangularSwapsDimensions(t *testing.T) {
	got, err := matrix.RotateClockwise([][]int{{1, 2, 3}, {4, 5, 6}})
	want := [][]int{{4, 1}, {5, 2}, {6, 3}}
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Fatalf("RotateClockwise(2x3) = %v, %v; want %v", got, err, want)
	}
}

// Bug (multiply_checks_inner_dimensions): comparing rows(a) with rows(b)
// instead of cols(a) with rows(b) accepted 2x3 times 2x3 and rejected
// 2x3 times 3x2.
func TestDSMultiplyChecksInnerDimensions(t *testing.T) {
	a := [][]int{{1, 2, 3}, {4, 5, 6}}
	if _, err := matrix.Multiply(a, a); !errors.Is(err, matrix.ErrInnerDimension) {
		t.Fatalf("2x3 times 2x3: %v, want ErrInnerDimension", err)
	}
	got, err := matrix.Multiply(a, [][]int{{1, 0}, {0, 1}, {1, 1}})
	if want := [][]int{{4, 5}, {10, 11}}; err != nil || !reflect.DeepEqual(got, want) {
		t.Fatalf("2x3 times 3x2 = %v, %v; want %v", got, err, want)
	}
}
