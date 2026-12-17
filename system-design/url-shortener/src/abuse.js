/**
 * Abuse protection: a per-IP token-bucket rate limiter and a blocked
 * domains list.
 *
 * Shorteners are abused in two ways: as a free redirector that hides
 * phishing and malware links (blocked domains, checked on create AND on
 * every redirect so a domain blocked later stops working at once), and as
 * a target for scans and floods (per-IP limits, separate for creating
 * links and for following them).
 * @module abuse
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { LRUCache } from './lru.js';

/**
 * One token bucket per key (an IP address). Buckets live in an LRU, so a
 * flood from millions of spoofed or rotating addresses cannot exhaust
 * memory; an evicted bucket comes back full, which only ever errs towards
 * letting a request through.
 */
export class RateLimiter {
  /**
   * @param {object} options
   * @param {number} options.ratePerSec tokens added per second
   * @param {number} options.burst bucket capacity
   * @param {{now(): number}} [options.clock]
   * @param {number} [options.maxKeys=100000]
   */
  constructor({ ratePerSec, burst, clock = systemClock, maxKeys = 100_000 }) {
    Object.assign(this, { ratePerSec, burst, clock });
    this.buckets = new LRUCache(maxKeys);
    this.allowed = 0;
    this.rejected = 0;
  }

  /**
   * Takes one token for `key`.
   * @param {string} key
   * @returns {{allowed: boolean, retryAfterSec: number}}
   */
  take(key) {
    const now = this.clock.now();
    const b = this.buckets.get(key) ?? { tokens: this.burst, last: now };
    b.tokens = Math.min(this.burst, b.tokens + ((now - b.last) / 1000) * this.ratePerSec);
    b.last = now;
    let result;
    if (b.tokens >= 1) {
      b.tokens -= 1;
      this.allowed++;
      result = { allowed: true, retryAfterSec: 0 };
    } else {
      this.rejected++;
      result = { allowed: false, retryAfterSec: Math.max(1, Math.ceil((1 - b.tokens) / this.ratePerSec)) };
    }
    this.buckets.set(key, b);
    return result;
  }
}

/**
 * Domains that may not be shortened. A rule matches the domain itself and
 * every subdomain ("evil.example" blocks "login.evil.example" but not
 * "notevil.example").
 */
export class DomainBlocklist {
  /** @param {Iterable<string>} [domains] */
  constructor(domains = []) {
    this.domains = new Set();
    for (const d of domains) this.add(d);
  }

  /** @param {string} domain */
  add(domain) {
    this.domains.add(domain.toLowerCase().replace(/^\.+|\.+$/g, ''));
  }

  /** @param {string} domain */
  remove(domain) {
    this.domains.delete(domain.toLowerCase());
  }

  /**
   * @param {string} url an absolute URL
   * @returns {string|null} the matching rule, or null if allowed
   */
  match(url) {
    let host;
    try {
      // A trailing dot ("evil.example.") is the same host and must not slip through.
      host = new URL(url).hostname.toLowerCase().replace(/\.+$/, '');
    } catch {
      return null;
    }
    const labels = host.split('.');
    for (let i = 0; i < labels.length; i++) {
      const candidate = labels.slice(i).join('.');
      if (this.domains.has(candidate)) return candidate;
    }
    return null;
  }
}
