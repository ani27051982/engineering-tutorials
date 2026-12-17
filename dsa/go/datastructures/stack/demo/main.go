// Command demo walks through the stack lesson: last in, first out, peek
// without removing, and the error returned when popping an empty stack.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/stack/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"
	"strings"

	"tutorials/dsa/datastructures/stack"
)

func main() {
	fmt.Println("== Stack ==")
	s := stack.New[int]()
	for _, x := range []int{1, 2, 3} {
		s.Push(x)
	}
	fmt.Printf("push 1, 2, 3 -> size %d\n", s.Size())
	top, _ := s.Peek()
	fmt.Printf("peek -> %d (size still %d)\n", top, s.Size())
	// Pops come back in reverse order of the pushes.
	for !s.IsEmpty() {
		x, _ := s.Pop()
		fmt.Printf("pop -> %d\n", x)
	}
	if _, err := s.Pop(); err != nil {
		fmt.Printf("pop on empty stack -> error: %v\n", err)
	}

	// A classic use: check that brackets are balanced.
	for _, expr := range []string{"(a[b]{c})", "(a[b)]", ""} {
		fmt.Printf("balanced(%q) -> %v\n", expr, balanced(expr))
	}
}

// balanced reports whether every bracket in expr is closed in the right
// order; the stack holds the brackets still waiting for their partner.
func balanced(expr string) bool {
	pairs := map[rune]rune{')': '(', ']': '[', '}': '{'}
	open := stack.New[rune]()
	for _, r := range expr {
		switch {
		case strings.ContainsRune("([{", r):
			open.Push(r)
		case pairs[r] != 0:
			top, err := open.Pop()
			if err != nil || top != pairs[r] {
				return false
			}
		}
	}
	return open.IsEmpty()
}
