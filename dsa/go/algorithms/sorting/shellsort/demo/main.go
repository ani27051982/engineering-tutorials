// Command demo runs Shell sort on a small slice and on a longer
// reversed slice, where its gapped passes beat plain insertion sort.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/sorting/shellsort/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/shellsort"
)

func main() {
	fmt.Println("== Shell sort ==")
	in := []int{23, 12, 1, 8, 34, 54, 2, 3}
	fmt.Printf("shellSort(%v) -> %v\n", in, shellsort.ShellSort(in))
	rev := make([]int, 20)
	for i := range rev {
		rev[i] = 20 - i
	}
	// Large gaps move far-away elements early, so the final gap-1 pass is short.
	fmt.Printf("shellSort(20..1) -> %v\n", shellsort.ShellSort(rev))
	fmt.Printf("shellSort(strings) -> %v\n", shellsort.ShellSort([]string{"zeta", "eta", "beta"}))
	fmt.Printf("shellSort([]) -> %v (empty input)\n", shellsort.ShellSort([]int{}))
	fmt.Println("errors -> none: sorting cannot fail, every input has a sorted order")
}
