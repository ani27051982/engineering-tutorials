/**
 * Cutover: the moment a route group's writes move from the monolith to
 * the new service. Two ways to do it:
 *
 *   read-only window   make the legacy tables read-only, wait until CDC
 *                      has applied everything, verify, flip the rules.
 *                      Simple; every write in the window fails with 503
 *                      (clients retry later).
 *   zero-downtime      hold the group's writes at the facade (reads keep
 *                      flowing), wait for the legacy writes already in
 *                      flight, note the legacy head LSN, wait until CDC
 *                      has applied it, flip the rules, release the held
 *                      writes to the new service. No write fails; each
 *                      held write waits up to (drain + CDC lag).
 *
 * Both then start reverse sync (new to legacy through the ACL), so the
 * monolith stays a complete copy and a rollback after the cutover loses
 * no order created on the new side (once reverse sync has caught up).
 *
 * Both also leave the legacy table closed to application writes until the
 * rules give writes back to legacy. A write that was sent to the monolith
 * before the flip can arrive after it (a slow call, or one the facade has
 * already given up on); if it still succeeded there, CDC would copy it over
 * a newer write that the new service has confirmed. It gets 503 instead.
 *
 * The write gate and the count of writes in flight belong to one facade
 * instance. A fleet must hold the group on every instance and see 0 in
 * flight on all of them before the barrier is read.
 * @module cutover
 *
 * @author Animesh Kumar Dubey
 */

import { mappings } from './acl.js';
import { Replicator } from './migration.js';
import { ROUTES } from './routes.js';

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

/** True when some write of the group is routed to the monolith. */
const legacyTakesWrites = (rules, group) => rules.killSwitch || ROUTES.some((r) => r.group === group && r.write && rules.routes[r.name].mode !== 'new');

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
  let flipped = false;
  const flip = () => {
    rules.update(group, { mode: 'new', percent: 100 }, `cutover ${strategy}`);
    flipped = true;
    report.windowMs = timers.now() - t0;
    // The table stays closed until a rollback or the kill switch reopens it.
    const reopen = (now) => {
      if (!legacyTakesWrites(now, group)) return;
      legacy.readOnlyTables.delete(table);
      stop();
    };
    const stop = rules.onChange(reopen);
    reopen(rules.current); // the kill switch may have been pressed during the window
  };
  if (strategy === 'read-only') {
    // From here the store refuses every application write to the table, so
    // everything it will ever take is at or before the head LSN. A write in
    // flight fails with 503 when it arrives, now or after the flip.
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
      flip();
    } finally {
      if (!flipped) legacy.readOnlyTables.delete(table);
    }
    // New writes go to new already; wait for the last ones sent to legacy, so
    // that the report counts every write that was refused.
    await waitFor(() => facade.writesInFlight[group].legacy === 0, timers, { what: 'legacy writes in flight' }).catch(() => {});
  } else if (strategy === 'zero-downtime') {
    const release = facade.holdWrites(group);
    try {
      await waitFor(() => facade.writesInFlight[group].legacy === 0, timers, { what: 'legacy writes in flight' });
      // The held writes do not notice; a write that timed out at the facade
      // but is still running in the monolith does.
      legacy.readOnlyTables.add(table);
      report.lsnAtFreeze = legacy.headLsn;
      const barrier = legacy.headLsn;
      await waitFor(() => cdc.position >= barrier, timers, { what: 'CDC to reach the barrier' });
      startReverse();
      flip();
    } finally {
      if (!flipped) legacy.readOnlyTables.delete(table);
      release();
    }
  } else throw new RangeError(`unknown strategy ${strategy}`);
  report.writesRejected = legacy.rejectedWrites - rejectedBefore;
  report.ruleVersion = rules.current.version;
  return report;
}
