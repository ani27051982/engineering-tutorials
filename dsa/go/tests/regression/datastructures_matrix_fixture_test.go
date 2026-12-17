//go:build regression

// Regression tests: datastructures matrix fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"testing"

	"tutorials/dsa/datastructures/matrix"
)

// DSMatrixCase is the shape of every key of matrix.json.
type DSMatrixCase struct {
	A        [][]int `json:"a"`
	B        [][]int `json:"b"`
	Target   int     `json:"target"`
	Expected any     `json:"expected"`
}

// TestDSFixtureMatrix replays every key of datastructures/matrix.json.
func TestDSFixtureMatrix(t *testing.T) {
	functions := map[string]func(c DSMatrixCase) (any, error){
		"add":              func(c DSMatrixCase) (any, error) { return matrix.Add(c.A, c.B) },
		"multiply":         func(c DSMatrixCase) (any, error) { return matrix.Multiply(c.A, c.B) },
		"transpose":        func(c DSMatrixCase) (any, error) { return matrix.Transpose(c.A) },
		"rotate_clockwise": func(c DSMatrixCase) (any, error) { return matrix.RotateClockwise(c.A) },
		"spiral_order":     func(c DSMatrixCase) (any, error) { return matrix.SpiralOrder(c.A) },
		"search_sorted": func(c DSMatrixCase) (any, error) {
			row, col, err := matrix.SearchSorted(c.A, c.Target)
			return []int{row, col}, err
		},
	}
	for key, fn := range functions {
		t.Run(key, func(t *testing.T) {
			var cases []DSMatrixCase
			DSLoadKey(t, "datastructures/matrix.json", key, &cases)
			for i, c := range cases {
				if c.A == nil {
					c.A = [][]int{}
				}
				if c.B == nil {
					c.B = [][]int{}
				}
				got, err := fn(c)
				DSCheckResult(t, fmt.Sprintf("%s case %d a=%v b=%v target=%d", key, i, c.A, c.B, c.Target), got, err, c.Expected)
			}
		})
	}
}
