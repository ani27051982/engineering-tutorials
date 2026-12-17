// Unit tests for adapter.go in the adapter package.
//
// Author: Animesh Kumar Dubey

package adapter_test

import (
	"errors"
	"testing"

	"tutorials/designpatterns/structural/adapter"
)

func TestConversion(t *testing.T) {
	cases := []struct {
		tenthsF int
		want    float64
	}{
		{320, 0},      // freezing
		{2120, 100},   // boiling
		{986, 37},     // body temperature
		{-400, -40},   // the scales meet
		{770, 25},     // room temperature
		{1000, 37.78}, // rounded to 2 decimals
	}
	for _, c := range cases {
		a := adapter.NewFahrenheitAdapter(adapter.NewLegacyFahrenheitSensor(c.tenthsF))
		got, err := a.Celsius()
		if err != nil || got != c.want {
			t.Errorf("%d tenths F -> %v, %v; want %v", c.tenthsF, got, err, c.want)
		}
	}
}

func TestDisconnectedBecomesError(t *testing.T) {
	legacy := adapter.NewLegacyFahrenheitSensor(adapter.LegacyDisconnected)
	_, err := adapter.NewFahrenheitAdapter(legacy).Celsius()
	if !errors.Is(err, adapter.ErrSensorUnavailable) {
		t.Fatalf("err = %v", err)
	}
}

func TestAdapterSeesLiveReadings(t *testing.T) {
	legacy := adapter.NewLegacyFahrenheitSensor(320)
	a := adapter.NewFahrenheitAdapter(legacy)
	legacy.SetReading(2120)
	if got, _ := a.Celsius(); got != 100 {
		t.Fatalf("adapter cached a stale reading: %v", got)
	}
}

func TestAverageMixesOldAndNewSensors(t *testing.T) {
	got, err := adapter.Average(
		adapter.NewFahrenheitAdapter(adapter.NewLegacyFahrenheitSensor(2120)), // 100
		adapter.CelsiusSensor{Value: 20},
		adapter.NewFahrenheitAdapter(adapter.NewLegacyFahrenheitSensor(adapter.LegacyDisconnected)), // skipped
	)
	if err != nil || got != 60 {
		t.Fatalf("Average = %v, %v; want 60", got, err)
	}
}

func TestAverageWithNoReadings(t *testing.T) {
	if _, err := adapter.Average(); !errors.Is(err, adapter.ErrSensorUnavailable) {
		t.Fatalf("err = %v", err)
	}
}
