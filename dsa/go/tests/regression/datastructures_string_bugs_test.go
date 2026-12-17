//go:build regression

// Regression tests: datastructures string bugs.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"strings"
	"testing"

	dsstring "tutorials/dsa/datastructures/string"
)

// Named bug regressions for the string lesson.

// Bug (string_builder_insert_triggers_growth): only Append checked the
// capacity, so an Insert past it reported a stale capacity (or, with a
// fixed array, overflowed).
func TestDSStringBuilderInsertTriggersGrowth(t *testing.T) {
	b := dsstring.NewBuilder()
	b.Append("0123456789")
	if err := b.Insert(5, "abcdefghij"); err != nil {
		t.Fatal(err)
	}
	if b.Capacity() != 32 || b.String() != "01234abcdefghij56789" {
		t.Fatalf("capacity %d text %q, want 32 and 01234abcdefghij56789", b.Capacity(), b.String())
	}
}

// Bug (rle_encode_writes_count_one): runs of length 1 were written without
// a count ("3ab"), which RLEDecode cannot read back.
func TestDSRLEEncodeWritesCountOne(t *testing.T) {
	got, err := dsstring.RLEEncode("aaabcc")
	if err != nil || got != "3a1b2c" {
		t.Fatalf("RLEEncode(aaabcc) = %q, %v; want 3a1b2c", got, err)
	}
	if back, err := dsstring.RLEDecode(got); err != nil || back != "aaabcc" {
		t.Fatalf("round trip = %q, %v", back, err)
	}
}

// Bug (rle_decode_multi_digit_counts): decoding read one digit per count,
// so "12a" became "2" copies of "a" after a stray "1".
func TestDSRLEDecodeMultiDigitCounts(t *testing.T) {
	if got, err := dsstring.RLEDecode("12a1b"); err != nil || got != strings.Repeat("a", 12)+"b" {
		t.Fatalf("RLEDecode(12a1b) = %q, %v", got, err)
	}
	if got, _ := dsstring.RLEEncode(strings.Repeat("z", 105)); got != "105z" {
		t.Fatalf("RLEEncode(105 z) = %q, want 105z", got)
	}
}

// Bug (reverse_words_collapses_multiple_spaces): splitting on " " keeps
// empty words, so runs of spaces came back as extra spaces.
func TestDSReverseWordsCollapsesMultipleSpaces(t *testing.T) {
	if got := dsstring.ReverseWords("  the   sky  is blue "); got != "blue is sky the" {
		t.Fatalf("ReverseWords = %q, want %q", got, "blue is sky the")
	}
	if got := dsstring.ReverseWords("   "); got != "" {
		t.Fatalf("ReverseWords(spaces) = %q, want empty", got)
	}
}
