// Command demo builds Huffman codes by repeatedly merging the two
// least frequent nodes, shows that frequent symbols get shorter codes, the
// total encoded size, the single-symbol edge case and the input errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./algorithms/greedy/huffmancoding/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/dsa/algorithms/greedy/huffmancoding"
)

func main() {
	fmt.Println("== Huffman coding ==")
	freqs := []huffmancoding.Frequency{{Symbol: "a", Count: 45}, {Symbol: "b", Count: 13}, {Symbol: "c", Count: 12}, {Symbol: "d", Count: 16}, {Symbol: "e", Count: 9}, {Symbol: "f", Count: 5}}
	codes, _ := huffmancoding.HuffmanCodes(freqs)
	for i, c := range codes {
		fmt.Printf("%s (count %2d) -> %s\n", c.Symbol, freqs[i].Count, c.Bits)
	}
	// 100 symbols at a fixed 3 bits each would take 300 bits.
	bits, _ := huffmancoding.HuffmanTotalBits(freqs)
	fmt.Printf("huffmanTotalBits -> %d (fixed-length 3-bit codes: 300)\n", bits)
	one, _ := huffmancoding.HuffmanCodes([]huffmancoding.Frequency{{Symbol: "x", Count: 7}})
	fmt.Printf("huffmanCodes([x:7]) -> %v (one symbol still needs one bit)\n", one)
	if _, err := huffmancoding.HuffmanCodes([]huffmancoding.Frequency{{Symbol: "a", Count: 1}, {Symbol: "a", Count: 2}}); err != nil {
		fmt.Printf("huffmanCodes([a:1 a:2]) -> error: %v\n", err)
	}
	if _, err := huffmancoding.HuffmanCodes([]huffmancoding.Frequency{}); err != nil {
		fmt.Printf("huffmanCodes([]) -> error: %v\n", err)
	}
}
