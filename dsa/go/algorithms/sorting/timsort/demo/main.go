// Command demo runs Timsort on a short slice (one insertion-sorted
// run), on input longer than MinRun with natural runs, and TimSortFunc to
// show stability.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/timsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"cmp"
	"fmt"

	"tutorials/dsa/algorithms/sorting/timsort"
)

type entry struct {
	key int
	tag string
}

func main() {
	fmt.Println("== Timsort ==")
	in := []int{5, 21, 7, 23, 19}
	fmt.Printf("timSort(%v) -> %v (shorter than MinRun %d: one insertion sort)\n", in, timsort.TimSort(in), timsort.MinRun)
	// Two ascending runs of 40: Timsort sorts runs then merges them.
	long := make([]int, 0, 80)
	for i := 0; i < 40; i++ {
		long = append(long, 2*i+1)
	}
	for i := 0; i < 40; i++ {
		long = append(long, 2*i)
	}
	out := timsort.TimSort(long)
	fmt.Printf("timSort(odds 1..79 then evens 0..78) -> first %v ... last %v\n", out[:6], out[len(out)-3:])
	es := []entry{{2, "a"}, {1, "b"}, {2, "c"}, {1, "d"}}
	fmt.Printf("timSortFunc by key -> %v (stable)\n", timsort.TimSortFunc(es, func(a, b entry) int { return cmp.Compare(a.key, b.key) }))
	fmt.Printf("timSort([]) -> %v (empty input)\n", timsort.TimSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
