// Unit tests for the mergesort package: example func.
//
// Author: Animesh Kumar Dubey

package mergesort_test

import (
	"cmp"
	"fmt"

	"tutorials/dsa/algorithms/sorting/mergesort"
)

// ExampleMergeSortFunc sorts tasks by priority; equal priorities keep their
// order.
func ExampleMergeSortFunc() {
	type task struct {
		priority int
		name     string
	}
	tasks := []task{{2, "write"}, {1, "plan"}, {2, "test"}, {1, "read"}}
	fmt.Println(mergesort.MergeSortFunc(tasks, func(a, b task) int { return cmp.Compare(a.priority, b.priority) }))
	// Output:
	// [{1 plan} {1 read} {2 write} {2 test}]
}
