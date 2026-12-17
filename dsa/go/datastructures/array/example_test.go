// Runnable examples for the array package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package array_test

import (
	"fmt"

	"tutorials/dsa/datastructures/array"
)

// Example shows the growth policy and the error-as-value style.
func Example() {
	a := array.New[int]()
	for i := 1; i <= 5; i++ {
		a.Push(i * 10)
	}
	fmt.Println(a.ToSlice(), a.Size(), a.Capacity())

	if _, err := a.Get(99); err != nil {
		fmt.Println("error:", err)
	}
	// Output:
	// [10 20 30 40 50] 5 8
	// error: index out of range: index 99, valid range [0, 5)
}
