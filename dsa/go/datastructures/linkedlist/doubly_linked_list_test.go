// Unit tests for doubly_linked_list.go in the linkedlist package.
//
// Author: Animesh Kumar Dubey

package linkedlist

import (
	"errors"
	"math/rand"
	"slices"
	"testing"
)

// checkDoublyInvariants verifies head/tail/size and every back link.
func checkDoublyInvariants[T comparable](t *testing.T, l *DoublyLinkedList[T]) {
	t.Helper()
	if (l.size == 0) != (l.head == nil) || (l.head == nil) != (l.tail == nil) {
		t.Fatalf("empty-state invariant broken: size=%d head=%v tail=%v", l.size, l.head, l.tail)
	}
	if l.head != nil && (l.head.prev != nil || l.tail.next != nil) {
		t.Fatal("head.prev or tail.next is not nil")
	}
	count, last := 0, (*dnode[T])(nil)
	for n := l.head; n != nil; n = n.next {
		if n.prev != last {
			t.Fatalf("node %d: prev does not point at the previous node", count)
		}
		count++
		last = n
	}
	if count != l.size || last != l.tail {
		t.Fatalf("walked %d nodes ending at %v, size=%d tail=%v", count, last, l.size, l.tail)
	}
}

func TestDoublyZeroValueIsUsable(t *testing.T) {
	var l DoublyLinkedList[int]
	l.PushBack(1)
	l.PushFront(0)
	checkDoublyInvariants(t, &l)
	if !slices.Equal(l.ToSlice(), []int{0, 1}) {
		t.Fatalf("ToSlice = %v", l.ToSlice())
	}
}

func TestDoublyEmptyListErrors(t *testing.T) {
	l := NewDoubly[int]()
	for name, f := range map[string]func() (int, error){
		"PopFront": l.PopFront, "PopBack": l.PopBack, "PeekFront": l.PeekFront, "PeekBack": l.PeekBack,
	} {
		if _, err := f(); !errors.Is(err, ErrEmpty) {
			t.Errorf("%s on empty list: %v", name, err)
		}
	}
	if _, err := l.Get(0); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Get(0): %v", err)
	}
	if _, err := l.RemoveAt(0); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("RemoveAt(0): %v", err)
	}
	if err := l.Insert(1, 5); !errors.Is(err, ErrIndexOutOfRange) {
		t.Errorf("Insert(1, 5): %v", err)
	}
	if got, rev := l.ToSlice(), l.ToSliceReverse(); got == nil || rev == nil || len(got)+len(rev) != 0 {
		t.Errorf("ToSlice = %#v ToSliceReverse = %#v", got, rev)
	}
	l.Reverse() // no-op, must not panic
	checkDoublyInvariants(t, l)
}

func TestDoublyIndexErrorsLeaveListUnchanged(t *testing.T) {
	l := NewDoubly[int]()
	l.PushBack(1)
	l.PushBack(2)
	for _, i := range []int{-1, 2, 100} {
		if _, err := l.Get(i); !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("Get(%d): %v", i, err)
		}
		if _, err := l.RemoveAt(i); !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("RemoveAt(%d): %v", i, err)
		}
	}
	for _, i := range []int{-1, 3} {
		if err := l.Insert(i, 9); !errors.Is(err, ErrIndexOutOfRange) {
			t.Errorf("Insert(%d): %v", i, err)
		}
	}
	checkDoublyInvariants(t, l)
	if !slices.Equal(l.ToSlice(), []int{1, 2}) {
		t.Fatalf("a failed operation changed the list: %v", l.ToSlice())
	}
}

func TestDoublyInsertAtEveryPosition(t *testing.T) {
	l := NewDoubly[int]()
	_ = l.Insert(0, 2) // into empty
	_ = l.Insert(0, 0) // front
	_ = l.Insert(2, 4) // append (i == size)
	_ = l.Insert(1, 1) // middle, near the front
	_ = l.Insert(3, 3) // middle, near the back
	checkDoublyInvariants(t, l)
	if !slices.Equal(l.ToSlice(), []int{0, 1, 2, 3, 4}) || !slices.Equal(l.ToSliceReverse(), []int{4, 3, 2, 1, 0}) {
		t.Fatalf("ToSlice = %v ToSliceReverse = %v", l.ToSlice(), l.ToSliceReverse())
	}
	for i := 0; i < 5; i++ {
		if v, err := l.Get(i); v != i || err != nil {
			t.Fatalf("Get(%d) = %d, %v", i, v, err)
		}
	}
}

func TestDoublyRemoveAtEnds(t *testing.T) {
	l := NewDoubly[int]()
	for v := 0; v < 5; v++ {
		l.PushBack(v)
	}
	for _, step := range []struct{ i, want int }{{4, 4}, {0, 0}, {1, 2}, {1, 3}, {0, 1}} {
		if v, err := l.RemoveAt(step.i); v != step.want || err != nil {
			t.Fatalf("RemoveAt(%d) = %d, %v; want %d", step.i, v, err, step.want)
		}
		checkDoublyInvariants(t, l)
	}
	if l.Size() != 0 {
		t.Fatalf("size %d", l.Size())
	}
}

func TestDoublyFindRemoveFirstOccurrence(t *testing.T) {
	l := NewDoubly[string]()
	for _, v := range []string{"a", "b", "a", "c"} {
		l.PushBack(v)
	}
	if l.Find("a") != 0 || l.Find("c") != 3 || l.Find("z") != -1 {
		t.Fatalf("Find: %d %d %d", l.Find("a"), l.Find("c"), l.Find("z"))
	}
	if !l.Remove("a") || l.Remove("z") {
		t.Fatal("Remove results wrong")
	}
	checkDoublyInvariants(t, l)
	if !slices.Equal(l.ToSlice(), []string{"b", "a", "c"}) {
		t.Fatalf("ToSlice = %v", l.ToSlice())
	}
	l.Remove("c") // the tail
	checkDoublyInvariants(t, l)
	if back, _ := l.PeekBack(); back != "a" {
		t.Fatalf("PeekBack = %q", back)
	}
}

func TestDoublyReverse(t *testing.T) {
	l := NewDoubly[int]()
	l.PushBack(1)
	l.Reverse()
	checkDoublyInvariants(t, l)
	for v := 2; v <= 4; v++ {
		l.PushBack(v)
	}
	l.Reverse()
	checkDoublyInvariants(t, l)
	if !slices.Equal(l.ToSlice(), []int{4, 3, 2, 1}) || !slices.Equal(l.ToSliceReverse(), []int{1, 2, 3, 4}) {
		t.Fatalf("ToSlice = %v ToSliceReverse = %v", l.ToSlice(), l.ToSliceReverse())
	}
	l.PushFront(5)
	l.PushBack(0)
	checkDoublyInvariants(t, l)
}

// TestDoublyMatchesSliceModel applies seeded random operations to the list
// and to a plain slice and compares them after every step.
func TestDoublyMatchesSliceModel(t *testing.T) {
	rng := rand.New(rand.NewSource(7))
	l := NewDoubly[int]()
	var model []int
	for step := 0; step < 2000; step++ {
		x := rng.Intn(20)
		switch op := rng.Intn(6); {
		case op == 0:
			l.PushFront(x)
			model = slices.Insert(model, 0, x)
		case op == 1:
			l.PushBack(x)
			model = append(model, x)
		case op == 2 && len(model) > 0:
			i := rng.Intn(len(model))
			v, _ := l.RemoveAt(i)
			if v != model[i] {
				t.Fatalf("step %d: RemoveAt(%d) = %d, want %d", step, i, v, model[i])
			}
			model = slices.Delete(model, i, i+1)
		case op == 3:
			i := rng.Intn(len(model) + 1)
			_ = l.Insert(i, x)
			model = slices.Insert(model, i, x)
		case op == 4:
			found := l.Remove(x)
			if i := slices.Index(model, x); (i >= 0) != found {
				t.Fatalf("step %d: Remove(%d) = %v", step, x, found)
			} else if found {
				model = slices.Delete(model, i, i+1)
			}
		default:
			l.Reverse()
			slices.Reverse(model)
		}
		checkDoublyInvariants(t, l)
		if !slices.Equal(l.ToSlice(), model) {
			t.Fatalf("step %d: list %v, model %v", step, l.ToSlice(), model)
		}
	}
}
