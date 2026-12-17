// Runnable examples for the jobsequencing package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package jobsequencing_test

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/jobsequencing"
)

// Example schedules five jobs into three unit slots.
func Example() {
	jobs := []jobsequencing.Job{{"a", 2, 100}, {"b", 1, 19}, {"c", 2, 27}, {"d", 1, 25}, {"e", 3, 15}}
	r, err := jobsequencing.JobSequencing(jobs)
	fmt.Println(r.Profit, r.Count, r.Schedule, err)
	// Output:
	// 142 3 [c a e] <nil>
}
