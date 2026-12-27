/**
 * Routing rules: which backend serves a request, decided per route, per
 * tenant and per percentage of users, with sticky assignment and instant
 * rollback.
 *
 * A rule set is an immutable snapshot with a version. Changing a rule
 * builds a new snapshot and swaps one reference, so a request sees either
 * the old rules or the new ones, never half of each, and a rollback takes
 * effect on the very next request (requests already in flight finish where
 * they started).
 *
 * Decision order for one request:
 *   1. kill switch on            -> legacy
 *   2. route mode 'legacy'        -> legacy ('shadow' too, plus a mirror)
 *   3. route mode 'new'           -> new
 *   4. mode 'canary': tenant pin  -> that backend (per-tenant routing)
 *   5. mode 'canary': user bucket -> new when bucket < percent x 100
 * A request served by legacy is mirrored to the shadow target for
 * `shadowPercent` of requests (chosen by request id, so it is stable too).
 * While it is not set (null), that is every request in mode 'shadow' and
 * none in mode 'canary'; a 0 set by hand is 0 in both.
 * @module rules
 *
 * @author Animesh Kumar Dubey
 */

import { BUCKETS, bucketOf } from './hash.js';
import { GROUPS, ROUTES, routeByName } from './routes.js';

export const MODES = Object.freeze(['legacy', 'shadow', 'canary', 'new']);
export const BACKENDS = Object.freeze(['legacy', 'new']);
export const SHADOW_TARGETS = Object.freeze(['new', 'candidate']);

/** The rule of a route that has not started migrating. */
export const LEGACY_RULE = Object.freeze({ mode: 'legacy', percent: 0, tenants: Object.freeze({}), shadowPercent: null, shadowTarget: 'new', fallback: true });

function freezeRules(r) {
  for (const route of Object.values(r.routes)) {
    Object.freeze(route.tenants);
    Object.freeze(route);
  }
  Object.freeze(r.routes);
  Object.freeze(r.salts);
  return Object.freeze(r);
}

/**
 * Checks one route rule and fills defaults.
 * @param {object} rule
 * @returns {object}
 */
export function validateRule(rule) {
  const r = { ...LEGACY_RULE, ...rule, tenants: { ...(rule.tenants ?? {}) } };
  if (!MODES.includes(r.mode)) throw new RangeError(`mode must be one of ${MODES.join(', ')}`);
  for (const k of ['percent', 'shadowPercent']) {
    if (k === 'shadowPercent' && r[k] === null) continue;
    if (typeof r[k] !== 'number' || !(r[k] >= 0 && r[k] <= 100)) throw new RangeError(`${k} must be 0..100`);
  }
  if (!SHADOW_TARGETS.includes(r.shadowTarget)) throw new RangeError(`shadowTarget must be one of ${SHADOW_TARGETS.join(', ')}`);
  for (const [t, b] of Object.entries(r.tenants)) {
    if (!/^[a-z0-9-]{1,32}$/.test(t) || !BACKENDS.includes(b)) throw new RangeError(`tenant pin ${t} -> ${b} is invalid`);
  }
  if (typeof r.fallback !== 'boolean') throw new RangeError('fallback must be true or false');
  return r;
}

/**
 * @param {{routes?: Record<string, object>, killSwitch?: boolean, migrationId?: string}} [o]
 * @returns {object} a frozen rule set, version 1
 */
export function makeRules({ routes = {}, killSwitch = false, migrationId = 'm1' } = {}) {
  const all = {};
  for (const r of ROUTES) all[r.name] = validateRule(routes[r.name] ?? LEGACY_RULE);
  for (const name of Object.keys(routes)) if (!routeByName(name)) throw new RangeError(`unknown route ${name}`);
  return freezeRules({ version: 1, killSwitch, salts: Object.fromEntries(GROUPS.map((g) => [g, `${g}:${migrationId}`])), routes: all });
}

/**
 * The decision for one request.
 * @param {object} rules a snapshot
 * @param {string} routeName
 * @param {{userId?: string, tenant?: string, requestId?: string}} who
 * @returns {{backend: 'legacy'|'new', reason: string, shadow: null|'new'|'candidate', ruleVersion: number}}
 */
export function decide(rules, routeName, { userId = 'anonymous', tenant = '', requestId = '' } = {}) {
  const rule = rules.routes[routeName];
  const group = routeByName(routeName).group;
  let backend = 'legacy';
  let reason;
  if (rules.killSwitch) reason = 'kill_switch';
  else if (rule.mode === 'legacy' || rule.mode === 'shadow') reason = `mode_${rule.mode}`;
  else if (rule.mode === 'new') [backend, reason] = ['new', 'mode_new'];
  // Own keys only: a client's X-Tenant-Id may be 'constructor'.
  else if (Object.hasOwn(rule.tenants, tenant)) [backend, reason] = [rule.tenants[tenant], 'tenant'];
  else if (bucketOf(userId, rules.salts[group]) < Math.round(rule.percent * (BUCKETS / 100))) [backend, reason] = ['new', 'percent'];
  else reason = 'not_in_canary';
  let shadow = null;
  const mirror = rule.shadowPercent ?? (rule.mode === 'shadow' ? 100 : 0);
  if (backend === 'legacy' && !rules.killSwitch && rule.mode !== 'legacy' && mirror > 0) {
    if (bucketOf(requestId, 'shadow') < Math.round(mirror * (BUCKETS / 100))) shadow = rule.shadowTarget;
  }
  return { backend, reason, shadow, ruleVersion: rules.version };
}

/** Rule sets kept in the history (the oldest is dropped first). */
export const MAX_HISTORY = 100;

/**
 * Holds the current rule set and its history. Every change is a new
 * frozen snapshot with version + 1; each history entry holds the snapshot
 * that went live and when.
 */
export class RuleStore {
  /**
   * @param {object} [initial] from makeRules
   * @param {{now(): number}} [timers] gives `at` in the history (the server passes the wall clock)
   */
  constructor(initial = makeRules(), timers = { now: () => 0 }) {
    this.current = initial;
    this.timers = timers;
    this.history = [{ version: initial.version, at: timers.now(), change: 'initial', reason: 'start', rules: initial }];
    this.listeners = [];
  }

  /** @param {(rules: object, entry: object) => void} fn called after every change, before the next request is routed
   *  @returns {() => void} unsubscribe */
  onChange(fn) {
    this.listeners.push(fn);
    return () => {
      this.listeners = this.listeners.filter((l) => l !== fn);
    };
  }

  #swap(mutate, change, reason) {
    const routes = Object.fromEntries(Object.entries(this.current.routes).map(([k, v]) => [k, { ...v, tenants: { ...v.tenants } }]));
    const next = { version: this.current.version + 1, killSwitch: this.current.killSwitch, salts: { ...this.current.salts }, routes };
    mutate(next);
    for (const k of Object.keys(next.routes)) next.routes[k] = validateRule(next.routes[k]);
    this.current = freezeRules(next);
    const entry = { version: next.version, at: this.timers.now(), change, reason, rules: this.current };
    this.history.push(entry);
    if (this.history.length > MAX_HISTORY) this.history.shift();
    for (const fn of this.listeners) fn(this.current, entry);
    return this.current;
  }

  /** The routes of a route name or a group name ('orders' covers its three routes). */
  static targets(nameOrGroup) {
    if (nameOrGroup === 'all') return ROUTES.map((r) => r.name);
    if (GROUPS.includes(nameOrGroup)) return ROUTES.filter((r) => r.group === nameOrGroup).map((r) => r.name);
    if (routeByName(nameOrGroup)) return [nameOrGroup];
    throw new RangeError(`unknown route or group ${nameOrGroup}`);
  }

  /**
   * Changes the rule of a route or of every route in a group.
   * @param {string} nameOrGroup @param {object} patch @param {string} [reason]
   */
  update(nameOrGroup, patch, reason = 'manual') {
    const names = RuleStore.targets(nameOrGroup);
    return this.#swap((next) => {
      for (const n of names) next.routes[n] = { ...next.routes[n], ...patch, tenants: { ...(patch.tenants ?? next.routes[n].tenants) } };
    }, `${nameOrGroup} ${JSON.stringify(patch)}`, reason);
  }

  /**
   * Instant rollback: the routes go back to legacy (percent 0, tenant pins
   * to new removed). A route that was shadowed, or has a shadow percentage,
   * goes to mode 'shadow' so the fix can be verified; one that was on
   * legacy stays there.
   * @param {string} nameOrGroup a route, a group or 'all'
   * @param {string} [reason]
   */
  rollback(nameOrGroup, reason = 'manual') {
    const names = RuleStore.targets(nameOrGroup);
    return this.#swap((next) => {
      for (const n of names) {
        const r = next.routes[n];
        const tenants = Object.fromEntries(Object.entries(r.tenants).filter(([, b]) => b !== 'new'));
        next.routes[n] = { ...r, mode: r.mode !== 'legacy' && (r.mode === 'shadow' || r.shadowPercent > 0) ? 'shadow' : 'legacy', percent: 0, tenants };
      }
    }, `rollback ${nameOrGroup}`, reason);
  }

  /** The kill switch: every request to legacy, whatever the routes say. */
  setKillSwitch(on, reason = 'manual') {
    return this.#swap((next) => {
      next.killSwitch = Boolean(on);
    }, `kill switch ${on ? 'on' : 'off'}`, reason);
  }
}
