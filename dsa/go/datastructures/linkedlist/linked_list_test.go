// Unit tests for linked_list.go in the linkedlist package.
//
// Author: Animesh Kumar Dubey

package linkedlist

import (
	"errors"
	"slices"
	"testing"
)

// checkInvariants verifies the head/tail/size invariants after every change.
func checkInvariants[T comparable](t *testing.T, l *LinkedList[T]) {
	t.Helper()
	if (l.size == 0) != (l.head == nil) || (l.head == nil) != (l.tail == nil) {
		t.Fatalf("empty-state invariant broken: size=%d head=%v tail=%v", l.size, l.head, l.tail)
	}
	count, last := 0, (*node[T])(nil)
	for n := l.head; n != nil; n = n.next {
		count++
		last = n
	}
	if count != l.size || last != l.tail {
		t.Fatalf("walked %d nodes ending at %v, size=%d tail=%v", count, last, l.size, l.tail)
	}
}

func TestZeroValueIsUsable(t *testing.T) {
	var l LinkedList[int]
	l.PushBack(1)
	if !slices.Equal(l.ToSlice(), []int{1}) {
		t.Fatal("zero-value list did not accept a push")
	}
}

func TestEmptyListErrors(t *testing.T) {
	l := New[int]()
	if _, err := l.PopFront(); !errors.Is(err, ErrEmpty) {
		t.Errorf("PopFront: %v", err)
	}
	if _, err := l.PopBack(); !errors.Is(err, ErrEmpty) {
		t.Errorf("PopBack: %v", err)
	}
	if _, err := l.PeekFront(); !errors.Is(err, ErrEmpty) {
		t.Errorf("PeekFront: %v", err)
	}
	if got := l.ToSlice(); got == nil || len(got) != 0 {
		t.Errorf("ToSlice = %#v", got)
	}
}

func TestPushBothEnds(t *testing.T) {
	l := New[int]()
	l.PushBack(2)
	l.PushFront(1)
	l.PushBack(3)
	checkInvariants(t, l)
	if !slices.Equal(l.ToSlice(), []int{1, 2, 3}) || l.Size() != 3 {
		t.Fatalf("got %v size %d", l.ToSlice(), l.Size())
	}
	if v, _ := l.PeekFront(); v != 1 {
		t.Fatalf("PeekFront = %d", v)
	}
}

func TestPopBackToEmptyResetsTail(t *testing.T) {
	l := New[int]()
	l.PushBack(1)
	l.PushBack(2)
	for _, want := range []int{2, 1} {
		got, err := l.PopBack()
		if err != nil || got != want {
			t.Fatalf("PopBack = %d, %v; want %d", got, err, want)
		}
		checkInvariants(t, l)
	}
	l.PushBack(3) // would be lost if tail still pointed at a removed node
	checkInvariants(t, l)
	if !slices.Equal(l.ToSlice(), []int{3}) {
		t.Fatalf("got %v", l.ToSlice())
	}
}

func TestPopFrontOrder(t *testing.T) {
	l := New[string]()
	l.PushBack("a")
	l.PushBack("b")
	first, _ := l.PopFront()
	second, _ := l.PopFront()
	checkInvariants(t, l)
	if first != "a" || second != "b" {
		t.Fatalf("got %q %q", first, second)
	}
}

func TestFindAndRemove(t *testing.T) {
	l := New[int]()
	for _, x := range []int{5, 7, 5, 9} {
		l.PushBack(x)
	}
	if l.Find(5) != 0 || l.Find(9) != 3 || l.Find(42) != -1 {
		t.Fatal("Find returned wrong index")
	}
	if !l.Remove(5) || l.Remove(42) {
		t.Fatal("Remove returned wrong result")
	}
	checkInvariants(t, l)
	if !slices.Equal(l.ToSlice(), []int{7, 5, 9}) {
		t.Fatalf("got %v", l.ToSlice())
	}
	// Removing the tail must move the tail pointer back.
	if !l.Remove(9) {
		t.Fatal("Remove(9) = false")
	}
	checkInvariants(t, l)
	l.PushBack(1)
	if !slices.Equal(l.ToSlice(), []int{7, 5, 1}) {
		t.Fatalf("got %v", l.ToSlice())
	}
}

func TestReverse(t *testing.T) {
	cases := [][]int{{}, {1}, {1, 2}, {1, 2, 3, 4, 5}}
	for _, in := range cases {
		l := New[int]()
		for _, x := range in {
			l.PushBack(x)
		}
		l.Reverse()
		checkInvariants(t, l)
		want := slices.Clone(in)
		slices.Reverse(want)
		if !slices.Equal(l.ToSlice(), want) {
			t.Errorf("Reverse(%v) = %v", in, l.ToSlice())
		}
	}
}
