// Package huffmancoding builds optimal prefix-free binary codes (Huffman
// codes) by repeatedly merging the two least frequent subtrees.
//
// Author: Animesh Kumar Dubey
package huffmancoding

import (
	"container/heap"
	"errors"
	"fmt"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrNoSymbols is returned for an empty frequency list.
	ErrNoSymbols = errors.New("need at least one symbol")
	// ErrNonPositiveFrequency is returned for a frequency <= 0.
	ErrNonPositiveFrequency = errors.New("frequencies must be positive")
	// ErrDuplicateSymbol is returned when a symbol appears twice.
	ErrDuplicateSymbol = errors.New("duplicate symbol")
)

// Frequency is one input symbol and how often it occurs.
type Frequency struct {
	Symbol string
	Count  int
}

// Code is one symbol and its code word, a string of '0' and '1'.
type Code struct {
	Symbol string
	Bits   string
}

// node is a Huffman tree node. Leaves have a symbol; internal nodes have two
// children. id is the creation number used to break frequency ties.
type node struct {
	freq        int
	id          int
	symbol      string
	left, right *node
}

// nodeHeap is a min-heap of nodes ordered by (freq, id). Because ids are
// unique this is a total order, so the tree (and every code) is the same no
// matter how the heap library breaks ties internally.
type nodeHeap []*node

func (h nodeHeap) Len() int { return len(h) }
func (h nodeHeap) Less(i, j int) bool {
	if h[i].freq != h[j].freq {
		return h[i].freq < h[j].freq
	}
	return h[i].id < h[j].id
}
func (h nodeHeap) Swap(i, j int) { h[i], h[j] = h[j], h[i] }
func (h *nodeHeap) Push(x any)   { *h = append(*h, x.(*node)) }
func (h *nodeHeap) Pop() any {
	old := *h
	x := old[len(old)-1]
	*h = old[:len(old)-1]
	return x
}

// HuffmanCodes returns one Code per input symbol, in input order.
//
// Algorithm, with the canonical tie-break that makes the codes unique:
//  1. every leaf gets a creation number 0..n-1 in input order;
//  2. a min-heap ordered by (frequency, creation number) holds all leaves;
//  3. pop x, then y; push a new node with frequency x+y, creation number
//     n, n+1, ..., left child x (bit '0') and right child y (bit '1');
//  4. when one node is left it is the root; a symbol's code is the path from
//     the root to its leaf.
//
// Merging the two rarest subtrees is safe because in some optimal tree they
// are siblings at the deepest level (exchange argument). A single symbol
// gets the code "0" (an empty code could not be written to a bit stream).
//
// Complexity: O(n log n) time, O(n) space.
func HuffmanCodes(freqs []Frequency) ([]Code, error) {
	if len(freqs) == 0 {
		return nil, ErrNoSymbols
	}
	seen := make(map[string]bool, len(freqs))
	for _, f := range freqs {
		if f.Count <= 0 {
			return nil, fmt.Errorf("%w: %q has %d", ErrNonPositiveFrequency, f.Symbol, f.Count)
		}
		if seen[f.Symbol] {
			return nil, fmt.Errorf("%w: %q", ErrDuplicateSymbol, f.Symbol)
		}
		seen[f.Symbol] = true
	}
	if len(freqs) == 1 {
		return []Code{{Symbol: freqs[0].Symbol, Bits: "0"}}, nil
	}
	h := make(nodeHeap, len(freqs))
	for i, f := range freqs {
		h[i] = &node{freq: f.Count, id: i, symbol: f.Symbol}
	}
	heap.Init(&h)
	nextID := len(freqs)
	for h.Len() > 1 {
		x := heap.Pop(&h).(*node)
		y := heap.Pop(&h).(*node)
		heap.Push(&h, &node{freq: x.freq + y.freq, id: nextID, left: x, right: y})
		nextID++
	}
	bits := make(map[string]string, len(freqs))
	var walk func(n *node, prefix []byte)
	walk = func(n *node, prefix []byte) {
		if n.left == nil { // leaf: internal nodes always have two children
			bits[n.symbol] = string(prefix)
			return
		}
		walk(n.left, append(prefix, '0'))
		walk(n.right, append(prefix, '1'))
	}
	walk(h[0], nil)
	out := make([]Code, len(freqs))
	for i, f := range freqs {
		out[i] = Code{Symbol: f.Symbol, Bits: bits[f.Symbol]}
	}
	return out, nil
}

// HuffmanTotalBits returns the length of the encoded message, the sum of
// frequency * code length over all symbols. Huffman codes minimise it among
// all prefix-free codes. Errors are the same as HuffmanCodes.
//
// Complexity: O(n log n) time, O(n) space.
func HuffmanTotalBits(freqs []Frequency) (int, error) {
	codes, err := HuffmanCodes(freqs)
	if err != nil {
		return 0, err
	}
	total := 0
	for i, c := range codes {
		total += freqs[i].Count * len(c.Bits)
	}
	return total, nil
}
