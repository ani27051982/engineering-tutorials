/**
 * Unit tests for analytics.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ClickAnalytics, referrerHost } from '../../src/analytics.js';
import { ManualClock } from '../../src/clock.js';

const DAY = 86_400_000;
const T = Date.UTC(2026, 2, 1, 23, 59, 0);

describe('ClickAnalytics', () => {
  it('counts totals, UTC days and referrers', () => {
    const clock = new ManualClock(T);
    const a = new ClickAnalytics({ clock });
    a.record('x', { referrer: 'https://news.example.com/item?id=1' });
    a.record('x', { referrer: 'https://news.example.com/item?id=2' });
    clock.advance(2 * 60_000); // crosses midnight UTC
    a.record('x');
    assert.deepEqual(a.summary('x'), {
      total: 3,
      byDay: { '2026-03-01': 2, '2026-03-02': 1 },
      topReferrers: [
        { referrer: 'news.example.com', clicks: 2 },
        { referrer: 'direct', clicks: 1 },
      ],
      firstClickMs: T,
      lastClickMs: T + 120_000,
    });
  });

  it('returns an empty summary for unknown codes', () => {
    assert.deepEqual(new ClickAnalytics().summary('none'), { total: 0, byDay: {}, topReferrers: [], firstClickMs: null, lastClickMs: null });
  });

  it('keeps only the top N referrers, ties broken by name', () => {
    const a = new ClickAnalytics({ clock: new ManualClock(T), maxReferrers: 2 });
    for (const host of ['c.example', 'b.example', 'a.example', 'b.example']) a.record('x', { referrer: `https://${host}/` });
    assert.deepEqual(a.summary('x').topReferrers, [
      { referrer: 'b.example', clicks: 2 },
      { referrer: 'a.example', clicks: 1 },
    ]);
  });

  it('sorts days chronologically', () => {
    const clock = new ManualClock(T + 2 * DAY);
    const a = new ClickAnalytics({ clock });
    a.record('x');
    clock.set(T);
    a.record('x');
    assert.deepEqual(Object.keys(a.summary('x').byDay), ['2026-03-01', '2026-03-03']);
  });
});

describe('referrerHost', () => {
  it('keeps only the host', () => {
    assert.equal(referrerHost('https://a.example:8443/p?q=secret'), 'a.example:8443');
    assert.equal(referrerHost(null), 'direct');
    assert.equal(referrerHost('not a url'), 'direct');
  });
});
