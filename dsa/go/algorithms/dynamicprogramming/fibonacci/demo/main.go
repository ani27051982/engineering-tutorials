// Command demo computes Fibonacci numbers top-down with memoisation
// and bottom-up with two variables, shows that they agree up to the largest
// value that fits in int64, and the errors for negative input and overflow.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/dynamicprogramming/fibonacci/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/fibonacci"
)

func main() {
	fmt.Println("== Fibonacci ==")
	for _, n := range []int{0, 1, 2, 10, 50} {
		// Memo caches each F(k) once, so the naive O(2^n) tree becomes O(n).
		m, _ := fibonacci.FibonacciMemo(n)
		b, _ := fibonacci.FibonacciBottomUp(n)
		fmt.Printf("fib(%d) -> memo %d, bottom-up %d\n", n, m, b)
	}
	top, _ := fibonacci.FibonacciBottomUp(fibonacci.MaxFibonacci)
	fmt.Printf("fib(%d) -> %d (the largest that fits in int64)\n", fibonacci.MaxFibonacci, top)
	if _, err := fibonacci.FibonacciBottomUp(fibonacci.MaxFibonacci + 1); err != nil {
		fmt.Printf("fib(%d) -> error: %v\n", fibonacci.MaxFibonacci+1, err)
	}
	if _, err := fibonacci.FibonacciMemo(-1); err != nil {
		fmt.Printf("fib(-1) -> error: %v\n", err)
	}
}
