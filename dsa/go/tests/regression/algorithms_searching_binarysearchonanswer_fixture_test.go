//go:build regression

// Regression tests: algorithms searching binarysearchonanswer fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"encoding/json"
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/searching/binarysearchonanswer"
)

// TestCoreFixtureSearchingIntegerSqrt replays searching.json "integer_sqrt"
// (up to 2^53 - 1, and "error" for a negative n).
func TestCoreFixtureSearchingIntegerSqrt(t *testing.T) {
	var f struct {
		Cases []struct {
			N        int             `json:"n"`
			Expected json.RawMessage `json:"expected"`
		} `json:"integer_sqrt"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no integer_sqrt cases")
	}
	for _, c := range f.Cases {
		t.Run(fmt.Sprint(c.N), func(t *testing.T) {
			got, err := binarysearchonanswer.IntSqrt(c.N)
			coreCheckOutcome(t, "IntSqrt", got, err, c.Expected)
		})
	}
}

// TestCoreFixtureSearchingShipWithinDays replays searching.json
// "ship_within_days".
func TestCoreFixtureSearchingShipWithinDays(t *testing.T) {
	var f struct {
		Cases []struct {
			Name     string          `json:"name"`
			Weights  []int           `json:"weights"`
			Days     int             `json:"days"`
			Expected json.RawMessage `json:"expected"`
		} `json:"ship_within_days"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no ship_within_days cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			got, err := binarysearchonanswer.ShipWithinDays(c.Weights, c.Days)
			coreCheckOutcome(t, "ShipWithinDays", got, err, c.Expected)
		})
	}
}

// TestCoreFixtureSearchingMinEatingSpeed replays searching.json
// "min_eating_speed" (Koko eating bananas).
func TestCoreFixtureSearchingMinEatingSpeed(t *testing.T) {
	var f struct {
		Cases []struct {
			Name     string          `json:"name"`
			Piles    []int           `json:"piles"`
			H        int             `json:"h"`
			Expected json.RawMessage `json:"expected"`
		} `json:"min_eating_speed"`
	}
	loadFixture(t, "algorithms/searching.json", &f)
	if len(f.Cases) == 0 {
		t.Fatal("no min_eating_speed cases")
	}
	for _, c := range f.Cases {
		t.Run(c.Name, func(t *testing.T) {
			got, err := binarysearchonanswer.MinEatingSpeed(c.Piles, c.H)
			coreCheckOutcome(t, "MinEatingSpeed", got, err, c.Expected)
		})
	}
}
