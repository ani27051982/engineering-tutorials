// Command demo runs the Adapter lesson and prints each step.
//
// A legacy sensor reports tenths of a degree Fahrenheit; FahrenheitAdapter
// makes it look like a TemperatureSensor that speaks Celsius, so Average can
// mix it with a native Celsius sensor. The demo also shows the "disconnected"
// sentinel turning into an error and Average skipping that sensor.
//
// Go cannot put a runnable main in a library package, so this demo is its own
// package main next to the lesson and uses only the exported API. Run it from
// designpatterns/go:
//
//	go run ./structural/adapter/demo
//
// Author: Animesh Kumar Dubey
package main

import (
	"fmt"

	"tutorials/designpatterns/structural/adapter"
)

func main() {
	fmt.Println("== Adapter ==")
	legacy := adapter.NewLegacyFahrenheitSensor(986) // 98.6 °F
	adapted := adapter.NewFahrenheitAdapter(legacy)
	c, _ := adapted.Celsius()
	fmt.Printf("legacy reads %d tenths °F -> adapter Celsius() = %.2f\n", legacy.ReadTenthsFahrenheit(), c)

	legacy.SetReading(320) // freezing point: the adapter reads live, it does not cache
	c, _ = adapted.Celsius()
	fmt.Printf("SetReading(320) -> Celsius() = %.2f\n", c)

	// The client code (Average) only knows TemperatureSensor; it cannot tell
	// the adapted legacy sensor from a native one.
	native := adapter.CelsiusSensor{Value: 21.5}
	avg, _ := adapter.Average(adapted, native)
	fmt.Printf("Average(adapted 0.00, native 21.50) -> %.2f\n", avg)

	// The legacy "disconnected" magic number becomes a proper error value.
	legacy.SetReading(adapter.LegacyDisconnected)
	if _, err := adapted.Celsius(); err != nil {
		fmt.Printf("SetReading(%d) -> Celsius() error: %v\n", adapter.LegacyDisconnected, err)
	}
	avg, _ = adapter.Average(adapted, native)
	fmt.Printf("Average(disconnected, native 21.50) -> %.2f (unavailable sensor skipped)\n", avg)

	// Edge case: no usable sensor at all.
	if _, err := adapter.Average(adapted); err != nil {
		fmt.Printf("Average(disconnected only) -> error: %v\n", err)
	}
}
