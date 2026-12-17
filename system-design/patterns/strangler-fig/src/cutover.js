/**
 * Cutover: the moment a route group's writes move from the monolith to
 * the new service. Two ways to do it:
 *
 *   read-only window   make the legacy tables read-only, wait until CDC
 *                      has applied everything, verify, flip the rules.
 *                      Simple and obviously correct; every write in the
 *                      window fails with 503 (clients retry later).
 *   zero-downtime      hold the group's writes at the facade (reads keep
 *                      flowing), wait for the legacy writes already in
 *                      flight, note the legacy head LSN, wait until CDC
 *                      has applied it, flip the rules, release the held
 *                      writes to the new service. No write fails; each
 *                      held write waits up to (drain + CDC lag).
 *
 * Both then start reverse sync (new to legacy through the ACL), so the
 * monolith stays a complete copy and a rollback after the cutover loses
 * no order created on the new side.
 * @module cutover
 *
 * @author Animesh Kumar Dubey
 */

import { mappings } from './acl.js';
import { Replicator } from './migration.js';

/** Which tables a route group owns on each side. */
export const GROUP_TABLES = Object.freeze({
  orders: Object.freeze({ legacy: 'ORD_HDR', new: 'orders' }),
  customers: Object.freeze({ legacy: 'CUST_MST', new: 'customers' }),
});

/** Polls `cond` every `pollMs` on `timers` until it holds (or throws after timeoutMs). */
export async function waitFor(cond, timers, { pollMs = 5, timeoutMs = 60_000, what = 'condition' } = {}) {
  const t0 = timers.now();
  while (!cond()) {
    if (timers.now() - t0 > timeoutMs) throw new Error(`timed out waiting for ${what}`);
    await timers.sleep(pollMs);
  }
}

/**
 * The reverse replicator for a group (new store to legacy).
 * @returns {Replicator}
 */
export function reverseSync({ group, newStore, legacy, timers, pollMs = 50, map = mappings() }) {
  return new Replicator({ name: `sync-${group}`, source: newStore, target: legacy, map, timers, pollMs, tables: [GROUP_TABLES[group].new] }).startAt(newStore.headLsn);
}

/**
 * Moves a group's writes to the new service.
 * @param {object} o
 * @param {'read-only'|'zero-downtime'} o.strategy
 * @param {'orders'|'customers'} o.group
 * @param {import('./facade.js').Facade} o.facade
 * @param {import('./rules.js').RuleStore} o.rules
 * @param {import('./store.js').ChangeLogStore} o.legacy
 * @param {import('./store.js').ChangeLogStore} o.newStore
 * @param {Replicator} o.cdc the forward replicator (running)
 * @param {object} o.timers
 * @param {() => {keys: string[]}} [o.verify] checksum check run inside the read-only window
 * @param {number} [o.verifyMs=0] modelled duration of that check
 * @param {boolean} [o.withReverseSync=true]
 * @returns {Promise<object>} what happened, with timings
 */
export async function cutover({ strategy, group, facade, rules, legacy, newStore, cdc, timers, verify = null, verifyMs = 0, withReverseSync = true }) {
  const table = GROUP_TABLES[group].legacy;
  const t0 = timers.now();
  const rejectedBefore = legacy.rejectedWrites;
  const report = { strategy, group, startedAtMs: t0 };
  // Created before the flip, so no write made on the new side is missed.
  const startReverse = () => {
    report.reverse = withReverseSync ? reverseSync({ group, newStore, legacy, timers }).start() : null;
  };
  if (strategy === 'read-only') {
    // From here the store refuses every application write to the table, so
    // the head LSN can only grow by other tables' writes: no need to wait
    // for writes in flight (they will fail with 503).
    legacy.readOnlyTables.add(table);
    try {
      const barrier = legacy.headLsn;
      report.lsnAtFreeze = barrier;
      await waitFor(() => cdc.position >= barrier, timers, { what: 'CDC to catch up' });
      if (verify) {
        if (verifyMs > 0) await timers.sleep(verifyMs);
        const v = verify();
        report.verifiedKeysDiffering = v.keys.length;
        if (v.keys.length > 0) {
          report.aborted = true;
          return report;
        }
      }
      startReverse();
      rules.update(group, { mode: 'new', percent: 100 }, `cutover ${strategy}`);
    } finally {
      legacy.readOnlyTables.delete(table);
    }
  } else if (strategy === 'zero-downtime') {
    const release = facade.holdWrites(group);
    try {
      await waitFor(() => facade.writesInFlight[group].legacy === 0, timers, { what: 'legacy writes in flight' });
      report.lsnAtFreeze = legacy.headLsn;
      const barrier = legacy.headLsn;
      await waitFor(() => cdc.position >= barrier, timers, { what: 'CDC to reach the barrier' });
      startReverse();
      rules.update(group, { mode: 'new', percent: 100 }, `cutover ${strategy}`);
    } finally {
      release();
    }
  } else throw new RangeError(`unknown strategy ${strategy}`);
  report.windowMs = timers.now() - t0;
  report.writesRejected = legacy.rejectedWrites - rejectedBefore;
  report.ruleVersion = rules.current.version;
  return report;
}
