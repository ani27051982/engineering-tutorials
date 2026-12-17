// Runnable examples for the rangequery package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package rangequery_test

import (
	"fmt"

	"tutorials/dsa/datastructures/rangequery"
)

// Example answers the same range queries with both trees.
func Example() {
	values := []int{5, 2, 8, 1, 9, 3}
	seg := rangequery.NewSegmentTree(values)
	fen := rangequery.NewFenwickTree(values)

	sum, _ := seg.RangeSum(1, 4)
	low, _ := seg.RangeMin(1, 4)
	fsum, _ := fen.RangeSum(1, 4)
	fmt.Println(sum, low, fsum)

	_ = seg.Update(3, 10) // assignment: a[3] = 10
	_ = fen.Add(3, 9)     // increment:  a[3] += 9, same result
	sum, _ = seg.RangeSum(1, 4)
	low, _ = seg.RangeMin(1, 4)
	prefix, _ := fen.PrefixSum(3) // inclusive: a[0] + ... + a[3]
	fmt.Println(sum, low, prefix, fen.ToSlice())
	// Output:
	// 20 1 20
	// 29 2 25 [5 2 8 10 9 3]
}
