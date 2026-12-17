// Command demo tests numbers for being a power of two with
// n > 0 && n & (n - 1) == 0, including zero and negative numbers.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/bitmanipulation/poweroftwo/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/poweroftwo"
)

func main() {
	fmt.Println("== Power of two ==")
	// A power of two has exactly one 1 bit, and n & (n-1) clears it.
	for _, n := range []int64{1, 2, 16, 1024, 6, 12, 0, -8, -(1 << 31)} {
		fmt.Printf("isPowerOfTwo(%d) -> %v\n", n, poweroftwo.IsPowerOfTwo(n))
	}
	fmt.Println("errors -> none: 0 and negatives are simply false (the n > 0 check comes first)")
}
