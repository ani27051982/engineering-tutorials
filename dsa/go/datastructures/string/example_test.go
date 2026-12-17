// Runnable examples for the string package, shown in its Go documentation and
// checked by go test.
//
// Author: Animesh Kumar Dubey

package string_test

import (
	"fmt"

	dsstring "tutorials/dsa/datastructures/string"
)

// Example uses the builder and the string functions. The package is
// imported as dsstring because "string" is Go's built-in type.
func Example() {
	b := dsstring.NewBuilder()
	b.Append("hello")
	_ = b.Insert(5, " world")
	b.Reverse()
	fmt.Println(b.String(), b.Length(), b.Capacity())

	fmt.Println(dsstring.ReverseWords("  the sky   is blue "))
	fmt.Println(dsstring.IsAnagram("listen", "silent"), dsstring.IsAnagram("Listen", "silent"))
	enc, _ := dsstring.RLEEncode("aaabccdddddddddddd")
	dec, _ := dsstring.RLEDecode(enc)
	fmt.Println(enc, dec)
	fmt.Println(dsstring.LongestCommonPrefix([]string{"flower", "flow", "flight"}))
	// Output:
	// dlrow olleh 11 16
	// blue is sky the
	// true false
	// 3a1b2c12d aaabccdddddddddddd
	// fl
}
