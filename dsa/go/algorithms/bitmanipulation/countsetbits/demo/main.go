// Command demo counts the 1 bits of a few numbers with the
// n & (n - 1) trick, which clears the lowest set bit each step, and shows
// the out-of-range error.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/bitmanipulation/countsetbits/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/bitmanipulation/countsetbits"
)

func main() {
	fmt.Println("== Count set bits ==")
	for _, n := range []int64{0, 1, 7, 8, 255, 1<<31 - 1} {
		// The loop runs once per 1 bit, not once per bit position.
		c, _ := countsetbits.CountSetBits(n)
		fmt.Printf("countSetBits(%d = %b) -> %d\n", n, n, c)
	}
	if _, err := countsetbits.CountSetBits(-1); err != nil {
		fmt.Printf("countSetBits(-1) -> error: %v\n", err)
	}
	if _, err := countsetbits.CountSetBits(1 << 31); err != nil {
		fmt.Printf("countSetBits(2^31) -> error: %v\n", err)
	}
}
