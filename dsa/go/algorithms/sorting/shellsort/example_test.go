// Runnable examples for the shellsort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package shellsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/shellsort"
)

// Example sorts a reversed list, where the big early gaps pay off.
func Example() {
	fmt.Println(shellsort.ShellSort([]int{8, 7, 6, 5, 4, 3, 2, 1}))
	// Output:
	// [1 2 3 4 5 6 7 8]
}
