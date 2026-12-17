// Package string holds string lessons: a growable character buffer
// (Builder, builder.go) and five classic string functions (functions.go):
// ReverseWords, IsAnagram, RLEEncode, RLEDecode and LongestCommonPrefix.
//
// The package is named after its folder, as every lesson in this module is.
// Because "string" is also Go's built-in type, import it under another
// name:
//
//	import dsstring "tutorials/dsa/datastructures/string"
//
// Inside this package the name causes no trouble: a package's own name is
// not in scope in its files, so `string` still means the built-in type.
//
// Strings here are treated as ASCII byte sequences (one byte, one
// character), which is what the shared fixtures use.
//
// Author: Animesh Kumar Dubey
package string

import "errors"

// Errors returned by the package. Wrapped with details, so compare with
// errors.Is.
var (
	ErrIndexOutOfRange = errors.New("index out of range")
	ErrContainsDigit   = errors.New("run-length encoding input contains a digit")
	ErrMalformedRLE    = errors.New("malformed run-length encoding")
)
