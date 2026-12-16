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
