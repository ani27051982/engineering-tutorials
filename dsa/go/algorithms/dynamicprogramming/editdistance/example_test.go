// Runnable examples for the editdistance package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package editdistance_test

import (
	"fmt"

	"tutorials/dsa/algorithms/dynamicprogramming/editdistance"
)

// Example turns "kitten" into "sitting": k->s, e->i, insert g.
func Example() {
	fmt.Println(editdistance.EditDistance("kitten", "sitting"))
	fmt.Println(editdistance.EditDistance("", "abc"))
	// Output:
	// 3
	// 3
}
