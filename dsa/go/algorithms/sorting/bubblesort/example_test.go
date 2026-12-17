// Runnable examples for the bubblesort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package bubblesort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/bubblesort"
)

// Example sorts a few scores and shows that the input is left alone.
func Example() {
	scores := []int{5, 1, 4, 2, 8}
	fmt.Println(bubblesort.BubbleSort(scores))
	fmt.Println(scores)
	// Output:
	// [1 2 4 5 8]
	// [5 1 4 2 8]
}

// ExampleBubbleSortFunc sorts people by age; equal ages keep their order.
func ExampleBubbleSortFunc() {
	type person struct {
		name string
		age  int
	}
	people := []person{{"Ana", 30}, {"Bo", 25}, {"Cy", 30}, {"Di", 25}}
	sorted := bubblesort.BubbleSortFunc(people, func(a, b person) int { return a.age - b.age })
	fmt.Println(sorted)
	// Output:
	// [{Bo 25} {Di 25} {Ana 30} {Cy 30}]
}
