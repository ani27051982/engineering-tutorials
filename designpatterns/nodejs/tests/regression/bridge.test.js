// Regression: fixtures/regression/bridge.json, plus named bugs.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { AdvancedRemote, BasicRemote, Radio, Tv, VOLUME_STEP } from '../../structural/bridge/remote.js';

const fixture = loadFixture('bridge');
const DEVICES = { tv: Tv, radio: Radio };
const METHODS = {
  power: 'togglePower',
  volume_up: 'volumeUp',
  volume_down: 'volumeDown',
  channel_up: 'channelUp',
  channel_down: 'channelDown',
  mute: 'mute',
  tune: 'tune',
};

test('bridge: device defaults match the fixture', () => {
  assert.equal(VOLUME_STEP, fixture.volume_step);
  for (const [key, spec] of Object.entries(fixture.devices)) {
    const device = new DEVICES[key]();
    assert.deepEqual([device.name, device.volume, device.channelCount()], [spec.name, spec.volume, spec.channels]);
  }
});

for (const c of fixture.cases) {
  test(`bridge: ${c.name}`, () => {
    const device = new DEVICES[c.device]();
    const remote = c.remote === 'advanced' ? new AdvancedRemote(device) : new BasicRemote(device);
    const got = c.ops.map(([button, ...args]) => {
      const press = remote[METHODS[button]];
      if (typeof press !== 'function') return ERROR; // the basic remote has no such button
      try {
        press.apply(remote, args);
      } catch (err) {
        if (err instanceof RangeError) return ERROR;
        throw err;
      }
      return remote.device.status();
    });
    assert.deepEqual(got, c.expected);
  });
}

test('bug: channel down from channel 1 used (channel - 2) % count + 1 and reached channel 0', () => {
  const radio = new Radio();
  const remote = new BasicRemote(radio);
  remote.togglePower();
  remote.channelDown();
  assert.equal(radio.channel, radio.channelCount());
});

test('bug: a remote that added the step itself pushed the volume to 105', () => {
  const tv = new Tv();
  tv.setVolume(95);
  const remote = new BasicRemote(tv);
  remote.togglePower();
  remote.volumeUp();
  assert.equal(tv.volume, 100);
});
