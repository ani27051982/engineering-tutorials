// Unit tests for insertion_sort.go in the insertionsort package.
//
// Author: Animesh Kumar Dubey

package insertionsort

import (
	"testing"

	"tutorials/dsa/algorithms/sorting/internal/sortcheck"
)

func TestContract(t *testing.T) { sortcheck.Contract(t, InsertionSort[int]) }

func TestWorksOnStrings(t *testing.T) { sortcheck.Strings(t, InsertionSort[string]) }
