# Bridge

**Split an abstraction from its implementation so the two can vary
independently.** Remotes (`BasicRemote`, `AdvancedRemote`) are the
abstraction; devices (`Tv`, `Radio`) are the implementation. Any remote works
with any device because a remote only uses the `Device` interface.

## How it works

- The *implementation* interface, `Device`, offers primitive operations:
  `enable()`, `disable()`, `set_volume(v)`, `set_channel(c)`, and getters.
- The *abstraction*, `BasicRemote`, holds a reference to some `Device` (that
  reference is the bridge) and builds user-facing buttons out of those
  primitives: `toggle_power()`, `volume_up()`, `channel_down()`, ...
- A *refined abstraction*, `AdvancedRemote`, adds `mute()` and `tune(c)` and
  still works with every device.
- Rules sit where they belong: the device clamps its volume to 0..100 and
  rejects channels it does not have; the remote ignores every button but power
  while the device is off and wraps channels around (after the last comes 1).

Without the bridge you would write `BasicTvRemote`, `BasicRadioRemote`,
`AdvancedTvRemote`, ...: remotes x devices classes. With it, remotes + devices.

## When to use it

- Two dimensions vary independently (shapes x renderers, notifications x
  channels, remotes x devices).
- You want to choose or swap the implementation at run time.
- Platform-specific code should hide behind one interface while the
  high-level logic stays shared.

## Trade-offs

- Pro: no class explosion; each side grows on its own.
- Pro: the abstraction can be tested with a fake device.
- Con: one more indirection; overkill when there is only one implementation.
- Con: the implementation interface must be designed up front and be general
  enough for every abstraction.

Bridge vs [Adapter](../adapter/README.md): an adapter makes an *existing*
class fit an interface after the fact; a bridge is designed in from the start
so both sides can evolve.

## API

| Member | Meaning |
|---|---|
| `Device` | `name`, `is_enabled()`, `enable()`, `disable()`, `volume`, `set_volume(v)` (clamped), `channel`, `set_channel(c)` (`ValueError` outside 1..count), `channel_count()`, `status()` |
| `Tv()` | volume 30, 99 channels |
| `Radio()` | volume 20, 5 channels |
| `BasicRemote(device)` | `device`, `toggle_power()`, `volume_up()`, `volume_down()`, `channel_up()`, `channel_down()` |
| `AdvancedRemote(device)` | adds `mute()` and `tune(channel)` |
| `VOLUME_STEP` | 10 |

`status()` reads like `Tv: on, volume 30, channel 1`.

## Usage

```python
from structural.bridge import AdvancedRemote, Radio

remote = AdvancedRemote(Radio())
remote.toggle_power()
remote.channel_down()          # wraps from 1 to 5
remote.mute()
assert remote.device.status() == "Radio: on, volume 0, channel 5"
```

## Common mistakes

- Letting the remote check `isinstance(device, Tv)`: the bridge is gone and
  every new device touches every remote.
- Clamping in the remote instead of the device: a second remote forgets it.
- Wrapping channels with `(channel - 2) % count + 1` and porting it to a
  language whose `%` keeps the sign: channel down from 1 gives 0.

## How to run

The `main()` at the end of [remote.py](remote.py) is a runnable demo (both
remotes drive both devices; clamping, wrapping and an invalid channel); run it
from the language folder:

```bash
cd designpatterns/python
python3 -m structural.bridge.remote
```
