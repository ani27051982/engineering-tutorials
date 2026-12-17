# Bridge

Package `structural.bridge` · tests: `tests/unit/structural/bridge/`, plus the integration and regression suites.

## How to run

`BasicRemote.java` has a `main` that runs this lesson on a small example and prints one line per step: the remote hierarchy (basic, advanced) and the device hierarchy (TV, radio) vary independently, so every remote drives every device. Shows power, volume clamping, channel wrap-around, the advanced remote's mute and tune, and an out-of-range channel.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=structural.bridge.BasicRemote
# or without make:
mvn -q compile && java -cp target/classes structural.bridge.BasicRemote
```

## Concept
Splits an abstraction from its implementation so the two vary independently. Remotes (`BasicRemote`, `AdvancedRemote`) are the abstraction; devices (`Tv`, `Radio`) are the implementation. A remote only uses the `Device` interface, so every remote drives every device. Behaviour matches `fixtures/regression/bridge.json`.

## How it works
- `Device` offers primitive operations: `enable()`, `disable()`, `setVolume(v)`, `setChannel(c)` and getters. `AbstractDevice` implements them once; `Tv` (volume 30, 99 channels) and `Radio` (volume 20, 5 presets) only pick their numbers.
- `BasicRemote` holds a `Device` (that field is the bridge) and builds buttons from the primitives: `togglePower()`, `volumeUp()`, `channelDown()`, ...
- `AdvancedRemote` refines the abstraction with `mute()` and `tune(channel)`, still for any device.
- Each rule sits on its side: the device clamps volume to 0..100 and rejects channels it does not have; the remote ignores every button but power while the device is off and wraps channels (after the last comes 1).

Without the bridge: `BasicTvRemote`, `BasicRadioRemote`, `AdvancedTvRemote`, ... (remotes x devices classes). With it: remotes + devices.

## When to use it
- Two dimensions vary independently: shapes x renderers, messages x channels, remotes x devices.
- The implementation should be chosen or swapped at run time, or hidden behind a platform interface.

## Trade-offs
| Pro | Con |
|---|---|
| No class explosion; each side grows alone | One more indirection |
| The abstraction is testable with a fake device | The implementation interface must suit every abstraction |
| Implementation can be swapped at run time | Overkill with a single implementation |

Bridge is designed in up front so both sides can evolve; an [Adapter](../adapter/README.md) retrofits an existing class onto an interface.

## API
| Member | Meaning |
|---|---|
| `Device` | `name()`, `isEnabled()`, `enable()`, `disable()`, `volume()`, `setVolume(v)` (clamped), `channel()`, `setChannel(c)` (`IllegalArgumentException` outside 1..count), `channelCount()`, `status()` |
| `AbstractDevice(name, startVolume, channelCount)` | shared state and rules |
| `Tv`, `Radio` | concrete devices, `START_VOLUME` and `CHANNELS` constants |
| `BasicRemote(device)` | `device()`, `togglePower()`, `volumeUp()`, `volumeDown()`, `channelUp()`, `channelDown()`, `VOLUME_STEP = 10` |
| `AdvancedRemote(device)` | adds `mute()`, `tune(channel)` |

`status()` reads `Tv: on, volume 30, channel 1`.

## Usage
```java
AdvancedRemote remote = new AdvancedRemote(new Radio());
remote.togglePower();
remote.channelDown(); // wraps from 1 to 5
remote.mute();
remote.device().status(); // "Radio: on, volume 0, channel 5"
```

## Common mistakes
- `if (device instanceof Tv)` inside a remote: the bridge is gone and every new device touches every remote.
- Clamping in the remote instead of the device: the next remote forgets it.
- `(channel - 2) % count + 1` for channel down: Java's `%` keeps the sign, so channel 1 becomes 0.
