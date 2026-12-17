// Runnable examples for the stack package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package stack_test

import (
	"fmt"

	"tutorials/dsa/datastructures/stack"
)

// Example checks balanced brackets, the textbook stack application.
func Example() {
	balanced := func(text string) bool {
		pairs := map[rune]rune{')': '(', ']': '[', '}': '{'}
		s := stack.New[rune]()
		for _, r := range text {
			switch r {
			case '(', '[', '{':
				s.Push(r)
			case ')', ']', '}':
				open, err := s.Pop()
				if err != nil || open != pairs[r] {
					return false
				}
			}
		}
		return s.IsEmpty()
	}
	fmt.Println(balanced("{[()()]}"), balanced("([)]"), balanced("(("))
	// Output: true false false
}
