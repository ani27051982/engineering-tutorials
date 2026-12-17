// Unit tests for circular_linked_list.go in the linkedlist package.
//
// Author: Animesh Kumar Dubey

package linkedlist

import (
	"errors"
	"slices"
	"testing"
)

// checkCircularInvariants verifies that the nodes form one ring of size
// nodes ending at tail.
func checkCircularInvariants[T comparable](t *testing.T, l *CircularLinkedList[T]) {
	t.Helper()
	if (l.size == 0) != (l.tail == nil) {
		t.Fatalf("empty-state invariant broken: size=%d tail=%v", l.size, l.tail)
	}
	if l.tail == nil {
		return
	}
	n := l.tail.next
	for i := 1; i < l.size; i++ {
		if n == l.tail {
			t.Fatalf("reached tail after %d steps, size %d", i, l.size)
		}
		n = n.next
	}
	if n != l.tail || n.next != l.tail.next {
		t.Fatalf("ring of size %d does not close at tail", l.size)
	}
}

func TestCircularEmptyList(t *testing.T) {
	var l CircularLinkedList[int] // the zero value is usable
	for name, f := range map[string]func() (int, error){"PopFront": l.PopFront, "PeekFront": l.PeekFront, "PeekBack": l.PeekBack} {
		if _, err := f(); !errors.Is(err, ErrEmpty) {
			t.Errorf("%s: %v", name, err)
		}
	}
	if err := l.Rotate(3); err != nil {
		t.Errorf("Rotate on empty: %v", err)
	}
	if got, err := l.Cycle(4); err != nil || got == nil || len(got) != 0 {
		t.Errorf("Cycle(4) = %#v, %v", got, err)
	}
	if got, err := l.Josephus(2); err != nil || got == nil || len(got) != 0 {
		t.Errorf("Josephus(2) = %#v, %v", got, err)
	}
	if l.Find(1) != -1 || l.Remove(1) || len(l.ToSlice()) != 0 {
		t.Error("Find/Remove/ToSlice on empty list")
	}
}

func TestCircularArgumentErrorsCheckedEvenWhenEmpty(t *testing.T) {
	for _, l := range []*CircularLinkedList[int]{NewCircular[int](), NewCircular[int]()} {
		if err := l.Rotate(-1); !errors.Is(err, ErrInvalidArgument) {
			t.Errorf("Rotate(-1): %v", err)
		}
		if _, err := l.Cycle(-1); !errors.Is(err, ErrInvalidArgument) {
			t.Errorf("Cycle(-1): %v", err)
		}
		if _, err := l.Josephus(0); !errors.Is(err, ErrInvalidArgument) {
			t.Errorf("Josephus(0): %v", err)
		}
		l.PushBack(1) // second round: the same on a non-empty list
		l.PushBack(2)
		if _, err := l.Josephus(-3); !errors.Is(err, ErrInvalidArgument) || l.Size() != 2 {
			t.Errorf("Josephus(-3) on a list: %v size %d", err, l.Size())
		}
	}
}

func TestCircularPushBothEnds(t *testing.T) {
	l := NewCircular[int]()
	l.PushBack(2)
	checkCircularInvariants(t, l)
	if l.tail.next != l.tail {
		t.Fatal("a single node must point to itself")
	}
	l.PushFront(1)
	l.PushBack(3)
	checkCircularInvariants(t, l)
	front, _ := l.PeekFront()
	back, _ := l.PeekBack()
	if front != 1 || back != 3 || !slices.Equal(l.ToSlice(), []int{1, 2, 3}) {
		t.Fatalf("front %d back %d list %v", front, back, l.ToSlice())
	}
	if got, _ := l.Cycle(7); !slices.Equal(got, []int{1, 2, 3, 1, 2, 3, 1}) {
		t.Fatalf("Cycle(7) = %v", got)
	}
}

func TestCircularRotate(t *testing.T) {
	l := NewCircular[int]()
	for v := 1; v <= 5; v++ {
		l.PushBack(v)
	}
	for _, step := range []struct {
		k    int
		want []int
	}{{2, []int{3, 4, 5, 1, 2}}, {0, []int{3, 4, 5, 1, 2}}, {5, []int{3, 4, 5, 1, 2}}, {13, []int{1, 2, 3, 4, 5}}} {
		if err := l.Rotate(step.k); err != nil {
			t.Fatal(err)
		}
		checkCircularInvariants(t, l)
		if !slices.Equal(l.ToSlice(), step.want) {
			t.Fatalf("after Rotate(%d): %v, want %v", step.k, l.ToSlice(), step.want)
		}
	}
}

func TestCircularPopAndRemove(t *testing.T) {
	l := NewCircular[int]()
	for _, v := range []int{4, 8, 4, 8} {
		l.PushBack(v)
	}
	if !l.Remove(8) || !slices.Equal(l.ToSlice(), []int{4, 4, 8}) || l.Find(8) != 2 {
		t.Fatalf("Remove(8) first occurrence: %v", l.ToSlice())
	}
	l.Remove(8) // the tail
	checkCircularInvariants(t, l)
	if back, _ := l.PeekBack(); back != 4 {
		t.Fatalf("PeekBack = %d", back)
	}
	for l.Size() > 0 {
		if _, err := l.PopFront(); err != nil {
			t.Fatal(err)
		}
		checkCircularInvariants(t, l)
	}
	if l.tail != nil {
		t.Fatal("tail not nil after popping everything")
	}
}

func TestCircularJosephus(t *testing.T) {
	cases := []struct {
		n, k int
		want []int
	}{
		{7, 3, []int{3, 6, 2, 7, 5, 1, 4}},
		{5, 1, []int{1, 2, 3, 4, 5}},
		{1, 4, []int{1}},
		{4, 2, []int{2, 4, 3, 1}},
	}
	for _, c := range cases {
		l := NewCircular[int]()
		for v := 1; v <= c.n; v++ {
			l.PushBack(v)
		}
		got, err := l.Josephus(c.k)
		if err != nil || !slices.Equal(got, c.want) {
			t.Fatalf("Josephus n=%d k=%d = %v, %v; want %v", c.n, c.k, got, err, c.want)
		}
		checkCircularInvariants(t, l)
		if l.Size() != 0 {
			t.Fatal("list not empty after Josephus")
		}
	}
}
