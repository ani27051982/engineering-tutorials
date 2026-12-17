// Unit tests for job_sequencing.go in the jobsequencing package.
//
// Author: Animesh Kumar Dubey

package jobsequencing

import (
	"errors"
	"slices"
	"testing"
)

func TestJobSequencing(t *testing.T) {
	cases := []struct {
		name     string
		jobs     []Job
		profit   int
		schedule []string
	}{
		{"empty", nil, 0, []string{}},
		{"classic", []Job{{"a", 2, 100}, {"b", 1, 19}, {"c", 2, 27}, {"d", 1, 25}, {"e", 3, 15}}, 142, []string{"c", "a", "e"}},
		// a goes to slot 2 (latest), so b still fits in slot 1. The earliest
		// free slot rule would put a in slot 1 and lose b.
		{"latest free slot", []Job{{"a", 2, 50}, {"b", 1, 40}}, 90, []string{"b", "a"}},
		{"equal profits keep input order", []Job{{"x", 1, 5}, {"y", 1, 5}}, 5, []string{"x"}},
		{"zero profit fills a slot", []Job{{"a", 2, 0}, {"b", 1, 3}}, 3, []string{"b", "a"}},
		{"gap in the slots", []Job{{"a", 3, 10}}, 10, []string{"a"}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			got, err := JobSequencing(c.jobs)
			if err != nil || got.Profit != c.profit || got.Count != len(c.schedule) || got.Schedule == nil || !slices.Equal(got.Schedule, c.schedule) {
				t.Errorf("got %+v, %v; want profit %d schedule %v", got, err, c.profit, c.schedule)
			}
		})
	}
}

func TestJobSequencingErrors(t *testing.T) {
	if _, err := JobSequencing([]Job{{"a", 0, 5}}); !errors.Is(err, ErrBadDeadline) {
		t.Errorf("deadline 0: error = %v", err)
	}
	if _, err := JobSequencing([]Job{{"a", 1, -5}}); !errors.Is(err, ErrNegativeProfit) {
		t.Errorf("negative profit: error = %v", err)
	}
}
