// Unit tests for the countingsort package: example by key.
//
// Author: Animesh Kumar Dubey

package countingsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/countingsort"
)

// ExampleCountingSortByKey groups students by grade (1..5); students with
// the same grade stay in roll-call order.
func ExampleCountingSortByKey() {
	type student struct {
		name  string
		grade int
	}
	roll := []student{{"Ari", 3}, {"Bea", 1}, {"Cal", 3}, {"Dov", 2}}
	fmt.Println(countingsort.CountingSortByKey(roll, func(s student) int { return s.grade }))
	// Output:
	// [{Bea 1} {Dov 2} {Ari 3} {Cal 3}]
}
