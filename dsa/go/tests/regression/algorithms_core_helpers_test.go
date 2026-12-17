//go:build regression

// Regression tests: algorithms core helpers.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"bytes"
	"cmp"
	"encoding/json"
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/sorting/bubblesort"
	"tutorials/dsa/algorithms/sorting/bucketsort"
	"tutorials/dsa/algorithms/sorting/countingsort"
	"tutorials/dsa/algorithms/sorting/heapsort"
	"tutorials/dsa/algorithms/sorting/insertionsort"
	"tutorials/dsa/algorithms/sorting/mergesort"
	"tutorials/dsa/algorithms/sorting/quicksort"
	"tutorials/dsa/algorithms/sorting/radixsort"
	"tutorials/dsa/algorithms/sorting/selectionsort"
	"tutorials/dsa/algorithms/sorting/shellsort"
	"tutorials/dsa/algorithms/sorting/timsort"
)

// Helpers for the CORE part of the regression suite (sorting, searching,
// graph traversal, shortest paths, minimum spanning trees, graph ordering).
// Every top-level name starts with "core" or "TestCore" so it cannot clash
// with the other parts' files in this shared package.

// coreIsError reports whether a raw fixture value is the "error" marker.
// Fixture fields that can be either a value or "error" are decoded as
// json.RawMessage and checked with this first.
func coreIsError(raw json.RawMessage) bool {
	var s string
	return json.Unmarshal(raw, &s) == nil && s == errorMarker
}

// coreDecode decodes a raw fixture value that is known not to be "error".
func coreDecode(t *testing.T, raw json.RawMessage, v any) {
	t.Helper()
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.UseNumber()
	if err := dec.Decode(v); err != nil {
		t.Fatalf("decoding %s: %v", raw, err)
	}
}

// coreCheckOutcome compares one call's (result, error) with a fixture value
// that is either "error" or the expected JSON value.
func coreCheckOutcome(t *testing.T, label string, got any, err error, want json.RawMessage) {
	t.Helper()
	if coreIsError(want) {
		if err == nil {
			t.Errorf("%s: got %v, want an error", label, got)
		}
		return
	}
	if err != nil {
		t.Errorf("%s: unexpected error %v", label, err)
		return
	}
	var w any
	coreDecode(t, want, &w)
	assertJSONEqual(t, label, got, w)
}

// coreSortRecord is one [key, tag] record of sorting.json stability_cases.
// Sorts compare the key only; the tag shows whether equal keys kept their
// input order.
type coreSortRecord struct {
	Key int
	Tag string
}

// UnmarshalJSON reads the fixture's [key, "tag"] pair.
func (r *coreSortRecord) UnmarshalJSON(data []byte) error {
	var pair []json.RawMessage
	if err := json.Unmarshal(data, &pair); err != nil {
		return err
	}
	if len(pair) != 2 {
		return fmt.Errorf("record %s is not a [key, tag] pair", data)
	}
	if err := json.Unmarshal(pair[0], &r.Key); err != nil {
		return err
	}
	return json.Unmarshal(pair[1], &r.Tag)
}

// MarshalJSON writes the record back as [key, "tag"], so results compare
// with the fixture as JSON.
func (r coreSortRecord) MarshalJSON() ([]byte, error) {
	return json.Marshal([]any{r.Key, r.Tag})
}

// coreByKey compares records by key only (never by tag).
func coreByKey(a, b coreSortRecord) int { return cmp.Compare(a.Key, b.Key) }

// coreRecordKey extracts the integer key for the counting-based sorts.
func coreRecordKey(r coreSortRecord) int { return r.Key }

// coreAllSorts maps the fixture's snake_case sort names to the Go functions.
var coreAllSorts = map[string]func([]int) []int{
	"bubble_sort":    bubblesort.BubbleSort[int],
	"selection_sort": selectionsort.SelectionSort[int],
	"insertion_sort": insertionsort.InsertionSort[int],
	"merge_sort":     mergesort.MergeSort[int],
	"quick_sort":     quicksort.QuickSort[int],
	"heap_sort":      heapsort.HeapSort[int],
	"counting_sort":  countingsort.CountingSort,
	"radix_sort":     radixsort.RadixSort,
	"bucket_sort":    bucketsort.BucketSort,
	"shell_sort":     shellsort.ShellSort[int],
	"tim_sort":       timsort.TimSort[int],
}

// coreStableSorts maps the fixture's stable sort names to their record APIs.
var coreStableSorts = map[string]func([]coreSortRecord) []coreSortRecord{
	"bubble_sort":    func(r []coreSortRecord) []coreSortRecord { return bubblesort.BubbleSortFunc(r, coreByKey) },
	"insertion_sort": func(r []coreSortRecord) []coreSortRecord { return insertionsort.InsertionSortFunc(r, coreByKey) },
	"merge_sort":     func(r []coreSortRecord) []coreSortRecord { return mergesort.MergeSortFunc(r, coreByKey) },
	"tim_sort":       func(r []coreSortRecord) []coreSortRecord { return timsort.TimSortFunc(r, coreByKey) },
	"counting_sort":  func(r []coreSortRecord) []coreSortRecord { return countingsort.CountingSortByKey(r, coreRecordKey) },
	"radix_sort":     func(r []coreSortRecord) []coreSortRecord { return radixsort.RadixSortByKey(r, coreRecordKey) },
}

// coreSortCase is the {name, input, expected} shape of sorting.json's
// cases, extra_cases and wide_range_cases.
type coreSortCase struct {
	Name     string `json:"name"`
	Input    []int  `json:"input"`
	Expected []int  `json:"expected"`
}

// coreAlgorithmsNamed returns the functions listed by a fixture key such as
// sorting.json "algorithms", failing the test if the fixture names one this
// language does not map (so a new fixture entry can never be skipped
// silently).
func coreAlgorithmsNamed[F any](t *testing.T, names []string, table map[string]F) map[string]F {
	t.Helper()
	if len(names) == 0 {
		t.Fatal("fixture lists no algorithms")
	}
	out := make(map[string]F, len(names))
	for _, name := range names {
		f, ok := table[name]
		if !ok {
			t.Fatalf("fixture names %q, which has no Go mapping", name)
		}
		out[name] = f
	}
	return out
}

// coreGraphCase holds the input fields shared by the graph fixtures.
type coreGraphCase struct {
	Name     string  `json:"name"`
	N        int     `json:"n"`
	Directed bool    `json:"directed"`
	Edges    [][]int `json:"edges"`
	Source   int     `json:"source"`
}
