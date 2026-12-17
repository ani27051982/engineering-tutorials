/**
 * Unit tests for abuse protection: per-IP rate limits and blocked domains.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { DomainBlocklist, RateLimiter } from '../../src/abuse.js';
import { ManualClock } from '../../src/clock.js';

describe('RateLimiter', () => {
  it('allows a burst, then the refill rate, per key', () => {
    const clock = new ManualClock(0);
    const rl = new RateLimiter({ ratePerSec: 2, burst: 3, clock });
    assert.deepEqual([1, 2, 3, 4].map(() => rl.take('1.2.3.4').allowed), [true, true, true, false]);
    assert.equal(rl.take('5.6.7.8').allowed, true, 'other IPs have their own bucket');
    clock.advance(500); // one token back
    assert.equal(rl.take('1.2.3.4').allowed, true);
    assert.equal(rl.take('1.2.3.4').allowed, false);
  });

  it('tells the client when to retry', () => {
    const clock = new ManualClock(0);
    const rl = new RateLimiter({ ratePerSec: 0.1, burst: 1, clock });
    rl.take('ip');
    assert.deepEqual(rl.take('ip'), { allowed: false, retryAfterSec: 10 });
  });

  it('keeps memory bounded under a flood from many addresses', () => {
    const rl = new RateLimiter({ ratePerSec: 1, burst: 1, clock: new ManualClock(0), maxKeys: 100 });
    for (let i = 0; i < 10_000; i++) rl.take(`10.0.${i >> 8}.${i & 255}`);
    assert.equal(rl.buckets.size, 100);
  });
});

describe('DomainBlocklist', () => {
  const list = new DomainBlocklist(['evil.example', 'Phish.Example']);

  it('blocks the domain and its subdomains, not look-alikes', () => {
    assert.equal(list.match('https://evil.example/login'), 'evil.example');
    assert.equal(list.match('https://login.evil.example/x'), 'evil.example');
    assert.equal(list.match('https://PHISH.example'), 'phish.example');
    assert.equal(list.match('https://notevil.example/'), null);
    assert.equal(list.match('https://evil.example.com/'), null);
  });

  it('is not fooled by a trailing dot, a port or credentials in the URL', () => {
    assert.equal(list.match('https://evil.example./x'), 'evil.example');
    assert.equal(list.match('https://evil.example:8443/x'), 'evil.example');
    assert.equal(list.match('https://good.example@evil.example/x'), 'evil.example');
  });

  it('can be changed at runtime', () => {
    const l = new DomainBlocklist();
    assert.equal(l.match('https://new.example'), null);
    l.add('new.example');
    assert.equal(l.match('https://new.example'), 'new.example');
    l.remove('new.example');
    assert.equal(l.match('https://new.example'), null);
  });
});
