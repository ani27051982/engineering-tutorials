//go:build regression

// Regression tests: algorithms dynamicprogramming matrixchainmultiplication
// fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"testing"

	"tutorials/dsa/algorithms/dynamicprogramming/matrixchainmultiplication"
)

// TestMoreFixtureDynamicProgrammingMatrixChain runs the "matrix_chain" key
// of algorithms/dynamicprogramming.json; error cases have "error" in both
// cost and parenthesization.
func TestMoreFixtureDynamicProgrammingMatrixChain(t *testing.T) {
	var f struct {
		MatrixChain []struct {
			Name             string          `json:"name"`
			Dims             []int           `json:"dims"`
			Cost             json.RawMessage `json:"cost"`
			Parenthesization json.RawMessage `json:"parenthesization"`
		} `json:"matrix_chain"`
	}
	loadFixture(t, "algorithms/dynamicprogramming.json", &f)
	if len(f.MatrixChain) == 0 {
		t.Fatal("no matrix_chain cases")
	}
	for _, c := range f.MatrixChain {
		t.Run(c.Name, func(t *testing.T) {
			got, err := matrixchainmultiplication.MatrixChain(c.Dims)
			moreCheck(t, "cost", got.Cost, err, c.Cost)
			moreCheck(t, "parenthesization", got.Parenthesization, err, c.Parenthesization)
		})
	}
}
