// Package adapter shows the Adapter pattern: the rest of the program speaks
// the TemperatureSensor interface (Celsius, errors as values) while an old
// LegacyFahrenheitSensor speaks its own dialect (tenths of a degree
// Fahrenheit as an int, with a magic number for "disconnected"). The
// FahrenheitAdapter wraps the legacy type and translates both the unit and
// the error convention, so neither side has to change.
//
// Author: Animesh Kumar Dubey
package adapter

import (
	"errors"
	"math"
)

// ErrSensorUnavailable means the sensor could not produce a reading.
var ErrSensorUnavailable = errors.New("adapter: sensor unavailable")

// TemperatureSensor is the target interface the application depends on.
type TemperatureSensor interface {
	// Celsius returns the current temperature in degrees Celsius.
	Celsius() (float64, error)
}

// LegacyDisconnected is the magic value the legacy firmware returns when the
// probe is unplugged. Magic values are exactly what adapters hide.
const LegacyDisconnected = -9999

// LegacyFahrenheitSensor is the adaptee: an existing type we cannot change.
type LegacyFahrenheitSensor struct {
	tenthsF int
}

// NewLegacyFahrenheitSensor returns a sensor that reports tenthsF
// (e.g. 986 means 98.6 °F).
func NewLegacyFahrenheitSensor(tenthsF int) *LegacyFahrenheitSensor {
	return &LegacyFahrenheitSensor{tenthsF: tenthsF}
}

// SetReading changes the simulated reading (tenths of °F).
func (s *LegacyFahrenheitSensor) SetReading(tenthsF int) { s.tenthsF = tenthsF }

// ReadTenthsFahrenheit is the legacy API: tenths of °F, or LegacyDisconnected.
func (s *LegacyFahrenheitSensor) ReadTenthsFahrenheit() int { return s.tenthsF }

// FahrenheitAdapter makes a LegacyFahrenheitSensor satisfy TemperatureSensor.
// It holds the adaptee by composition (not embedding) so the legacy method
// does not leak into the adapter's public API.
type FahrenheitAdapter struct {
	legacy *LegacyFahrenheitSensor
}

// compile-time proof that the adapter implements the target interface.
var _ TemperatureSensor = (*FahrenheitAdapter)(nil)

// NewFahrenheitAdapter wraps legacy.
func NewFahrenheitAdapter(legacy *LegacyFahrenheitSensor) *FahrenheitAdapter {
	return &FahrenheitAdapter{legacy: legacy}
}

// Celsius converts the legacy reading: C = (F - 32) * 5 / 9, rounded to two
// decimals so callers do not see float noise such as 36.99999999.
func (a *FahrenheitAdapter) Celsius() (float64, error) {
	raw := a.legacy.ReadTenthsFahrenheit()
	if raw == LegacyDisconnected {
		return 0, ErrSensorUnavailable
	}
	f := float64(raw) / 10
	c := (f - 32) * 5 / 9
	return math.Round(c*100) / 100, nil
}

// CelsiusSensor is a modern sensor that already implements the interface;
// it exists to show both kinds can be used interchangeably.
type CelsiusSensor struct {
	Value float64
}

// Celsius returns the stored value.
func (s CelsiusSensor) Celsius() (float64, error) { return s.Value, nil }

// Average reads every sensor and returns the mean temperature, skipping
// unavailable ones. It returns ErrSensorUnavailable if none could be read.
// It depends only on TemperatureSensor, which is the point of the adapter.
func Average(sensors ...TemperatureSensor) (float64, error) {
	var sum float64
	var n int
	for _, s := range sensors {
		c, err := s.Celsius()
		if errors.Is(err, ErrSensorUnavailable) {
			continue
		}
		if err != nil {
			return 0, err
		}
		sum += c
		n++
	}
	if n == 0 {
		return 0, ErrSensorUnavailable
	}
	return math.Round(sum/float64(n)*100) / 100, nil
}
