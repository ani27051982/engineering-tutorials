/**
 * Bridge pattern: split an abstraction from its implementation so both can
 * vary independently.
 *
 * Remotes are the **abstraction** (`BasicRemote`, `AdvancedRemote`); devices
 * are the **implementation** (`Tv`, `Radio`). A remote holds *some* `Device`
 * (that reference is the bridge) and builds its buttons from the device's
 * primitive operations only, so every remote works with every device:
 * remotes + devices classes instead of remotes x devices.
 *
 * Behaviour matches `fixtures/regression/bridge.json`.
 *
 * @module structural/bridge/remote
 *
 * @author Animesh Kumar Dubey
 */

/** How much one press of volume up/down changes the volume. */
export const VOLUME_STEP = 10;

/**
 * The implementation side, with the state every device shares. Subclasses
 * only choose a name, a start volume and a channel count.
 * Invariants: 0 <= volume <= 100 and 1 <= channel <= channelCount.
 */
export class Device {
  #name;
  #channelCount;
  #enabled = false;
  #volume;
  #channel = 1;

  /**
   * @param {string} name display name, e.g. "Tv"
   * @param {number} startVolume volume of a new device
   * @param {number} channelCount channels are numbered 1..channelCount
   */
  constructor(name, startVolume, channelCount) {
    this.#name = name;
    this.#channelCount = channelCount;
    this.#volume = startVolume;
  }

  /** @returns {string} display name */
  get name() {
    return this.#name;
  }

  /** @returns {boolean} whether the device is switched on */
  isEnabled() {
    return this.#enabled;
  }

  /** Switches on (no-op when already on). */
  enable() {
    this.#enabled = true;
  }

  /** Switches off (no-op when already off); volume and channel are kept. */
  disable() {
    this.#enabled = false;
  }

  /** @returns {number} 0..100 */
  get volume() {
    return this.#volume;
  }

  /**
   * Sets the volume, clamped to 0..100. The device clamps because its
   * physical range is its own business; remotes may ask for anything.
   * @param {number} volume
   */
  setVolume(volume) {
    this.#volume = Math.max(0, Math.min(100, volume));
  }

  /** @returns {number} 1..channelCount() */
  get channel() {
    return this.#channel;
  }

  /** @returns {number} how many channels exist */
  channelCount() {
    return this.#channelCount;
  }

  /**
   * @param {number} channel 1..channelCount()
   * @throws {RangeError} if the device has no such channel (nothing changes)
   */
  setChannel(channel) {
    if (!Number.isInteger(channel) || channel < 1 || channel > this.#channelCount) {
      throw new RangeError(`${this.#name} has no channel ${channel} (1..${this.#channelCount})`);
    }
    this.#channel = channel;
  }

  /** @returns {string} e.g. "Tv: on, volume 30, channel 1" */
  status() {
    return `${this.#name}: ${this.#enabled ? 'on' : 'off'}, volume ${this.#volume}, channel ${this.#channel}`;
  }
}

/** Concrete implementation: a TV with 99 channels, starting at volume 30. */
export class Tv extends Device {
  constructor() {
    super('Tv', 30, 99);
  }
}

/** Concrete implementation: a radio with 5 presets, starting at volume 20. */
export class Radio extends Device {
  constructor() {
    super('Radio', 20, 5);
  }
}

/**
 * The abstraction: buttons built only from `Device` operations. While the
 * device is off every button except power is ignored, as on a real remote;
 * that rule lives here so every device gets it for free.
 */
export class BasicRemote {
  #device;

  /** @param {Device} device any device */
  constructor(device) {
    if (!(device instanceof Device)) {
      throw new TypeError('a remote needs a Device');
    }
    this.#device = device;
  }

  /** @returns {Device} the device this remote controls */
  get device() {
    return this.#device;
  }

  /** Switches the device on if it is off, off if it is on. */
  togglePower() {
    if (this.#device.isEnabled()) this.#device.disable();
    else this.#device.enable();
  }

  /** Raises the volume by {@link VOLUME_STEP}; the device clamps at 100. */
  volumeUp() {
    if (this.#device.isEnabled()) this.#device.setVolume(this.#device.volume + VOLUME_STEP);
  }

  /** Lowers the volume by {@link VOLUME_STEP}; the device clamps at 0. */
  volumeDown() {
    if (this.#device.isEnabled()) this.#device.setVolume(this.#device.volume - VOLUME_STEP);
  }

  /** Next channel; after the last one comes channel 1. */
  channelUp() {
    const d = this.#device;
    if (d.isEnabled()) d.setChannel(d.channel === d.channelCount() ? 1 : d.channel + 1);
  }

  /** Previous channel; before channel 1 comes the last one. */
  channelDown() {
    const d = this.#device;
    // Explicit wrap: (channel - 2) % count is negative for channel 1 in JavaScript.
    if (d.isEnabled()) d.setChannel(d.channel === 1 ? d.channelCount() : d.channel - 1);
  }
}

/** A refined abstraction: adds mute and direct tuning, still for any device. */
export class AdvancedRemote extends BasicRemote {
  /** Sets the volume to 0 (ignored while the device is off). */
  mute() {
    if (this.device.isEnabled()) this.device.setVolume(0);
  }

  /**
   * Jumps straight to a channel (ignored, and not validated, while off).
   * @param {number} channel
   * @throws {RangeError} if the device has no such channel
   */
  tune(channel) {
    if (this.device.isEnabled()) this.device.setChannel(channel);
  }
}

/**
 * Runnable demo: the two remote abstractions (`BasicRemote`,
 * `AdvancedRemote`) drive the two device implementations (`Tv`, `Radio`)
 * through the same `Device` bridge. Shows power, volume clamping, channel
 * wrap-around, that buttons do nothing while the device is off, and the
 * errors for a bad channel and a remote without a device.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node structural/bridge/remote.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Bridge: remotes x devices ==');
  const tv = new Tv();
  const basic = new BasicRemote(tv);
  basic.volumeUp();
  // Every remote button is a no-op while the device is off.
  console.log(`basic.volumeUp() while off -> ${tv.status()}`);
  basic.togglePower();
  basic.volumeUp();
  basic.channelDown();
  // channelDown from 1 wraps to the last channel instead of going to 0.
  console.log(`togglePower, volumeUp, channelDown -> ${tv.status()}`);

  const radio = new Radio();
  const advanced = new AdvancedRemote(radio);
  advanced.togglePower();
  advanced.tune(5);
  advanced.channelUp();
  console.log(`advanced on Radio: tune(5), channelUp -> ${radio.status()}`);
  for (let i = 0; i < 10; i += 1) advanced.volumeUp();
  console.log(`volumeUp x10 (clamped at 100) -> ${radio.status()}`);
  advanced.mute();
  console.log(`mute() -> ${radio.status()}`);
  // Any remote works with any device: that is the point of the bridge.
  const advancedTv = new AdvancedRemote(tv);
  advancedTv.tune(42);
  console.log(`advanced on Tv: tune(42) -> ${tv.status()}`);
  try {
    advanced.tune(6);
  } catch (err) {
    console.log(`Radio tune(6) -> error: ${err.name}: ${err.message}`);
  }
  try {
    new BasicRemote({});
  } catch (err) {
    console.log(`new BasicRemote({}) -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
