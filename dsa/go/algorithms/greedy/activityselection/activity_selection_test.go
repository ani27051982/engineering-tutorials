// Unit tests for activity_selection.go in the activityselection package.
//
// Author: Animesh Kumar Dubey

package activityselection

import (
	"errors"
	"slices"
	"testing"
)

func TestActivitySelection(t *testing.T) {
	cases := []struct {
		name string
		in   [][2]int
		want []int
	}{
		{"empty", [][2]int{}, []int{}},
		{"nil", nil, []int{}},
		{"classic CLRS", [][2]int{{1, 4}, {3, 5}, {0, 6}, {5, 7}, {3, 9}, {5, 9}, {6, 10}, {8, 11}, {8, 12}, {2, 14}, {12, 16}}, []int{0, 3, 7, 10}},
		{"touching is compatible", [][2]int{{1, 3}, {3, 5}, {5, 7}}, []int{0, 1, 2}},
		{"original indices, not sorted ones", [][2]int{{5, 9}, {1, 2}, {3, 4}}, []int{1, 2, 0}},
		{"ties by start then index", [][2]int{{1, 3}, {0, 3}, {3, 3}, {2, 3}}, []int{1, 2}},
		{"zero length", [][2]int{{2, 2}, {2, 2}}, []int{0, 1}},
		{"negative times", [][2]int{{-5, -3}, {-4, 0}, {-3, 1}}, []int{0, 2}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			orig := slices.Clone(c.in)
			got, err := ActivitySelection(c.in)
			if err != nil || got == nil || !slices.Equal(got, c.want) {
				t.Errorf("got %v, %v; want %v", got, err, c.want)
			}
			if !slices.Equal(orig, c.in) {
				t.Error("input was modified")
			}
		})
	}
}

func TestActivitySelectionStartAfterFinish(t *testing.T) {
	if _, err := ActivitySelection([][2]int{{1, 3}, {4, 2}}); !errors.Is(err, ErrStartAfterFinish) {
		t.Fatalf("error = %v, want ErrStartAfterFinish", err)
	}
}
