// Unit tests: structural/bridge
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { AdvancedRemote, BasicRemote, Radio, Tv, VOLUME_STEP } from '../../structural/bridge/remote.js';

test('devices start off with their defaults', () => {
  assert.equal(new Tv().status(), 'Tv: off, volume 30, channel 1');
  assert.equal(new Radio().status(), 'Radio: off, volume 20, channel 1');
  assert.deepEqual([new Tv().channelCount(), new Radio().channelCount()], [99, 5]);
});

test('the device clamps volume', () => {
  const tv = new Tv();
  tv.setVolume(250);
  assert.equal(tv.volume, 100);
  tv.setVolume(-5);
  assert.equal(tv.volume, 0);
});

test('the device rejects missing channels and keeps its state', () => {
  const radio = new Radio();
  radio.setChannel(3);
  for (const channel of [0, 6, -1, 2.5]) {
    assert.throws(() => radio.setChannel(channel), RangeError);
  }
  assert.equal(radio.channel, 3);
});

test('the same remote class drives both devices', () => {
  for (const device of [new Tv(), new Radio()]) {
    const remote = new BasicRemote(device);
    remote.togglePower();
    remote.volumeUp();
    assert.equal(device.isEnabled(), true);
    assert.equal(device.volume % VOLUME_STEP, 0);
    remote.togglePower();
    assert.equal(device.isEnabled(), false);
  }
});

test('buttons are ignored while the device is off', () => {
  const tv = new Tv();
  const remote = new AdvancedRemote(tv);
  remote.volumeUp();
  remote.channelDown();
  remote.mute();
  remote.tune(500); // not validated while off
  assert.equal(tv.status(), 'Tv: off, volume 30, channel 1');
});

test('channels wrap both ways', () => {
  const radio = new Radio();
  const remote = new BasicRemote(radio);
  remote.togglePower();
  remote.channelDown();
  assert.equal(radio.channel, 5);
  remote.channelUp();
  assert.equal(radio.channel, 1);
});

test('the advanced remote mutes and tunes', () => {
  const tv = new Tv();
  const remote = new AdvancedRemote(tv);
  remote.togglePower();
  remote.mute();
  remote.tune(42);
  assert.equal(tv.status(), 'Tv: on, volume 0, channel 42');
  assert.throws(() => remote.tune(100), RangeError);
  assert.equal(tv.channel, 42);
  assert.equal(remote.device, tv);
});

test('a power cycle keeps volume and channel', () => {
  const radio = new Radio();
  const remote = new BasicRemote(radio);
  remote.togglePower();
  remote.channelUp();
  remote.volumeUp();
  remote.togglePower();
  remote.togglePower();
  assert.equal(radio.status(), 'Radio: on, volume 30, channel 2');
});

test('a remote needs a device', () => {
  assert.throws(() => new BasicRemote({}), TypeError);
});
