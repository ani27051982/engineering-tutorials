// Command demo schedules unit-time jobs with deadlines to maximise
// profit, putting each job in the latest free slot, shows a job that has to
// be dropped, the empty input and the bad-deadline error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/greedy/jobsequencing/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/jobsequencing"
)

func main() {
	fmt.Println("== Job sequencing ==")
	jobs := []jobsequencing.Job{
		{ID: "a", Deadline: 2, Profit: 100},
		{ID: "b", Deadline: 1, Profit: 19},
		{ID: "c", Deadline: 2, Profit: 27},
		{ID: "d", Deadline: 1, Profit: 25},
		{ID: "e", Deadline: 3, Profit: 15},
	}
	fmt.Printf("jobs %v\n", jobs)
	// a takes slot 2 (its latest), c then takes slot 1, so b and d find no room.
	r, _ := jobsequencing.JobSequencing(jobs)
	fmt.Printf("jobSequencing -> schedule %v, %d jobs, profit %d\n", r.Schedule, r.Count, r.Profit)
	r, _ = jobsequencing.JobSequencing([]jobsequencing.Job{})
	fmt.Printf("jobSequencing([]) -> schedule %v, profit %d\n", r.Schedule, r.Profit)
	if _, err := jobsequencing.JobSequencing([]jobsequencing.Job{{ID: "z", Deadline: 0, Profit: 5}}); err != nil {
		fmt.Printf("jobSequencing(deadline 0) -> error: %v\n", err)
	}
}
