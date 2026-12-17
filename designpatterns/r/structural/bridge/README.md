# Bridge (R)

**What it is.** Split an abstraction from its implementation so the two can vary
independently. Remotes (`BasicRemote`, `AdvancedRemote`) are the abstraction; devices
(`Tv`, `Radio`) are the implementation. A remote keeps a reference to a `Device` (that
reference is the bridge) and uses only the `Device` methods, so any remote drives any
device.

## How it works

* The *implementation* side, `Device`, offers primitives: `enable()`, `disable()`,
  `set_volume(v)`, `set_channel(c)` and getters. `Tv` and `Radio` only choose their name
  and starting values.
* The *abstraction*, `BasicRemote`, builds buttons from them: `toggle_power()`,
  `volume_up()`, `channel_down()`, ...
* `AdvancedRemote` (a *refined abstraction*) inherits them and adds `mute()` and
  `tune(c)`, still for every device.
* Rules sit where they belong: the device clamps its volume to 0..100 and rejects
  channels it does not have (`no_such_channel_error`); the remote ignores every button but
  power while the device is off and wraps channels around.

Without the bridge you would write `BasicTvRemote`, `BasicRadioRemote`,
`AdvancedTvRemote`, ...: remotes × devices classes. With it, remotes + devices.

## When to use it

* Two dimensions vary independently (shapes × renderers, reports × output formats,
  remotes × devices).
* You want to choose or swap the implementation at run time.

## Trade-offs

| Pros | Cons |
|---|---|
| No class explosion; each side grows on its own | One more indirection; overkill with a single implementation |
| The remote can be tested with a fake device | The `Device` interface must suit every remote |

Bridge vs [Adapter](../adapter/README.md): an adapter fits an *existing* class to an
interface after the fact; a bridge is designed in from the start.

## API

| Name | Purpose |
|---|---|
| `Device` | `name()`, `is_enabled()`, `enable()`, `disable()`, `volume()`, `set_volume(v)` (clamped), `channel()`, `set_channel(c)`, `channel_count()`, `status()` |
| `Tv$new()` | Off, volume 30, channel 1, 99 channels |
| `Radio$new()` | Off, volume 20, channel 1, 5 channels |
| `BasicRemote$new(device)` | `device()`, `toggle_power()`, `volume_up()`, `volume_down()`, `channel_up()`, `channel_down()` |
| `AdvancedRemote$new(device)` | Adds `mute()` and `tune(channel)` |
| `VOLUME_STEP` | 10 |

`status()` reads like `"Tv: on, volume 30, channel 1"`.

## Usage

```r
remote <- AdvancedRemote$new(Radio$new())
remote$toggle_power()
remote$channel_down()      # wraps from 1 to 5
remote$mute()
remote$device()$status()   # "Radio: on, volume 0, channel 5"
```

## Common mistakes

* `if (inherits(device, "Tv"))` inside a remote: the bridge is gone and every new device
  touches every remote.
* Clamping in the remote instead of the device: a second remote forgets it.
* Porting the channel wrap `(c - 2) %% n + 1` from R to Java, JavaScript, Go or Rust:
  R's `%%` is floored, theirs keeps the sign and gives channel 0. The code writes the wrap
  out so it reads the same in every language.

## How to run

`bridge.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript structural/bridge/bridge.R
```
