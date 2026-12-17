// Unit tests for huffman.go in the huffmancoding package.
//
// Author: Animesh Kumar Dubey

package huffmancoding

import (
	"errors"
	"math/rand"
	"slices"
	"strconv"
	"strings"
	"testing"
)

func TestHuffmanCodes(t *testing.T) {
	cases := []struct {
		name  string
		in    []Frequency
		want  []Code
		total int
	}{
		{"CLRS", []Frequency{{"a", 45}, {"b", 13}, {"c", 12}, {"d", 16}, {"e", 9}, {"f", 5}},
			[]Code{{"a", "0"}, {"b", "101"}, {"c", "100"}, {"d", "111"}, {"e", "1101"}, {"f", "1100"}}, 224},
		{"single symbol gets 0", []Frequency{{"x", 7}}, []Code{{"x", "0"}}, 7},
		{"two symbols", []Frequency{{"a", 1}, {"b", 1}}, []Code{{"a", "0"}, {"b", "1"}}, 2},
		// After merging a and b (2), the leaf c (2, id 2) beats the merged node
		// (2, id 3), so c is popped first and goes left.
		{"leaf ties with merged node", []Frequency{{"a", 1}, {"b", 1}, {"c", 2}},
			[]Code{{"a", "10"}, {"b", "11"}, {"c", "0"}}, 6},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			got, err := HuffmanCodes(c.in)
			if err != nil || !slices.Equal(got, c.want) {
				t.Errorf("HuffmanCodes = %v, %v; want %v", got, err, c.want)
			}
			total, err := HuffmanTotalBits(c.in)
			if err != nil || total != c.total {
				t.Errorf("HuffmanTotalBits = %d, %v; want %d", total, err, c.total)
			}
		})
	}
}

// No code may be a prefix of another, or decoding would be ambiguous.
func TestHuffmanCodesArePrefixFree(t *testing.T) {
	rng := rand.New(rand.NewSource(3))
	for trial := 0; trial < 100; trial++ {
		n := 1 + rng.Intn(12)
		in := make([]Frequency, n)
		for i := range in {
			in[i] = Frequency{Symbol: "s" + strconv.Itoa(i), Count: 1 + rng.Intn(20)}
		}
		codes, err := HuffmanCodes(in)
		if err != nil {
			t.Fatal(err)
		}
		for i := range codes {
			if codes[i].Bits == "" {
				t.Fatalf("%v: empty code for %s", in, codes[i].Symbol)
			}
			for j := range codes {
				if i != j && strings.HasPrefix(codes[j].Bits, codes[i].Bits) {
					t.Fatalf("%v: %q is a prefix of %q", in, codes[i].Bits, codes[j].Bits)
				}
			}
		}
	}
}

func TestHuffmanErrors(t *testing.T) {
	cases := []struct {
		in   []Frequency
		want error
	}{
		{nil, ErrNoSymbols},
		{[]Frequency{{"a", 0}, {"b", 1}}, ErrNonPositiveFrequency},
		{[]Frequency{{"a", -3}}, ErrNonPositiveFrequency},
		{[]Frequency{{"a", 1}, {"a", 2}}, ErrDuplicateSymbol},
	}
	for _, c := range cases {
		if _, err := HuffmanCodes(c.in); !errors.Is(err, c.want) {
			t.Errorf("HuffmanCodes(%v) error = %v, want %v", c.in, err, c.want)
		}
		if _, err := HuffmanTotalBits(c.in); !errors.Is(err, c.want) {
			t.Errorf("HuffmanTotalBits(%v) error = %v, want %v", c.in, err, c.want)
		}
	}
}
