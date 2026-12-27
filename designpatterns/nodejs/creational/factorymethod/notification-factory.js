/**
 * Factory Method pattern: create the right notifier from a channel name.
 *
 * Callers say *what* they want ("email") and the factory decides *which
 * class* to build. Adding a new channel means registering one more creator,
 * not editing every `if (channel === ...)` in the code base.
 *
 * @module creational/factorymethod/notification-factory
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown when no notifier is registered for a channel name. */
export class UnknownChannelError extends Error {
  /** @param {string} channel the unknown channel name */
  constructor(channel) {
    super(`unknown notification channel: ${channel}`);
    this.name = 'UnknownChannelError';
    this.channel = channel;
  }
}

/**
 * Common interface of every product the factory creates.
 * Subclasses override {@link Notifier#format}; `send` validates arguments once
 * for all of them (a template method inside the factory method example).
 * @abstract
 */
export class Notifier {
  /** @returns {string} channel name such as "email" */
  get channel() {
    throw new Error('subclasses must implement channel');
  }

  /**
   * Formats a message for this channel. Real notifiers would talk to an SMTP
   * server or an SMS gateway; returning the string keeps the lesson testable.
   * @param {string} to recipient address, phone number or device token
   * @param {string} message body text
   * @returns {string} the formatted delivery line
   * @throws {TypeError} when the recipient is empty
   */
  send(to, message) {
    if (typeof to !== 'string' || to.trim() === '') {
      throw new TypeError(`${this.channel}: recipient must be a non-empty string`);
    }
    return this.format(to, String(message));
  }

  /**
   * Channel-specific formatting.
   * @protected
   * @param {string} to recipient
   * @param {string} message body
   * @returns {string}
   */
  format(to, message) {
    throw new Error(`format not implemented for ${to}: ${message}`);
  }
}

/** Sends e-mail. */
export class EmailNotifier extends Notifier {
  /** @returns {string} */
  get channel() {
    return 'email';
  }

  /** @inheritdoc */
  format(to, message) {
    return `[EMAIL] to=${to} body=${message}`;
  }
}

/** Sends SMS text messages, which are limited to 160 characters. */
export class SmsNotifier extends Notifier {
  /** @returns {string} */
  get channel() {
    return 'sms';
  }

  /** @inheritdoc */
  format(to, message) {
    // One SMS holds 160 characters (real gateways split a longer text into
    // several); cutting here shows that each product may apply its own rules
    // behind the shared interface. An emoji is two UTF-16 units: when only its
    // first half fits, drop that half too.
    const text = message.slice(0, 160).replace(/[\uD800-\uDBFF]$/, '');
    return `[SMS] to=${to} body=${text}`;
  }
}

/** Sends mobile push notifications. */
export class PushNotifier extends Notifier {
  /** @returns {string} */
  get channel() {
    return 'push';
  }

  /** @inheritdoc */
  format(to, message) {
    return `[PUSH] to=${to} body=${message}`;
  }
}

/**
 * Creates notifiers by channel name. Comes pre-registered with
 * `email`, `sms` and `push`; more can be added with {@link NotificationFactory#register}.
 */
export class NotificationFactory {
  /** @type {Map<string, () => Notifier>} */
  #creators = new Map([
    ['email', () => new EmailNotifier()],
    ['sms', () => new SmsNotifier()],
    ['push', () => new PushNotifier()],
  ]);

  /**
   * Registers (or replaces) the creator for a channel.
   * @param {string} channel channel name, matched case-insensitively
   * @param {() => Notifier} creator function returning a new notifier
   */
  register(channel, creator) {
    if (typeof creator !== 'function') {
      throw new TypeError('creator must be a function');
    }
    this.#creators.set(channel.toLowerCase(), creator);
  }

  /**
   * The factory method: builds a notifier for the channel.
   * @param {string} channel e.g. "email", "SMS", "push"
   * @returns {Notifier}
   * @throws {UnknownChannelError} when nothing is registered for the channel
   */
  create(channel) {
    const creator = this.#creators.get(String(channel).toLowerCase());
    if (!creator) {
      throw new UnknownChannelError(channel);
    }
    return creator();
  }

  /** @returns {string[]} registered channel names, sorted */
  channels() {
    return [...this.#creators.keys()].sort();
  }
}

/**
 * Runnable demo: asks the factory for each built-in channel by name, sends
 * one message through each product, registers a new channel at run time and
 * shows the errors for an unknown channel and an empty recipient.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node creational/factorymethod/notification-factory.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Factory Method: NotificationFactory ==');
  const factory = new NotificationFactory();
  console.log(`channels() -> [${factory.channels().join(', ')}]`);
  // The caller names a channel; the factory picks the concrete class.
  for (const channel of ['email', 'SMS', 'push']) {
    const notifier = factory.create(channel);
    console.log(
      `create('${channel}') -> ${notifier.constructor.name}: ${notifier.send('ada', 'Your order shipped')}`,
    );
  }
  const longText = 'x'.repeat(200);
  console.log(`sms body of 200 chars is cut to -> ${factory.create('sms').send('+100', longText).length - '[SMS] to=+100 body='.length} chars`);
  // A new channel is one registration, no edits to existing code.
  class SlackNotifier extends Notifier {
    get channel() {
      return 'slack';
    }
    format(to, message) {
      return `[SLACK] #${to}: ${message}`;
    }
  }
  factory.register('slack', () => new SlackNotifier());
  console.log(`register('slack'); create('slack').send('ops', 'deploy done') -> ${factory.create('slack').send('ops', 'deploy done')}`);
  try {
    factory.create('fax');
  } catch (err) {
    console.log(`create('fax') -> error: ${err.name}: ${err.message}`);
  }
  try {
    factory.create('email').send('  ', 'hi');
  } catch (err) {
    console.log(`email.send('  ', 'hi') -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
