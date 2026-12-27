/**
 * Unit tests: what buildDrive and the server's environment set up
 * (src/index.js): the maintenance rounds and the notification option.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { ManualClock } from '../../src/clock.js';
import { buildDrive, msFromEnv } from '../../src/index.js';
import { ROOT } from '../../src/namespace.js';

const HOUR = 3_600_000;
const recorder = () => {
  const lines = [];
  return { lines, info: (msg, f) => lines.push([msg, f]), warn() {}, error: (msg, f) => lines.push([msg, f]) };
};

describe('maintenance rounds', () => {
  it('applies the given retention, at most once per sweepEveryMs', () => {
    const clock = new ManualClock(0);
    const logger = recorder();
    const { drive, maintain } = buildDrive({ clock, logger, retention: { trashMs: HOUR }, sweepEveryMs: 2 * HOUR });
    const ns = drive.ensureUser('ana');
    drive.trash('ana', ns, drive.mkdir('ana', ns, ROOT, 'old').id);
    maintain(); // the first round looks at once, and there is nothing to do yet
    clock.advance(HOUR);
    maintain();
    assert.equal(logger.lines.length, 0, 'old enough, but the next pass is due in an hour');
    clock.advance(HOUR);
    maintain();
    assert.deepEqual(logger.lines, [['retention applied', { versionsDropped: 0, trashPurged: 1, bytesFreed: 0 }]]);
  });

  it('one failing job is logged and the others still run', () => {
    const clock = new ManualClock(0);
    const logger = recorder();
    const { drive, files, maintain } = buildDrive({ clock, logger });
    files.putBlock('ana', Buffer.from('never committed'));
    clock.advance(2 * HOUR);
    drive.sweep = () => { throw new Error('metadata store unavailable'); };
    assert.doesNotThrow(maintain);
    assert.equal(logger.lines[0][0], 'maintenance failed');
    assert.equal(logger.lines[0][1].job, 'retention');
    assert.match(logger.lines[0][1].error, /metadata store unavailable/);
    assert.deepEqual(logger.lines[1], ['core garbage collected', { blocksCollected: 1 }]);
  });

  it('without a logger the failure goes to the console', (t) => {
    const seen = t.mock.method(console, 'error', () => {});
    const { files, maintain, stop } = buildDrive({ clock: new ManualClock(0) });
    files.collectGarbage = () => { throw new Error('boom'); };
    maintain();
    assert.equal(seen.mock.callCount(), 1);
    stop();
  });
});

describe('notification grouping', () => {
  it('is off unless asked for', () => {
    assert.equal(buildDrive().drive.notifier.coalesceMs, 0);
    assert.equal(buildDrive({ notifyCoalesceMs: 1000 }).drive.notifier.coalesceMs, 1000);
  });

  it('reads the environment strictly', () => {
    assert.equal(msFromEnv('X', 7, {}), 7);
    assert.equal(msFromEnv('X', 7, { X: '' }), 7);
    assert.equal(msFromEnv('X', 7, { X: '1000' }), 1000);
    for (const X of ['1s', '-5', '1.5', ' 10']) assert.throws(() => msFromEnv('X', 7, { X }), /whole number of milliseconds/);
  });
});
