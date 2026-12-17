// Unit tests for bitmask_subsets.go in the bitmasksubsets package.
//
// Author: Animesh Kumar Dubey

package bitmasksubsets

import (
	"errors"
	"reflect"
	"testing"
)

func TestBitmaskSubsets(t *testing.T) {
	cases := []struct {
		in   []int
		want [][]int
	}{
		{nil, [][]int{{}}},
		{[]int{9}, [][]int{{}, {9}}},
		{[]int{1, 2, 3}, [][]int{{}, {1}, {2}, {1, 2}, {3}, {1, 3}, {2, 3}, {1, 2, 3}}},
		{[]int{5, 5}, [][]int{{}, {5}, {5}, {5, 5}}},
	}
	for _, c := range cases {
		got, err := BitmaskSubsets(c.in)
		if err != nil || !reflect.DeepEqual(got, c.want) {
			t.Errorf("BitmaskSubsets(%v) = %v, %v; want %v", c.in, got, err, c.want)
		}
	}
}

func TestBitmaskSubsetsLimit(t *testing.T) {
	got, err := BitmaskSubsets(make([]int, MaxItems))
	if err != nil || len(got) != 1<<MaxItems {
		t.Fatalf("20 items: %d subsets, %v", len(got), err)
	}
	if _, err := BitmaskSubsets(make([]int, MaxItems+1)); !errors.Is(err, ErrTooManyItems) {
		t.Errorf("21 items: error = %v", err)
	}
}
