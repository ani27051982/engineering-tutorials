// Unit tests for stack.go in the stack package.
//
// Author: Animesh Kumar Dubey

package stack

import (
	"errors"
	"testing"
)

func TestEmptyStack(t *testing.T) {
	s := New[int]()
	if !s.IsEmpty() || s.Size() != 0 {
		t.Fatal("new stack is not empty")
	}
	if _, err := s.Pop(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Pop: %v", err)
	}
	if _, err := s.Peek(); !errors.Is(err, ErrEmpty) {
		t.Errorf("Peek: %v", err)
	}
}

func TestLIFOOrder(t *testing.T) {
	var s Stack[int] // zero value is usable
	for i := 1; i <= 3; i++ {
		s.Push(i)
	}
	if top, _ := s.Peek(); top != 3 {
		t.Fatalf("Peek = %d", top)
	}
	for want := 3; want >= 1; want-- {
		got, err := s.Pop()
		if err != nil || got != want {
			t.Fatalf("Pop = %d, %v; want %d", got, err, want)
		}
	}
	if !s.IsEmpty() {
		t.Fatal("stack should be empty")
	}
}

func TestPeekDoesNotRemove(t *testing.T) {
	s := New[string]()
	s.Push("x")
	_, _ = s.Peek()
	if s.Size() != 1 {
		t.Fatal("Peek changed the size")
	}
}

func TestPopClearsSlot(t *testing.T) {
	s := New[*int]()
	v := 7
	s.Push(&v)
	_, _ = s.Pop()
	// White-box: the backing array must not keep the popped pointer alive.
	if backing := s.items[:1]; backing[0] != nil {
		t.Fatal("popped slot still references the value")
	}
}

func TestManyPushes(t *testing.T) {
	s := New[int]()
	for i := 0; i < 1000; i++ {
		s.Push(i)
	}
	if s.Size() != 1000 {
		t.Fatalf("Size = %d", s.Size())
	}
	if top, _ := s.Pop(); top != 999 {
		t.Fatalf("Pop = %d", top)
	}
}
