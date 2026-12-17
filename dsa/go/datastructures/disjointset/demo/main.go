// Command demo walks through the disjoint set (union-find) lesson: unions by
// rank, finds with path compression, set sizes, the final groups, and the
// errors for a bad element and a negative size.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/disjointset/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/datastructures/disjointset"
)

func main() {
	fmt.Println("== Disjoint set (union-find) ==")
	d, _ := disjointset.New(6)
	fmt.Printf("new(6) -> %d sets %v\n", d.Count(), d.Groups())
	for _, p := range [][2]int{{0, 1}, {2, 3}, {1, 3}} {
		merged, _ := d.Union(p[0], p[1])
		fmt.Printf("union(%d, %d) -> %v, %d sets\n", p[0], p[1], merged, d.Count())
	}
	// 0 and 2 are already in one set, so the union changes nothing.
	again, _ := d.Union(0, 2)
	fmt.Printf("union(0, 2) -> %v (already connected)\n", again)
	c03, _ := d.Connected(0, 3)
	c04, _ := d.Connected(0, 4)
	fmt.Printf("connected(0, 3) -> %v, connected(0, 4) -> %v\n", c03, c04)
	r, _ := d.Find(3)
	sz, _ := d.SizeOf(3)
	fmt.Printf("find(3) -> root %d, sizeOf(3) -> %d\n", r, sz)
	fmt.Printf("groups -> %v\n", d.Groups())

	if _, err := d.Find(6); err != nil {
		fmt.Printf("find(6) -> error: %v\n", err)
	}
	if _, err := disjointset.New(-1); err != nil {
		fmt.Printf("new(-1) -> error: %v\n", err)
	}
}
