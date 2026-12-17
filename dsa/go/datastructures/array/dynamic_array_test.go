// Unit tests for dynamic_array.go in the array package.
//
// Author: Animesh Kumar Dubey

package array

import (
	"errors"
	"slices"
	"testing"
)

func TestNewIsEmptyWithInitialCapacity(t *testing.T) {
	a := New[int]()
	if a.Size() != 0 || a.Capacity() != InitialCapacity {
		t.Fatalf("got size %d capacity %d", a.Size(), a.Capacity())
	}
	if got := a.ToSlice(); got == nil || len(got) != 0 {
		t.Fatalf("ToSlice of empty array = %#v, want empty non-nil slice", got)
	}
}

func TestPushDoublesCapacity(t *testing.T) {
	a := New[int]()
	wantCaps := []int{4, 4, 4, 4, 8, 8, 8, 8, 16}
	for i, want := range wantCaps {
		a.Push(i)
		if a.Capacity() != want {
			t.Fatalf("after %d pushes capacity = %d, want %d", i+1, a.Capacity(), want)
		}
	}
	if !slices.Equal(a.ToSlice(), []int{0, 1, 2, 3, 4, 5, 6, 7, 8}) {
		t.Fatalf("ToSlice = %v", a.ToSlice())
	}
}

func TestGetAndSet(t *testing.T) {
	a := New[string]()
	a.Push("a")
	a.Push("b")
	if err := a.Set(1, "B"); err != nil {
		t.Fatal(err)
	}
	got, err := a.Get(1)
	if err != nil || got != "B" {
		t.Fatalf("Get(1) = %q, %v", got, err)
	}
}

func TestOutOfRangeErrors(t *testing.T) {
	a := New[int]()
	a.Push(1)
	checks := []struct {
		name string
		call func() error
	}{
		{"Get(-1)", func() error { _, err := a.Get(-1); return err }},
		{"Get(1)", func() error { _, err := a.Get(1); return err }},
		{"Set(1)", func() error { return a.Set(1, 0) }},
		{"Insert(2)", func() error { return a.Insert(2, 0) }},
		{"Insert(-1)", func() error { return a.Insert(-1, 0) }},
		{"Remove(1)", func() error { _, err := a.Remove(1); return err }},
		{"Remove(-5)", func() error { _, err := a.Remove(-5); return err }},
	}
	for _, c := range checks {
		if err := c.call(); !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("%s: error = %v, want ErrIndexOutOfRange", c.name, err)
		}
	}
	if a.Size() != 1 {
		t.Fatalf("failed operations changed size to %d", a.Size())
	}
}

func TestInsertFrontMiddleEnd(t *testing.T) {
	a := New[int]()
	a.Push(1)
	a.Push(3)
	for _, step := range []struct{ i, x int }{{0, 0}, {2, 2}, {4, 4}} {
		if err := a.Insert(step.i, step.x); err != nil {
			t.Fatal(err)
		}
	}
	if !slices.Equal(a.ToSlice(), []int{0, 1, 2, 3, 4}) {
		t.Fatalf("ToSlice = %v", a.ToSlice())
	}
	if a.Capacity() != 8 {
		t.Fatalf("capacity = %d, want 8", a.Capacity())
	}
}

func TestFailedInsertDoesNotGrow(t *testing.T) {
	a := New[int]()
	for i := 0; i < 4; i++ {
		a.Push(i)
	}
	if err := a.Insert(9, 9); err == nil {
		t.Fatal("expected error")
	}
	if a.Capacity() != 4 {
		t.Fatalf("capacity = %d, want 4 (no growth on a failed insert)", a.Capacity())
	}
}

func TestRemoveShiftsAndReturnsValue(t *testing.T) {
	a := New[int]()
	for _, x := range []int{10, 20, 30} {
		a.Push(x)
	}
	got, err := a.Remove(0)
	if err != nil || got != 10 {
		t.Fatalf("Remove(0) = %d, %v", got, err)
	}
	if !slices.Equal(a.ToSlice(), []int{20, 30}) {
		t.Fatalf("ToSlice = %v", a.ToSlice())
	}
	// The vacated slot must be cleared (white-box check of the invariant).
	if a.data[2] != 0 {
		t.Fatalf("vacated slot holds %d, want zero value", a.data[2])
	}
	if a.Capacity() != 4 {
		t.Fatal("capacity must never shrink")
	}
}

func TestIndexOf(t *testing.T) {
	a := New[int]()
	for _, x := range []int{5, 7, 5} {
		a.Push(x)
	}
	if a.IndexOf(5) != 0 || a.IndexOf(7) != 1 || a.IndexOf(99) != -1 {
		t.Fatal("IndexOf returned wrong positions")
	}
}

func TestToSliceIsACopy(t *testing.T) {
	a := New[int]()
	a.Push(1)
	s := a.ToSlice()
	s[0] = 100
	if got, _ := a.Get(0); got != 1 {
		t.Fatal("changing the ToSlice result changed the array")
	}
}
