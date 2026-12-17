// Command demo picks the largest set of non-overlapping activities by
// always taking the one that finishes first, shows touching intervals and the
// empty input, and the error for an activity that ends before it starts.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/greedy/activityselection/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/activityselection"
)

func main() {
	fmt.Println("== Activity selection ==")
	acts := [][2]int{{1, 4}, {3, 5}, {0, 6}, {5, 7}, {3, 9}, {5, 9}, {6, 10}, {8, 11}, {8, 12}, {2, 14}, {12, 16}}
	// Earliest finish leaves the most room for everything after it.
	picked, _ := activityselection.ActivitySelection(acts)
	fmt.Printf("activitySelection(%v)\n  -> indices %v:", acts, picked)
	for _, i := range picked {
		fmt.Printf(" %v", acts[i])
	}
	fmt.Println()
	picked, _ = activityselection.ActivitySelection([][2]int{{1, 3}, {3, 5}})
	fmt.Printf("activitySelection([[1 3] [3 5]]) -> %v (touching intervals are compatible)\n", picked)
	picked, _ = activityselection.ActivitySelection([][2]int{})
	fmt.Printf("activitySelection([]) -> %v\n", picked)
	if _, err := activityselection.ActivitySelection([][2]int{{5, 2}}); err != nil {
		fmt.Printf("activitySelection([[5 2]]) -> error: %v\n", err)
	}
}
