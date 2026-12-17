// Command demo walks through the range query lesson: a Fenwick tree for
// prefix and range sums with point updates, a segment tree for range sums and
// range minimums, and the errors for a bad index and a reversed range.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/rangequery/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/rangequery"
)

func main() {
	values := []int{5, 2, 7, 1, 3, 6}

	fmt.Println("== Fenwick tree ==")
	f := rangequery.NewFenwickTree(values)
	p, _ := f.PrefixSum(3)
	s, _ := f.RangeSum(1, 4)
	fmt.Printf("build %v -> prefixSum(3) %d, rangeSum(1, 4) %d\n", f.ToSlice(), p, s)
	// Add and Update touch O(log n) nodes instead of rebuilding the sums.
	_ = f.Add(2, 10)
	_ = f.Update(0, 0)
	s, _ = f.RangeSum(0, 2)
	g, _ := f.Get(2)
	fmt.Printf("add(2, +10), update(0, 0) -> %v, get(2) %d, rangeSum(0, 2) %d\n", f.ToSlice(), g, s)
	if _, err := f.PrefixSum(6); err != nil {
		fmt.Printf("prefixSum(6) -> error: %v\n", err)
	}

	fmt.Println()
	fmt.Println("== Segment tree ==")
	t := rangequery.NewSegmentTree(values)
	sum, _ := t.RangeSum(1, 4)
	mn, _ := t.RangeMin(1, 4)
	fmt.Printf("build %v -> rangeSum(1, 4) %d, rangeMin(1, 4) %d\n", t.ToSlice(), sum, mn)
	_ = t.Update(3, 9)
	mn, _ = t.RangeMin(1, 4)
	fmt.Printf("update(3, 9) -> %v, rangeMin(1, 4) %d\n", t.ToSlice(), mn)
	// Edge case: a one-element range is just that element.
	one, _ := t.RangeMin(5, 5)
	fmt.Printf("rangeMin(5, 5) -> %d\n", one)
	if _, err := t.RangeSum(4, 1); err != nil {
		fmt.Printf("rangeSum(4, 1) -> error: %v\n", err)
	}
}
