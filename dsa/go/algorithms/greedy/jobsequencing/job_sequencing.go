// Package jobsequencing schedules unit-time jobs with deadlines to maximise
// profit, greedily placing each job as late as possible.
//
// Author: Animesh Kumar Dubey
package jobsequencing

import (
	"errors"
	"fmt"
	"sort"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrBadDeadline is returned for a deadline < 1.
	ErrBadDeadline = errors.New("deadline must be at least 1")
	// ErrNegativeProfit is returned for a profit < 0.
	ErrNegativeProfit = errors.New("profit must be non-negative")
)

// Job takes one unit of time and earns Profit if it finishes by Deadline
// (it runs in some slot t with 1 <= t <= Deadline).
type Job struct {
	ID       string
	Deadline int
	Profit   int
}

// Result is the schedule found by JobSequencing. The JSON tags match the
// shared fixtures.
type Result struct {
	// Profit is the total profit of the scheduled jobs (the maximum possible).
	Profit int `json:"profit"`
	// Count is the number of scheduled jobs, len(Schedule).
	Count int `json:"count"`
	// Schedule lists the job ids of the filled slots in slot order.
	Schedule []string `json:"schedule"`
}

// JobSequencing picks and orders jobs to maximise total profit.
//
// Greedy: consider jobs by profit, highest first (ties: lower input index
// first), and put each one in the LATEST free slot t <= its deadline; skip
// it if every such slot is taken. Using the latest slot keeps the early
// slots, which more jobs can use, free for later jobs; using the earliest
// slot can block a job with a tight deadline and lose profit.
//
// Zero-profit jobs are allowed and fill a free slot like any other. An
// empty input gives {0, 0, []}.
//
// Complexity: O(n log n + n*D) time with the simple backwards slot scan (D =
// largest deadline), O(n + D) space. A disjoint-set "next free slot to the
// left" structure brings the scan down to almost O(1) per job.
func JobSequencing(jobs []Job) (Result, error) {
	maxDeadline := 0
	for i, j := range jobs {
		if j.Deadline < 1 {
			return Result{}, fmt.Errorf("%w: job %d (%q) has %d", ErrBadDeadline, i, j.ID, j.Deadline)
		}
		if j.Profit < 0 {
			return Result{}, fmt.Errorf("%w: job %d (%q) has %d", ErrNegativeProfit, i, j.ID, j.Profit)
		}
		maxDeadline = max(maxDeadline, j.Deadline)
	}
	order := make([]int, len(jobs))
	for i := range order {
		order[i] = i
	}
	sort.SliceStable(order, func(x, y int) bool { // stable: equal profits keep input order
		return jobs[order[x]].Profit > jobs[order[y]].Profit
	})
	// slots[t] holds the job index in slot t (1-based, slot 0 unused), or -1.
	slots := make([]int, maxDeadline+1)
	for t := range slots {
		slots[t] = -1
	}
	for _, i := range order {
		for t := jobs[i].Deadline; t >= 1; t-- {
			if slots[t] == -1 {
				slots[t] = i
				break
			}
		}
	}
	res := Result{Schedule: []string{}}
	for t := 1; t <= maxDeadline; t++ {
		if i := slots[t]; i != -1 {
			res.Schedule = append(res.Schedule, jobs[i].ID)
			res.Profit += jobs[i].Profit
		}
	}
	res.Count = len(res.Schedule)
	return res, nil
}
