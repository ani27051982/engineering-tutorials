// Runnable examples for the timsort package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package timsort_test

import (
	"cmp"
	"fmt"

	"tutorials/dsa/algorithms/sorting/timsort"
)

// Example sorts data made of two sorted halves, Timsort's favourite input.
func Example() {
	fmt.Println(timsort.TimSort([]int{1, 4, 6, 9, 2, 3, 5, 8}))
	// Output:
	// [1 2 3 4 5 6 8 9]
}

// ExampleTimSortFunc sorts log lines by severity; lines of equal severity
// stay in time order.
func ExampleTimSortFunc() {
	type line struct {
		severity int
		text     string
	}
	logs := []line{{2, "disk 90%"}, {1, "login"}, {2, "slow query"}, {3, "crash"}, {1, "logout"}}
	sorted := timsort.TimSortFunc(logs, func(a, b line) int { return cmp.Compare(a.severity, b.severity) })
	for _, l := range sorted {
		fmt.Println(l.severity, l.text)
	}
	// Output:
	// 1 login
	// 1 logout
	// 2 disk 90%
	// 2 slow query
	// 3 crash
}
