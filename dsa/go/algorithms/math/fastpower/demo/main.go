// Command demo computes base^exp mod m with square-and-multiply in
// O(log exp) steps, including a negative base, exponent 0 and the input
// errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/math/fastpower/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/math/fastpower"
)

func main() {
	fmt.Println("== Fast modular exponentiation ==")
	cases := [][3]int64{
		{2, 10, 1000},          // 1024 mod 1000
		{3, 13, 7},             // 13 = 1101b: 3^8 * 3^4 * 3^1
		{7, 1_000_000_000, 13}, // a billion-th power in about 30 squarings
		{-2, 3, 5},             // -8 mod 5 is 2, never negative
		{5, 0, 9},              // anything to the 0 is 1
	}
	for _, c := range cases {
		v, _ := fastpower.FastPower(c[0], c[1], c[2])
		fmt.Printf("fastPower(%d, %d, mod %d) -> %d\n", c[0], c[1], c[2], v)
	}
	if _, err := fastpower.FastPower(2, -1, 7); err != nil {
		fmt.Printf("fastPower(2, -1, 7) -> error: %v\n", err)
	}
	if _, err := fastpower.FastPower(2, 5, 0); err != nil {
		fmt.Printf("fastPower(2, 5, mod 0) -> error: %v\n", err)
	}
}
