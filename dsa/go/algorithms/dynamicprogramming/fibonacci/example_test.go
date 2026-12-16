package fibonacci_test

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/fibonacci"
)

// Example computes the same number top-down and bottom-up.
func Example() {
	memo, _ := fibonacci.FibonacciMemo(50)
	bottom, _ := fibonacci.FibonacciBottomUp(50)
	fmt.Println(memo, bottom)
	// Output:
	// 12586269025 12586269025
}
