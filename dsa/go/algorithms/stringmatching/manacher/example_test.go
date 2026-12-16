package manacher_test

import (
	"fmt"

	"tutorials/dsa/algorithms/stringmatching/manacher"
)

// Example finds an even-length palindrome.
func Example() {
	fmt.Println(manacher.Manacher("forgeeksskeegfor"))
	// Output:
	// geeksskeeg
}
