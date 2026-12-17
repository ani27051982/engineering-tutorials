// Integration: Bridge + Observer.
//
// Two remotes (basic for the TV, advanced for the radio) publish the device
// status after every press on one EventBus; the display subscriber never
// knows which remote or device produced it.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { EventBus, RecordingSubscriber } from '../../behavioral/observer/event-bus.js';
import { AdvancedRemote, BasicRemote, Radio, Tv } from '../../structural/bridge/remote.js';

test('presses on any remote reach the display', () => {
  const bus = new EventBus();
  const log = [];
  bus.subscribe(new RecordingSubscriber('display', log), 'device.status');
  const tvRemote = new BasicRemote(new Tv());
  const radioRemote = new AdvancedRemote(new Radio());
  const press = (remote, button, ...args) => {
    remote[button](...args);
    bus.publish('device.status', remote.device.status());
  };

  press(tvRemote, 'togglePower');
  press(radioRemote, 'togglePower');
  press(radioRemote, 'tune', 4);
  press(tvRemote, 'channelDown');
  press(radioRemote, 'mute');

  assert.deepEqual(log, [
    'display:Tv: on, volume 30, channel 1',
    'display:Radio: on, volume 20, channel 1',
    'display:Radio: on, volume 20, channel 4',
    'display:Tv: on, volume 30, channel 99',
    'display:Radio: on, volume 0, channel 4',
  ]);
});
