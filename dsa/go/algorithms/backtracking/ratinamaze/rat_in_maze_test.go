// Unit tests for rat_in_maze.go in the ratinamaze package.
//
// Author: Animesh Kumar Dubey

package ratinamaze

import (
	"errors"
	"slices"
	"testing"
)

func TestRatInMaze(t *testing.T) {
	cases := []struct {
		name string
		grid [][]int
		want []string
	}{
		{"classic 4x4", [][]int{{1, 0, 0, 0}, {1, 1, 0, 1}, {1, 1, 0, 0}, {0, 1, 1, 1}}, []string{"DDRDRR", "DRDDRR"}},
		{"1x1 open", [][]int{{1}}, []string{""}},
		{"1x1 blocked", [][]int{{0}}, []string{}},
		{"blocked end", [][]int{{1, 1}, {1, 0}}, []string{}},
		{"blocked start", [][]int{{0, 1}, {1, 1}}, []string{}},
		{"open 2x2", [][]int{{1, 1}, {1, 1}}, []string{"DR", "RD"}},
		{"single row", [][]int{{1, 1, 1}}, []string{"RR"}},
		{"rectangle needs U and L", [][]int{
			{1, 0, 1, 1, 1},
			{1, 0, 1, 0, 1},
			{1, 1, 1, 0, 1},
		}, []string{"DDRRUURRDD"}},
		{"snake needs L", [][]int{
			{1, 1, 1},
			{0, 0, 1},
			{1, 1, 1},
			{1, 0, 0},
			{1, 1, 1},
		}, []string{"RRDDLLDDRR"}},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			got, err := RatInMaze(c.grid)
			if err != nil || got == nil || !slices.Equal(got, c.want) {
				t.Errorf("got %q, %v; want %q", got, err, c.want)
			}
		})
	}
}

// An open 3x3 grid has 12 simple corner-to-corner paths; forgetting to unmark
// a cell loses some of them.
func TestRatInMazeOpen3x3Has12Paths(t *testing.T) {
	got, _ := RatInMaze([][]int{{1, 1, 1}, {1, 1, 1}, {1, 1, 1}})
	if len(got) != 12 || !slices.IsSorted(got) {
		t.Fatalf("got %d paths %q", len(got), got)
	}
}

func TestRatInMazeErrors(t *testing.T) {
	cases := []struct {
		grid [][]int
		want error
	}{
		{nil, ErrEmptyGrid},
		{[][]int{{}}, ErrEmptyGrid},
		{[][]int{{1, 1}, {1}}, ErrRaggedGrid},
		{[][]int{{1, 2}, {1, 1}}, ErrBadCell},
		{[][]int{{1, -1}}, ErrBadCell},
	}
	for _, c := range cases {
		if _, err := RatInMaze(c.grid); !errors.Is(err, c.want) {
			t.Errorf("RatInMaze(%v) error = %v, want %v", c.grid, err, c.want)
		}
	}
}

func TestRender(t *testing.T) {
	got := Render([][]int{{1, 0}, {1, 1}}, "DR")
	if got != "*#\n**" {
		t.Errorf("Render = %q", got)
	}
}
