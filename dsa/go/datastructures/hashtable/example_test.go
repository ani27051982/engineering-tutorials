// Runnable examples for the hashtable package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package hashtable_test

import (
	"fmt"

	"tutorials/dsa/datastructures/hashtable"
)

// Example stores colliding keys in both tables; they answer identically.
func Example() {
	chaining := hashtable.NewChaining()
	probing := hashtable.NewLinearProbing()
	for _, k := range []int{1, 9, 17, -7} { // all land in bucket 1 of 8
		chaining.Put(k, k*10)
		probing.Put(k, k*10)
	}
	probing.Remove(9) // leaves a tombstone, so 17 stays reachable
	v, err := probing.Get(17)
	fmt.Println(v, err)
	fmt.Println(chaining.Keys(), probing.Keys(), probing.Capacity())

	_, err = chaining.Get(2)
	fmt.Println(err)
	// Output:
	// 170 <nil>
	// [-7 1 9 17] [-7 1 17] 8
	// key not found: 2
}
