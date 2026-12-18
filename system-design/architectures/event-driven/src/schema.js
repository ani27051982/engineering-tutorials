/**
 * Schema evolution: a small schema registry with compatibility checks, the
 * reader side (defaults, forward reads) and upcasters.
 *
 * A schema is `{ fields: { name: { type, required?, default? } } }` with
 * types string, number, integer, boolean, array, object. The rules are
 * those of Avro and Protobuf registries, reduced to the parts that matter:
 *
 * - BACKWARD: a reader on the new schema can read events written with the
 *   old one. A new field needs a default (old events lack it).
 * - FORWARD: a reader on the old schema can read events written with the
 *   new one. A field the old schema requires (without default) may not be
 *   removed or become optional (new events would lack it).
 * - FULL: both. *_TRANSITIVE: against every earlier version, not only the
 *   last one. A changed type breaks both directions.
 *
 * Consumers upgrade at different times, so on a log that keeps months of
 * events every reader meets every version. The registry refuses a breaking
 * change when the producer registers it (at deploy time), long before a
 * consumer would fail on it at 3 a.m.
 *
 * An upcaster turns an old event into the shape of a newer version when a
 * default is not enough: v1 OrderPlaced had no currency; the default
 * would say EUR, but a London order was in GBP, which the upcaster knows
 * from the city.
 * @module schema
 *
 * @author Animesh Kumar Dubey
 */

import { CURRENCY_OF } from './events.js';

export const MODES = ['NONE', 'BACKWARD', 'FORWARD', 'FULL', 'BACKWARD_TRANSITIVE', 'FORWARD_TRANSITIVE', 'FULL_TRANSITIVE'];

/** The producer registered a schema that breaks the subject's compatibility mode. */
export class IncompatibleSchemaError extends Error {
  constructor(subject, problems) {
    super(`${subject}: incompatible schema: ${problems.join('; ')}`);
    this.subject = subject;
    this.problems = problems;
  }
}

/** An event does not match its schema (missing field, wrong type). */
export class SchemaError extends Error {
  constructor(message, problems = []) {
    super(message);
    this.problems = problems;
  }
}

const hasDefault = (spec) => spec && Object.prototype.hasOwnProperty.call(spec, 'default');
/** A field a reader cannot do without. */
const mandatory = (spec) => spec && spec.required === true && !hasDefault(spec);

/**
 * Problems that stop `next` from replacing `prev` under one direction.
 * @param {object} prev @param {object} next @param {'BACKWARD'|'FORWARD'} direction
 * @returns {string[]}
 */
function problemsOneWay(prev, next, direction) {
  const out = [];
  for (const [name, spec] of Object.entries(next.fields)) {
    const old = prev.fields[name];
    if (old && old.type !== spec.type) out.push(`field "${name}" changed type from ${old.type} to ${spec.type}`);
  }
  if (direction === 'BACKWARD') {
    for (const [name, spec] of Object.entries(next.fields)) {
      if (mandatory(spec) && !mandatory(prev.fields[name])) out.push(`new required field "${name}" has no default: a new reader cannot read old events`);
    }
  } else {
    for (const [name, spec] of Object.entries(prev.fields)) {
      if (!mandatory(spec)) continue;
      if (!next.fields[name]) out.push(`required field "${name}" removed: old readers fail on new events`);
      else if (!mandatory(next.fields[name])) out.push(`required field "${name}" became optional: old readers fail when it is missing`);
    }
  }
  return out;
}

/**
 * @param {object[]} previous every earlier version, oldest first
 * @param {object} next
 * @param {string} mode
 * @returns {{compatible: boolean, problems: string[]}}
 */
export function checkCompatibility(previous, next, mode) {
  if (!MODES.includes(mode)) throw new RangeError(`unknown mode ${mode}`);
  if (mode === 'NONE' || previous.length === 0) return { compatible: true, problems: [] };
  const against = mode.endsWith('_TRANSITIVE') ? previous : previous.slice(-1);
  const base = mode.replace('_TRANSITIVE', '');
  const dirs = base === 'FULL' ? ['BACKWARD', 'FORWARD'] : [base];
  const problems = new Set();
  for (const prev of against) for (const d of dirs) for (const p of problemsOneWay(prev, next, d)) problems.add(p);
  return { compatible: problems.size === 0, problems: [...problems] };
}

const TYPE_OK = {
  string: (v) => typeof v === 'string',
  number: (v) => typeof v === 'number' && Number.isFinite(v),
  integer: (v) => Number.isInteger(v),
  boolean: (v) => typeof v === 'boolean',
  array: (v) => Array.isArray(v),
  object: (v) => typeof v === 'object' && v !== null && !Array.isArray(v),
};

/** Problems of `data` against `schema` (as written: defaults do not apply). */
export function validateData(schema, data) {
  const out = [];
  if (typeof data !== 'object' || data === null) return ['data is not an object'];
  for (const [name, spec] of Object.entries(schema.fields)) {
    const v = data[name];
    if (v === undefined || v === null) {
      if (spec.required && !hasDefault(spec)) out.push(`missing required field "${name}"`);
      continue;
    }
    if (!TYPE_OK[spec.type](v)) out.push(`field "${name}" should be ${spec.type}`);
  }
  return out;
}

/** Versions of every event type, with a compatibility mode per subject. */
export class SchemaRegistry {
  /** @param {{defaultMode?: string}} [o] */
  constructor({ defaultMode = 'FULL_TRANSITIVE' } = {}) {
    if (!MODES.includes(defaultMode)) throw new RangeError(`unknown mode ${defaultMode}`);
    this.defaultMode = defaultMode;
    this.subjects = new Map(); // subject -> { mode, versions: [] }
    this.stats = { registered: 0, rejected: 0 };
  }

  #subject(name) {
    let s = this.subjects.get(name);
    if (!s) this.subjects.set(name, (s = { mode: this.defaultMode, versions: [] }));
    return s;
  }

  /** @param {string} subject @param {string} mode */
  setMode(subject, mode) {
    if (!MODES.includes(mode)) throw new RangeError(`unknown mode ${mode}`);
    this.#subject(subject).mode = mode;
  }

  /** @param {string} subject @returns {string} */
  mode(subject) {
    return this.#subject(subject).mode;
  }

  /**
   * Registers the next version, or throws IncompatibleSchemaError.
   * @param {string} subject @param {object} schema @returns {number} the version
   */
  register(subject, schema) {
    const s = this.#subject(subject);
    const r = checkCompatibility(s.versions, schema, s.mode);
    if (!r.compatible) {
      this.stats.rejected++;
      throw new IncompatibleSchemaError(subject, r.problems);
    }
    s.versions.push(schema);
    this.stats.registered++;
    return s.versions.length;
  }

  /** Checks without registering. */
  test(subject, schema) {
    const s = this.#subject(subject);
    return checkCompatibility(s.versions, schema, s.mode);
  }

  /** @returns {object|undefined} */
  schema(subject, version) {
    return this.subjects.get(subject)?.versions[version - 1];
  }

  /** @returns {number} 0 when the subject has no versions */
  latest(subject) {
    return this.subjects.get(subject)?.versions.length ?? 0;
  }

  /** Producer-side check: the data must match the version it claims. */
  validate(subject, version, data) {
    const schema = this.schema(subject, version);
    if (!schema) return [`${subject} v${version} is not registered`];
    return validateData(schema, data);
  }
}

/** Functions that turn version v of a type into version v + 1. */
export class Upcasters {
  constructor() {
    this.fns = new Map();
  }

  /** @param {string} type @param {number} from @param {(data: object) => object} fn */
  add(type, from, fn) {
    this.fns.set(`${type}@${from}`, fn);
    return this;
  }

  /** Applies every upcaster from `from` up to `to`; a missing step leaves the data (defaults then apply). */
  upcast(type, from, to, data) {
    let d = data;
    for (let v = from; v < to; v++) {
      const fn = this.fns.get(`${type}@${v}`);
      if (fn) d = fn(d);
    }
    return d;
  }
}

/**
 * The reader side: each consumer was built against one version of each
 * type it reads. Older events are upcast (and defaults fill the rest);
 * newer events are read with the reader's schema (unknown fields ignored,
 * which works as long as the change was forward compatible).
 */
export class EventReader {
  /**
   * @param {object} o
   * @param {SchemaRegistry} o.registry
   * @param {Upcasters|null} [o.upcasters]
   * @param {Record<string, number>} o.reads version per type
   */
  constructor({ registry, upcasters = null, reads }) {
    this.registry = registry;
    this.upcasters = upcasters;
    this.reads = reads;
    this.stats = { read: 0, upcast: 0, forward: 0, defaulted: 0, failed: 0 };
  }

  /**
   * @param {{type: string, version: number, data: object}} event
   * @returns {object} the data as the reader's version, only its fields
   * @throws {SchemaError} a required field is missing or has the wrong type (a poison event)
   */
  read(event) {
    this.stats.read++;
    const want = this.reads[event.type] ?? event.version;
    let data = event.data ?? {};
    if (event.version < want) {
      this.stats.upcast++;
      if (this.upcasters) data = this.upcasters.upcast(event.type, event.version, want, data);
    } else if (event.version > want) this.stats.forward++;
    const schema = this.registry.schema(event.type, want);
    if (!schema) return { ...data };
    const out = {};
    const problems = [];
    for (const [name, spec] of Object.entries(schema.fields)) {
      let v = data?.[name];
      if (v === undefined || v === null) {
        if (hasDefault(spec)) {
          v = spec.default;
          if (spec.default !== null) this.stats.defaulted++;
        } else if (spec.required) {
          problems.push(`missing required field "${name}"`);
          continue;
        }
      } else if (!TYPE_OK[spec.type](v)) problems.push(`field "${name}" should be ${spec.type}`);
      out[name] = v ?? null;
    }
    if (problems.length) {
      this.stats.failed++;
      throw new SchemaError(`${event.type} v${event.version} read as v${want}: ${problems.join('; ')}`, problems);
    }
    return out;
  }
}

// ---------------------------------------------------------------------------
// The catalogue of this lesson
// ---------------------------------------------------------------------------
const S = (type, required = true) => ({ type, required });
const OPT = (type, def) => ({ type, required: false, default: def });

/** OrderPlaced, version by version (state-transfer style). */
export const ORDER_PLACED = {
  v1: { fields: { orderId: S('string'), customerId: S('string'), restaurantId: S('string'), city: S('string'), items: S('array'), total: S('number') } },
  v2: { fields: { orderId: S('string'), customerId: S('string'), restaurantId: S('string'), city: S('string'), items: S('array'), total: S('number'), currency: OPT('string', 'EUR'), promoCode: OPT('string', null) } },
  v3: { fields: { orderId: S('string'), customerId: S('string'), restaurantId: S('string'), city: S('string'), items: S('array'), total: S('number'), currency: OPT('string', 'EUR'), promoCode: OPT('string', null), totalCents: OPT('integer', null) } },
  /** The breaking change: `total` replaced by a required `totalCents`. */
  v3Breaking: { fields: { orderId: S('string'), customerId: S('string'), restaurantId: S('string'), city: S('string'), items: S('array'), currency: OPT('string', 'EUR'), promoCode: OPT('string', null), totalCents: S('integer') } },
  /** Another breaking change: `items` becomes a string. */
  itemsAsString: { fields: { orderId: S('string'), customerId: S('string'), restaurantId: S('string'), city: S('string'), items: S('string'), total: S('number'), currency: OPT('string', 'EUR'), promoCode: OPT('string', null) } },
};

/** The other types (one version each), state-transfer style. */
const FAT = {
  PaymentAuthorized: { fields: { orderId: S('string'), paymentId: S('string'), amount: S('number'), currency: S('string'), customerId: S('string') } },
  PaymentFailed: { fields: { orderId: S('string'), reason: S('string'), customerId: S('string') } },
  OrderAccepted: { fields: { orderId: S('string'), restaurantId: S('string'), etaMin: S('integer') } },
  OrderCancelled: { fields: { orderId: S('string'), reason: S('string'), customerId: S('string') } },
  FoodReady: { fields: { orderId: S('string'), restaurantId: S('string'), city: S('string'), customerId: S('string') } },
  CourierAssigned: { fields: { orderId: S('string'), courierId: S('string'), customerId: S('string') } },
  OrderDelivered: { fields: { orderId: S('string'), courierId: S('string'), customerId: S('string') } },
  AuthorizePayment: { fields: { orderId: S('string'), total: S('number'), currency: S('string'), customerId: S('string') } },
  PrepareFood: { fields: { orderId: S('string'), restaurantId: S('string'), items: S('array'), city: S('string'), customerId: S('string') } },
  AssignCourier: { fields: { orderId: S('string'), restaurantId: S('string'), city: S('string'), customerId: S('string') } },
  CancelOrder: { fields: { orderId: S('string'), reason: S('string'), customerId: S('string') } },
};

/** Every type in the thin (event notification) style: just the id. */
const THIN = { fields: { orderId: S('string') } };

/**
 * A registry loaded with the lesson's schemas.
 * @param {'state'|'notification'} style
 * @param {{orderPlacedVersions?: number}} [o] how many OrderPlaced versions to register (1 to 3)
 */
export function catalogueRegistry(style = 'state', { orderPlacedVersions = 3 } = {}) {
  const r = new SchemaRegistry({ defaultMode: 'FULL_TRANSITIVE' });
  if (style === 'notification') {
    for (const type of ['OrderPlaced', ...Object.keys(FAT)]) r.register(type, THIN);
    return r;
  }
  for (const v of ['v1', 'v2', 'v3'].slice(0, orderPlacedVersions)) r.register('OrderPlaced', ORDER_PLACED[v]);
  for (const [type, schema] of Object.entries(FAT)) r.register(type, schema);
  return r;
}

/** The lesson's upcasters. */
export function catalogueUpcasters() {
  return new Upcasters()
    // v1 had no currency: the city tells which one it was (a default would say EUR for London).
    .add('OrderPlaced', 1, (d) => ({ ...d, currency: d.currency ?? CURRENCY_OF[d.city] ?? 'EUR', promoCode: d.promoCode ?? null }))
    // v3 adds integer cents, derived from the old decimal total.
    .add('OrderPlaced', 2, (d) => ({ ...d, totalCents: d.totalCents ?? (typeof d.total === 'number' ? Math.round(d.total * 100) : null) }));
}
