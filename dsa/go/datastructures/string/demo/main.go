// Command demo walks through the string lesson: a growable byte Builder and
// the string helpers ReverseWords, IsAnagram, run-length encoding and
// LongestCommonPrefix, with their edge cases and errors.
//
// Go cannot put a runnable main in a library package, so the demo lives in
// its own package next to the lesson. Run it from dsa/go:
//
//	go run ./datastructures/string/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	str "tutorials/dsa/datastructures/string"
)

func main() {
	fmt.Println("== String builder ==")
	b := str.NewBuilder()
	b.Append("hello")
	b.Append(" world")
	fmt.Printf("append hello, \" world\" -> %q (length %d, capacity %d)\n", b.String(), b.Length(), b.Capacity())
	_ = b.Insert(5, ",")
	fmt.Printf("insert(5, \",\") -> %q\n", b.String())
	_ = b.Delete(0, 7)
	c, _ := b.CharAt(0)
	fmt.Printf("delete(0, 7) -> %q, charAt(0) %q\n", b.String(), c)
	b.Reverse()
	fmt.Printf("reverse -> %q\n", b.String())
	// Appending past the capacity doubles the buffer, like the dynamic array.
	b.Append(" and a much longer tail")
	fmt.Printf("append long tail -> length %d, capacity %d\n", b.Length(), b.Capacity())
	if _, err := b.CharAt(99); err != nil {
		fmt.Printf("charAt(99) -> error: %v\n", err)
	}

	fmt.Println()
	fmt.Println("== String helpers ==")
	fmt.Printf("reverseWords(%q) -> %q\n", "  the sky  is blue ", str.ReverseWords("  the sky  is blue "))
	fmt.Printf("isAnagram(listen, silent) -> %v, isAnagram(rat, car) -> %v\n", str.IsAnagram("listen", "silent"), str.IsAnagram("rat", "car"))
	enc, _ := str.RLEEncode("aaabccdddd")
	dec, _ := str.RLEDecode(enc)
	fmt.Printf("rleEncode(aaabccdddd) -> %q, rleDecode -> %q\n", enc, dec)
	fmt.Printf("longestCommonPrefix [flower flow flight] -> %q\n", str.LongestCommonPrefix([]string{"flower", "flow", "flight"}))
	fmt.Printf("longestCommonPrefix [] -> %q (empty input)\n", str.LongestCommonPrefix([]string{}))
	// Digits would be ambiguous with the counts, so encoding refuses them.
	if _, err := str.RLEEncode("a1"); err != nil {
		fmt.Printf("rleEncode(a1) -> error: %v\n", err)
	}
	if _, err := str.RLEDecode("3"); err != nil {
		fmt.Printf("rleDecode(3) -> error: %v\n", err)
	}
}
