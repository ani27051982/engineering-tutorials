# Bridge (Rust)

**What it is.** Split an abstraction from its implementation so the two can
vary independently. Remotes (`BasicRemote`, `AdvancedRemote`) are the
abstraction; devices (`Tv`, `Radio`) are the implementation. A remote holds a
`Box<dyn Device>` (that box is the bridge), so any remote drives any device.

## How it works

* The *implementation* side, the `Device` trait, offers primitive operations:
  `enable`, `disable`, `set_volume`, `set_channel` and getters, plus a
  provided `status()`. `Tv` and `Radio` are newtypes over one private
  `DeviceState`; a small macro implements `Device` for both.
* The *abstraction* is the `Remote` trait. A remote only says how to reach its
  device (`device`, `device_mut`); the shared buttons (`toggle_power`,
  `volume_up`, `channel_down`, ...) are provided methods written against
  `dyn Device`.
* `AdvancedRemote` is the *refined abstraction*: it implements `Remote` too
  and adds `mute()` and `tune(channel)`.
* Rules sit where they belong: the device clamps its volume to 0..=100 and
  rejects channels it does not have (`DeviceError::NoSuchChannel`); the remote
  ignores every button but power while the device is off and wraps channels.

Without the bridge you would write `BasicTvRemote`, `BasicRadioRemote`,
`AdvancedTvRemote`, ...: remotes × devices types. With it, remotes + devices.

## When to use it

* Two dimensions vary independently (shapes × renderers, notifications ×
  channels, remotes × devices).
* You want to choose or swap the implementation at run time.
* Platform-specific code should hide behind one trait while the high-level
  logic stays shared.

## Trade-offs

* Pro: no type explosion; each side grows on its own.
* Pro: the abstraction can be tested with a fake `Device`.
* Con: dynamic dispatch and one more indirection; with a single implementation
  a generic parameter (`BasicRemote<D: Device>`) or no bridge at all is simpler.
* Con: the `Device` trait must be general enough for every remote.

Bridge vs [adapter](../adapter/README.md): an adapter makes an *existing*
type fit a trait after the fact; a bridge is designed in from the start.

## API

| Item | Meaning |
|---|---|
| `trait Device` | `name()`, `is_enabled()`, `enable()`, `disable()`, `volume()`, `set_volume(v)` (clamped), `channel()`, `set_channel(c) -> Result<(), DeviceError>`, `channel_count()`, `status()` |
| `Tv::new()` | off, volume 30, channel 1, 99 channels |
| `Radio::new()` | off, volume 20, channel 1, 5 channels |
| `trait Remote` | `device()`, `device_mut()`, `toggle_power()`, `volume_up()`, `volume_down()`, `channel_up()`, `channel_down()` |
| `BasicRemote::new(Box<dyn Device>)` | implements `Remote` |
| `AdvancedRemote::new(Box<dyn Device>)` | implements `Remote`, plus `mute()` and `tune(c) -> Result<(), DeviceError>` |
| `VOLUME_STEP` | 10 |

`status()` reads like `Tv: on, volume 30, channel 1`.

## Usage

```rust
use designpatterns::structural::bridge::{AdvancedRemote, Radio, Remote};

let mut remote = AdvancedRemote::new(Box::new(Radio::new()));
remote.toggle_power();
remote.channel_down(); // wraps from 1 to 5
remote.mute();
assert_eq!(remote.device().status(), "Radio: on, volume 0, channel 5");
```

## Common mistakes

* Downcasting the device inside the remote (`Any`, or a `kind()` match): the
  bridge is gone and every new device touches every remote.
* Clamping in the remote instead of the device: a second remote forgets it.
* Wrapping channels with `(c - 2) % n + 1`: Rust's `%` keeps the sign, so
  channel 1 goes down to 0. Write the wrap out (or use `rem_euclid`).

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example structural_bridge
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
