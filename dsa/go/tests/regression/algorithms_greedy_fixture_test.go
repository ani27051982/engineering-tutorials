//go:build regression

// Regression tests: algorithms greedy fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"math"
	"testing"

	"tutorials/dsa/algorithms/greedy/activityselection"
	"tutorials/dsa/algorithms/greedy/fractionalknapsack"
	"tutorials/dsa/algorithms/greedy/huffmancoding"
	"tutorials/dsa/algorithms/greedy/jobsequencing"
)

// TestMoreFixtureGreedy runs algorithms/greedy.json, one section per
// algorithm folder.
func TestMoreFixtureGreedy(t *testing.T) {
	var f struct {
		ActivitySelection []struct {
			Name       string          `json:"name"`
			Activities [][2]int        `json:"activities"`
			Expected   json.RawMessage `json:"expected"`
		} `json:"activity_selection"`
		FractionalKnapsack []struct {
			Name     string          `json:"name"`
			Weights  []int           `json:"weights"`
			Values   []int           `json:"values"`
			Capacity int             `json:"capacity"`
			Expected json.RawMessage `json:"expected"`
		} `json:"fractional_knapsack"`
		Huffman []struct {
			Name        string              `json:"name"`
			Frequencies [][]json.RawMessage `json:"frequencies"`
			Codes       json.RawMessage     `json:"codes"`
			TotalBits   json.RawMessage     `json:"total_bits"`
		} `json:"huffman"`
		JobSequencing []struct {
			Name     string              `json:"name"`
			Jobs     [][]json.RawMessage `json:"jobs"`
			Expected json.RawMessage     `json:"expected"`
		} `json:"job_sequencing"`
	}
	loadFixture(t, "algorithms/greedy.json", &f)
	if len(f.ActivitySelection) == 0 || len(f.FractionalKnapsack) == 0 || len(f.Huffman) == 0 || len(f.JobSequencing) == 0 {
		t.Fatal("algorithms/greedy.json is missing a key")
	}

	for _, c := range f.ActivitySelection {
		t.Run("activity_selection/"+c.Name, func(t *testing.T) {
			got, err := activityselection.ActivitySelection(c.Activities)
			moreCheck(t, "ActivitySelection", got, err, c.Expected)
		})
	}
	for _, c := range f.FractionalKnapsack {
		t.Run("fractional_knapsack/"+c.Name, func(t *testing.T) {
			got, err := fractionalknapsack.FractionalKnapsack(c.Weights, c.Values, c.Capacity)
			if moreIsError(c.Expected) {
				if err == nil {
					t.Errorf("got %v, want an error", got)
				}
				return
			}
			var want float64
			if e := json.Unmarshal(c.Expected, &want); e != nil {
				t.Fatal(e)
			}
			if err != nil || math.Abs(got-want) > 1e-6 { // the only float output: tolerance 1e-6
				t.Errorf("got %v, %v; want %v", got, err, want)
			}
		})
	}
	for _, c := range f.Huffman {
		t.Run("huffman/"+c.Name, func(t *testing.T) {
			freqs := make([]huffmancoding.Frequency, len(c.Frequencies))
			for i, pair := range c.Frequencies {
				moreDecodeTuple(t, pair, &freqs[i].Symbol, &freqs[i].Count)
			}
			codes, err := huffmancoding.HuffmanCodes(freqs)
			asPairs := make([][]string, len(codes)) // fixture shape: [[symbol, code], ...]
			for i, code := range codes {
				asPairs[i] = []string{code.Symbol, code.Bits}
			}
			moreCheck(t, "HuffmanCodes", asPairs, err, c.Codes)
			total, err := huffmancoding.HuffmanTotalBits(freqs)
			moreCheck(t, "HuffmanTotalBits", total, err, c.TotalBits)
		})
	}
	for _, c := range f.JobSequencing {
		t.Run("job_sequencing/"+c.Name, func(t *testing.T) {
			jobs := make([]jobsequencing.Job, len(c.Jobs))
			for i, tuple := range c.Jobs {
				moreDecodeTuple(t, tuple, &jobs[i].ID, &jobs[i].Deadline, &jobs[i].Profit)
			}
			got, err := jobsequencing.JobSequencing(jobs)
			moreCheck(t, "JobSequencing", got, err, c.Expected)
		})
	}
}

// moreDecodeTuple decodes a heterogeneous JSON array such as ["a", 2, 100]
// element by element into the given pointers.
func moreDecodeTuple(t *testing.T, tuple []json.RawMessage, dst ...any) {
	t.Helper()
	if len(tuple) != len(dst) {
		t.Fatalf("tuple %v: want %d elements", tuple, len(dst))
	}
	for i, raw := range tuple {
		if err := json.Unmarshal(raw, dst[i]); err != nil {
			t.Fatalf("tuple element %s: %v", raw, err)
		}
	}
}
