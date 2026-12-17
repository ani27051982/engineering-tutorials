# Bridge (Node.js)

**What it is.** Split an abstraction from its implementation so the two can
vary independently. Remotes (`BasicRemote`, `AdvancedRemote`) are the
abstraction; devices (`Tv`, `Radio`) are the implementation. Any remote works
with any device because a remote only uses the `Device` interface.

## How it works

- The *implementation* side, `Device`, offers primitive operations:
  `enable()`, `disable()`, `setVolume(v)`, `setChannel(c)` and getters.
- The *abstraction*, `BasicRemote`, holds a reference to some `Device` (that
  reference is the bridge) and builds user-facing buttons out of those
  primitives: `togglePower()`, `volumeUp()`, `channelDown()`, ...
- A *refined abstraction*, `AdvancedRemote`, adds `mute()` and `tune(c)` and
  still works with every device.
- Rules sit where they belong: the device clamps its volume to 0..100 and
  rejects channels it does not have; the remote ignores every button but power
  while the device is off and wraps channels around (after the last comes 1).

Without the bridge you would write `BasicTvRemote`, `BasicRadioRemote`,
`AdvancedTvRemote`, ...: remotes × devices classes. With it, remotes + devices.

## When to use it

- Two dimensions vary independently (shapes × renderers, notifications ×
  channels, remotes × devices).
- You want to choose or swap the implementation at run time.
- Platform-specific code should hide behind one interface while the high-level
  logic stays shared.

## Trade-offs

- **Pro:** no class explosion; each side grows on its own.
- **Pro:** the abstraction can be tested with a fake device.
- **Con:** one more indirection; overkill with only one implementation.
- **Con:** the implementation interface must be designed up front and be
  general enough for every abstraction.

Bridge vs [Adapter](../adapter/README.md): an adapter makes an *existing*
class fit an interface after the fact; a bridge is designed in from the start.

## API

| Member | Description |
|---|---|
| `Device` | `name`, `isEnabled()`, `enable()`, `disable()`, `volume`, `setVolume(v)` (clamped), `channel`, `setChannel(c)` (`RangeError` outside 1..count), `channelCount()`, `status()` |
| `Tv` | volume 30, 99 channels |
| `Radio` | volume 20, 5 channels |
| `BasicRemote(device)` | `device`, `togglePower()`, `volumeUp()`, `volumeDown()`, `channelUp()`, `channelDown()` |
| `AdvancedRemote(device)` | adds `mute()` and `tune(channel)` |
| `VOLUME_STEP` | 10 |

`status()` reads like `Tv: on, volume 30, channel 1`.

## Usage

```js
import { AdvancedRemote, Radio } from './remote.js';

const remote = new AdvancedRemote(new Radio());
remote.togglePower();
remote.channelDown(); // wraps from 1 to 5
remote.mute();
remote.device.status(); // 'Radio: on, volume 0, channel 5'
```

## Common mistakes

- Letting the remote check `device instanceof Tv`: the bridge is gone and every
  new device touches every remote.
- Clamping in the remote instead of the device: a second remote forgets it.
- Wrapping channels with `(channel - 2) % count + 1`: JavaScript's `%` keeps
  the sign, so channel 1 goes down to 0 instead of `count`.

## How to run

`remote.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node structural/bridge/remote.js
```
