// Unit tests for linear_search.go in the linearsearch package.
//
// Author: Animesh Kumar Dubey

package linearsearch

import "testing"

func TestLinearSearch(t *testing.T) {
	xs := []int{4, 2, 7, 2}
	if LinearSearch(xs, 2) != 1 || LinearSearch(xs, 9) != -1 || LinearSearch([]int{}, 1) != -1 {
		t.Fatal("LinearSearch returned a wrong index")
	}
	if LinearSearch([]string{"a", "b"}, "b") != 1 {
		t.Fatal("LinearSearch on strings")
	}
	if LinearSearch[int](nil, 0) != -1 {
		t.Fatal("LinearSearch on nil")
	}
}
