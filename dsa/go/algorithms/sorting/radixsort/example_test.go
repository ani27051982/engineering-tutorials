// Runnable examples for the radixsort package, shown in its Go documentation
// and checked by go test.
//
// Author: Animesh Kumar Dubey

package radixsort_test

import (
	"fmt"

	"tutorials/dsa/algorithms/sorting/radixsort"
)

// Example sorts the textbook list plus two negative numbers.
func Example() {
	fmt.Println(radixsort.RadixSort([]int{170, 45, 75, -90, 802, 24, 2, -66}))
	// Output:
	// [-90 -66 2 24 45 75 170 802]
}

// ExampleRadixSortByKey sorts orders by postcode; equal postcodes keep
// their order.
func ExampleRadixSortByKey() {
	type order struct {
		id       string
		postcode int
	}
	orders := []order{{"a", 75001}, {"b", 10115}, {"c", 75001}, {"d", 1000}}
	fmt.Println(radixsort.RadixSortByKey(orders, func(o order) int { return o.postcode }))
	// Output:
	// [{d 1000} {b 10115} {a 75001} {c 75001}]
}
