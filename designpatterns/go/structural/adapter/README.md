# Adapter (Go)

**What it is.** A wrapper that makes an existing type satisfy an interface it
was not written for. `FahrenheitAdapter` lets a `LegacyFahrenheitSensor`
(tenths of a degree Fahrenheit as an `int`, `-9999` for "disconnected") be
used wherever the program expects a `TemperatureSensor` (Celsius as `float64`
plus an `error`).

**When to use it.** Integrating legacy code, third-party libraries or other
teams' APIs whose shape you cannot change, without letting their conventions
spread through your code.

## Trade-offs

* Pro: the rest of the program depends only on `TemperatureSensor`; old and
  new sensors mix freely (see `Average`).
* Pro: translation (units, magic numbers to errors) lives in one place.
* Con: one more type per adaptee; a leaky adapter (one that exposes the legacy
  quirks) brings no benefit.
* Go note: interfaces are satisfied implicitly, so the adapter needs no
  `implements` clause. `var _ TemperatureSensor = (*FahrenheitAdapter)(nil)`
  is a compile-time check that it really does.

## API

```go
type TemperatureSensor interface { Celsius() (float64, error) }
func NewLegacyFahrenheitSensor(tenthsF int) *LegacyFahrenheitSensor
func NewFahrenheitAdapter(l *LegacyFahrenheitSensor) *FahrenheitAdapter
func (a *FahrenheitAdapter) Celsius() (float64, error) // ErrSensorUnavailable
func Average(sensors ...TemperatureSensor) (float64, error)
```

## Usage

```go
legacy := adapter.NewLegacyFahrenheitSensor(986) // 98.6 °F
var s adapter.TemperatureSensor = adapter.NewFahrenheitAdapter(legacy)
c, err := s.Celsius() // 37, nil
```

## Common mistakes

* Embedding the adaptee (`struct{ *LegacyFahrenheitSensor }`): its legacy
  methods leak into the adapter's API.
* Passing magic values through instead of turning them into errors.
* Caching a reading inside the adapter so it goes stale.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./structural/adapter/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
