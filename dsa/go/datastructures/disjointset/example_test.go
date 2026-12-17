// Runnable examples for the disjointset package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package disjointset_test

import (
	"fmt"

	"tutorials/dsa/datastructures/disjointset"
)

// Example groups six people into friend circles.
func Example() {
	d, _ := disjointset.New(6)
	d.Union(0, 1)
	d.Union(1, 2)
	d.Union(4, 5)
	together, _ := d.Connected(0, 2)
	apart, _ := d.Connected(0, 4)
	root, _ := d.Find(2)
	fmt.Println(together, apart, root, d.Count())
	fmt.Println(d.Groups())
	// Output:
	// true false 0 3
	// [[0 1 2] [3] [4 5]]
}
