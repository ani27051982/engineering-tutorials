# Bridge (Go)

**What it is.** Split an abstraction from its implementation so the two can
vary independently. Remotes (`BasicRemote`, `AdvancedRemote`) are the
abstraction; devices (`Tv`, `Radio`) are the implementation. A remote holds a
`Device` interface value (that field is the bridge), so any remote drives any
device.

## How it works

* The *implementation* side, the `Device` interface, offers primitive
  operations: `Enable`, `Disable`, `SetVolume`, `SetChannel` and getters.
  `Tv` and `Radio` embed one unexported `device` struct and differ only in
  their name and starting values.
* The *abstraction*, `BasicRemote`, builds user-facing buttons from those
  primitives: `TogglePower`, `VolumeUp`, `ChannelDown`, ...
* The *refined abstraction*, `AdvancedRemote`, embeds `*BasicRemote` and adds
  `Mute` and `Tune(c)`, still for every device.
* Rules sit where they belong: the device clamps its volume to 0..100 and
  rejects channels it does not have (`ErrNoSuchChannel`); the remote ignores
  every button but power while the device is off and wraps channels around.

Without the bridge you would write `BasicTvRemote`, `BasicRadioRemote`,
`AdvancedTvRemote`, ...: remotes × devices types. With it, remotes + devices.

## When to use it

* Two dimensions vary independently (shapes × renderers, notifications ×
  channels, remotes × devices).
* You want to choose or swap the implementation at run time.
* Platform-specific code should hide behind one interface (as `database/sql`
  does with its drivers) while the high-level logic stays shared.

## Trade-offs

* Pro: no type explosion; each side grows on its own.
* Pro: the abstraction can be tested with a fake `Device`.
* Con: one more indirection; overkill with only one implementation.
* Con: the `Device` interface must be general enough for every remote.

Bridge vs [adapter](../adapter/README.md): an adapter makes an *existing*
type fit an interface after the fact; a bridge is designed in from the start.

## API

```go
const VolumeStep = 10
type Device interface {
    Name() string; IsEnabled() bool; Enable(); Disable()
    Volume() int; SetVolume(v int)             // clamped to 0..100
    Channel() int; SetChannel(c int) error     // ErrNoSuchChannel outside 1..ChannelCount()
    ChannelCount() int; Status() string        // "Tv: on, volume 30, channel 1"
}
func NewTv() *Tv       // volume 30, 99 channels, off
func NewRadio() *Radio // volume 20, 5 channels, off
func NewBasicRemote(d Device) *BasicRemote // Device, TogglePower, VolumeUp/Down, ChannelUp/Down
func NewAdvancedRemote(d Device) *AdvancedRemote // + Mute(), Tune(c) error
```

## Usage

```go
r := bridge.NewAdvancedRemote(bridge.NewRadio())
r.TogglePower()
r.ChannelDown() // wraps from 1 to 5
r.Mute()
r.Device().Status() // "Radio: on, volume 0, channel 5"
```

## Common mistakes

* A type switch on the device inside the remote (`case *Tv:`): the bridge is
  gone and every new device touches every remote.
* Clamping in the remote instead of the device: a second remote forgets it.
* Wrapping channels with `(c-2)%n + 1`: Go's `%` keeps the sign of a negative
  operand, so channel 1 goes down to 0. Write the wrap out.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./structural/bridge/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
