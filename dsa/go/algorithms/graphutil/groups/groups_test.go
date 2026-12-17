// Unit tests for groups.go in the groups package.
//
// Author: Animesh Kumar Dubey

package groups

import (
	"reflect"
	"testing"
)

func TestNormalise(t *testing.T) {
	in := [][]int{{5, 3}, {4, 0, 2}, {}, {1}}
	want := [][]int{{0, 2, 4}, {1}, {3, 5}}
	if got := Normalise(in); !reflect.DeepEqual(got, want) {
		t.Fatalf("Normalise = %v, want %v", got, want)
	}
	if !reflect.DeepEqual(in[0], []int{5, 3}) {
		t.Fatalf("input mutated: %v", in)
	}
}

func TestNormaliseEmptyIsNonNil(t *testing.T) {
	if got := Normalise(nil); got == nil || len(got) != 0 {
		t.Fatalf("Normalise(nil) = %#v", got)
	}
}
