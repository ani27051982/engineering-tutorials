package activityselection_test

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/activityselection"
)

// Example schedules talks in one room; [3, 5] may follow [1, 3].
func Example() {
	talks := [][2]int{{1, 3}, {2, 5}, {3, 5}, {6, 8}}
	picked, err := activityselection.ActivitySelection(talks)
	fmt.Println(picked, err)
	// Output:
	// [0 2 3] <nil>
}
