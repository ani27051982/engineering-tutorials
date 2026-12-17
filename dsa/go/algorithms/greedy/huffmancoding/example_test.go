// Runnable examples for the huffmancoding package, shown in its Go
// documentation and checked by go test.
//
// Author: Animesh Kumar Dubey

package huffmancoding_test

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/huffmancoding"
)

// Example encodes the CLRS frequency table.
func Example() {
	freqs := []huffmancoding.Frequency{{"a", 45}, {"b", 13}, {"c", 12}, {"d", 16}, {"e", 9}, {"f", 5}}
	codes, _ := huffmancoding.HuffmanCodes(freqs)
	for _, c := range codes {
		fmt.Println(c.Symbol, c.Bits)
	}
	total, _ := huffmancoding.HuffmanTotalBits(freqs)
	fmt.Println("total bits:", total)
	// Output:
	// a 0
	// b 101
	// c 100
	// d 111
	// e 1101
	// f 1100
	// total bits: 224
}
