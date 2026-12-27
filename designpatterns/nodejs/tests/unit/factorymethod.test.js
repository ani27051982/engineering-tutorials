// Unit tests: creational/factorymethod
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
  NotificationFactory,
  EmailNotifier,
  SmsNotifier,
  PushNotifier,
  Notifier,
  UnknownChannelError,
} from '../../creational/factorymethod/notification-factory.js';

test('creates the right class per channel', () => {
  const factory = new NotificationFactory();
  assert.ok(factory.create('email') instanceof EmailNotifier);
  assert.ok(factory.create('sms') instanceof SmsNotifier);
  assert.ok(factory.create('push') instanceof PushNotifier);
});

test('channel names are case-insensitive', () => {
  assert.ok(new NotificationFactory().create('EMAIL') instanceof EmailNotifier);
});

test('each notifier formats its own message', () => {
  const f = new NotificationFactory();
  assert.equal(f.create('email').send('a@example.com', 'Hi'), '[EMAIL] to=a@example.com body=Hi');
  assert.equal(f.create('sms').send('+15550100', 'Hi'), '[SMS] to=+15550100 body=Hi');
  assert.equal(f.create('push').send('device-1', 'Hi'), '[PUSH] to=device-1 body=Hi');
});

test('sms truncates to 160 characters', () => {
  const line = new NotificationFactory().create('sms').send('+1', 'x'.repeat(200));
  assert.equal(line, `[SMS] to=+1 body=${'x'.repeat(160)}`);
});

test('unknown channel is an error', () => {
  assert.throws(() => new NotificationFactory().create('fax'), UnknownChannelError);
});

test('empty recipient is an error', () => {
  assert.throws(() => new NotificationFactory().create('email').send('  ', 'Hi'), TypeError);
});

test('new channels can be registered without editing the factory', () => {
  class SlackNotifier extends Notifier {
    get channel() {
      return 'slack';
    }
    format(to, message) {
      return `[SLACK] #${to} ${message}`;
    }
  }
  const factory = new NotificationFactory();
  factory.register('slack', () => new SlackNotifier());
  assert.equal(factory.create('slack').send('general', 'deploy done'), '[SLACK] #general deploy done');
  assert.deepEqual(factory.channels(), ['email', 'push', 'slack', 'sms']);
  assert.throws(() => factory.register('x', 'not a function'), TypeError);
});

test('a long SMS is not cut inside an emoji', () => {
  // An emoji is two UTF-16 units; half of one is not a character.
  const sent = new NotificationFactory().create('sms').send('+1', `${'x'.repeat(159)}\u{1F600}more`);
  assert.equal(sent, `[SMS] to=+1 body=${'x'.repeat(159)}`);
});
