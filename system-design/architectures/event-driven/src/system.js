/**
 * Wires the bus, the schema registry, the services, the projections and
 * one consumer group per service. The same function builds the real HTTP
 * service (real clock, no simulated costs) and every simulation and test
 * (virtual clock, costs in ms per event).
 *
 * Two independent choices:
 *
 * - `style`: `state` (event-carried state transfer: fat events, services
 *   keep what they need) or `notification` (thin events with only the
 *   order id: every service calls the order service back for details).
 * - `flow`: `choreography` (each service reacts to the previous service's
 *   event; nobody owns the flow) or `orchestration` (an orchestrator
 *   reacts to results and sends commands).
 * @module system
 *
 * @author Animesh Kumar Dubey
 */

import { isDeepStrictEqual } from 'node:util';
import { EventBus } from './bus.js';
import { mulberry32 } from './clock.js';
import { ConsumerInstance } from './consumer.js';
import { COMMAND_TOPICS, EVENT_TOPICS, idGenerator, STATUS } from './events.js';
import { silentLogger } from './log.js';
import { AnalyticsProjection, OrderView } from './projections.js';
import { catalogueRegistry, catalogueUpcasters, EventReader, SchemaError } from './schema.js';
import { DispatchService, KitchenService, NotificationService, Orchestrator, OrderService, PaymentService, Producer } from './services.js';

/** Members per consumer group. */
export const DEFAULT_INSTANCES = Object.freeze({ order: 1, payment: 4, kitchen: 2, dispatch: 2, notification: 2, analytics: 1, view: 2, orchestrator: 2 });

/** Simulated processing time per event a service acts on (ms). */
export const SIM_COSTS = Object.freeze({ order: 2, payment: 30, kitchen: 4, dispatch: 6, notification: 3, analytics: 0.25, view: 0.5, orchestrator: 1 });

/** Reading and skipping an event a service does not act on (ms). */
export const SKIP_COST_MS = 0.02;

/** The schema version each consumer was built against. */
export const READS = Object.freeze({
  order: { PaymentFailed: 1, CancelOrder: 1 },
  payment: { OrderPlaced: 2, AuthorizePayment: 1 },
  kitchen: { OrderPlaced: 1, PrepareFood: 1 },
  dispatch: { FoodReady: 1, AssignCourier: 1 },
  notification: { CourierAssigned: 1, OrderDelivered: 1, OrderCancelled: 1 },
  orchestrator: { OrderPlaced: 2 },
  view: { OrderPlaced: 2 },
  analytics: { OrderPlaced: 3 },
});

/**
 * Which topics each group reads.
 * @param {'choreography'|'orchestration'} flow
 * @param {'state'|'notification'} style
 * @returns {Record<string, string[]>}
 */
export function subscriptions(flow, style) {
  const all = [...EVENT_TOPICS];
  if (flow === 'orchestration') {
    return {
      orchestrator: all, order: ['order.commands'], payment: ['payment.commands'], kitchen: ['kitchen.commands'],
      dispatch: ['dispatch.commands'], notification: ['orders', 'dispatch'], analytics: all, view: all,
    };
  }
  return {
    order: ['payments'], payment: ['orders'], kitchen: style === 'state' ? ['orders', 'payments'] : ['payments'], dispatch: ['kitchen'],
    notification: ['orders', 'dispatch'], analytics: all, view: all,
  };
}

/**
 * @param {object} [o]
 * @param {{now(): number, after: Function, cancel: Function}} o.clock
 * @param {number} [o.seed]
 * @param {'state'|'notification'} [o.style]
 * @param {'choreography'|'orchestration'} [o.flow]
 * @param {number} [o.partitions] per topic
 * @param {object} [o.instances] members per group
 * @param {object|null} [o.costs] ms per event per group (null: no simulated cost)
 * @param {number} [o.callbackMs] cost of one call-back to the order service
 * @param {number} [o.fetchWaitMs]
 * @param {number} [o.batchOverheadMs]
 * @param {number} [o.maxBatch]
 * @param {object} [o.retry]
 * @param {number} [o.sessionTimeoutMs]
 * @param {boolean} [o.dlq]
 * @param {number} [o.producerDuplicateRate]
 * @param {boolean} [o.validateAtProducer] use the registry when publishing
 * @param {boolean} [o.upcasting]
 * @param {number} [o.writeVersion] OrderPlaced version the order service writes
 * @param {number} [o.failPermille] payments declined per thousand
 * @param {number} [o.retentionRecords]
 * @param {{maxKeys?: number, ttlMs?: number}} [o.idempotency] how many Idempotency-Keys the order service remembers, and how long
 * @param {object} [o.logger]
 * @param {(event: object, lagMs: number, flowMs: number|null) => void} [o.onViewApplied]
 */
export function createSystem({
  clock, seed = 1, style = 'state', flow = 'choreography', partitions = 8, instances = {}, costs = null, callbackMs = 0,
  fetchWaitMs = 0, batchOverheadMs = 0, maxBatch = 100, retry = { baseMs: 10, capMs: 1000, maxAttempts: 3 }, sessionTimeoutMs = 3000,
  dlq = true, producerDuplicateRate = 0, validateAtProducer = true, upcasting = true, writeVersion = 2, failPermille = 20,
  retentionRecords = Infinity, idempotency = {}, logger = silentLogger, onViewApplied = () => {},
} = {}) {
  // A typo here would start a system on which every order stops half way.
  if (style !== 'state' && style !== 'notification') throw new RangeError(`style must be state or notification, not ${style}`);
  if (flow !== 'choreography' && flow !== 'orchestration') throw new RangeError(`flow must be choreography or orchestration, not ${flow}`);
  if (!Number.isInteger(partitions) || partitions < 1) throw new RangeError('partitions must be a positive integer');
  if (flow === 'orchestration' && style !== 'state') throw new RangeError('orchestration is built for the state style only');
  const rand = mulberry32(seed);
  const bus = new EventBus({ clock, retentionRecords });
  for (const t of EVENT_TOPICS) bus.createTopic(t, partitions);
  if (flow === 'orchestration') for (const t of COMMAND_TOPICS) bus.createTopic(t, partitions);
  const registry = catalogueRegistry(style);
  const upcasters = upcasting ? catalogueUpcasters() : null;
  const ids = { event: idGenerator('evt'), order: idGenerator('ord') };
  const readers = {};
  const readerFor = (group) => (readers[group] ??= new EventReader({ registry, upcasters, reads: style === 'notification' ? {} : READS[group] }));
  const producers = {};
  const producer = (name) => (producers[name] = new Producer({ bus, registry, name, validate: validateAtProducer, duplicateRate: producerDuplicateRate, rand, logger }));

  const order = new OrderService({ producer: producer('order'), reader: readerFor('order'), ids, flow, style, clock, writeVersion, idempotency });
  const common = (name) => ({ producer: producer(name), reader: readerFor(name), ids, flow, style, orderApi: order });
  const services = {
    order,
    payment: new PaymentService({ ...common('payment'), failPermille }),
    kitchen: new KitchenService(common('kitchen')),
    dispatch: new DispatchService(common('dispatch')),
    notification: new NotificationService(common('notification')),
  };
  if (flow === 'orchestration') services.orchestrator = new Orchestrator(common('orchestrator'));

  // Projections read order details from OrderPlaced, or call back in the thin style.
  const callbacks = { view: 0, analytics: 0 };
  const detailsFor = (name) => {
    const reader = readerFor(name);
    return style === 'notification' ? (e) => {
      callbacks[name]++;
      return order.get(e.key);
    } : (e) => reader.read(e);
  };
  const view = new OrderView({ clock, details: detailsFor('view'), onApplied: onViewApplied });
  const analytics = new AnalyticsProjection({ details: detailsFor('analytics') });

  const handlers = {
    ...Object.fromEntries(Object.entries(services).map(([name, svc]) => [name, {
      handle: (e, r) => svc.handle(e, r), acts: (e) => svc.acts(e), callbacks: (e) => (svc.callbacks ? svc.callbacks(e) : 0),
    }])),
    view: { handle: (e, r) => view.apply(e, r), acts: (e) => !!STATUS[e.type], callbacks: (e) => (e.type === 'OrderPlaced' ? 1 : 0) },
    analytics: { handle: (e) => analytics.apply(e), acts: (e) => !!STATUS[e.type], callbacks: (e) => (e.type === 'OrderPlaced' ? 1 : 0) },
  };

  const costOf = (group) => {
    if (!costs) return () => 0;
    const h = handlers[group];
    const c = costs[group] ?? 0;
    const cb = style === 'notification' ? callbackMs : 0;
    return (e) => {
      if (!h.acts(e)) return SKIP_COST_MS;
      if (group === 'kitchen' && e.type === 'OrderPlaced') return 0.5; // keeping the local copy
      return c + cb * h.callbacks(e);
    };
  };

  const subs = subscriptions(flow, style);
  const consumers = {};
  const groups = {};
  for (const [group, topics] of Object.entries(subs)) {
    const g = bus.group(group);
    g.subscribe(topics);
    groups[group] = g;
    const h = handlers[group];
    const handle = logger.enabled ? (e, r) => {
      h.handle(e, r);
      if (h.acts(e)) {
        logger.info('event handled', {
          service: group, eventId: e.id, type: e.type, correlationId: e.correlationId, causationId: e.causationId,
          topic: r.topic, partition: r.partition, offset: r.offset,
        });
      }
    } : h.handle;
    const n = instances[group] ?? DEFAULT_INSTANCES[group];
    consumers[group] = Array.from({ length: n }, (_, i) => new ConsumerInstance({
      bus, group: g, id: `${group}-${i + 1}`, clock, handle, costOf: costOf(group), maxBatch, fetchWaitMs, batchOverheadMs,
      retry, dlq, sessionTimeoutMs, rand, logger,
    }));
  }

  const all = () => Object.values(consumers).flat();
  return {
    clock, bus, registry, upcasters, ids, style, flow, services, view, analytics, consumers, groups, producers, callbacks, readers,

    /** Starts every consumer. */
    start() {
      for (const c of all()) c.start();
      return this;
    },

    /** Stops every consumer (graceful). */
    stop() {
      for (const c of all()) if (c.running) c.stop();
    },

    /** POST /orders. */
    place(input, opts) {
      return order.place(input, opts);
    },

    /** @returns {number} lag of one group, in events */
    lag(group) {
      return groups[group].lag();
    },

    /** @returns {Record<string, number>} */
    lags() {
      return Object.fromEntries(Object.entries(groups).map(([n, g]) => [n, g.lag()]));
    },

    /** Records in every dead-letter topic. */
    dlqCount() {
      let n = 0;
      for (const [name, t] of bus.topics) if (name.endsWith('.dlq')) for (const p of t.parts) n += p.records.length;
      return n;
    },

    /** Deliveries that idempotency turned into no-ops. */
    duplicatesAbsorbed() {
      let n = view.stats.duplicates + analytics.stats.duplicates;
      for (const s of Object.values(services)) n += s.stats.duplicates;
      return n;
    },

    /** Successful call-backs to the order service. */
    callbacksMade() {
      return order.stats.apiCalls - order.stats.apiFailures;
    },

    /** Domain events (not commands, not DLQ, duplicates included) and commands published. */
    published() {
      let events = 0;
      let commands = 0;
      for (const t of EVENT_TOPICS) events += bus.stats.byTopic[t].records;
      if (flow === 'orchestration') for (const t of COMMAND_TOPICS) commands += bus.stats.byTopic[t].records;
      let bytes = 0;
      for (const t of [...EVENT_TOPICS, ...(flow === 'orchestration' ? COMMAND_TOPICS : [])]) bytes += bus.stats.byTopic[t].bytes;
      return { events, commands, bytes };
    },

    /**
     * Rebuilds the analytics read model from the log (every partition of
     * every event topic, from the oldest record) and puts it in the place of
     * the live copy. It runs in one go, and it remembers which events it
     * counted, so events the live group reads later are not counted twice.
     * An event that no reader can parse is skipped (its live copy went to
     * the DLQ). When retention has already removed the start of a partition,
     * the log is no longer the whole history: the live copy then stays.
     * @returns {{events: number, skipped: number, snapshot: object, matchesLive: boolean, replaced: boolean}} `matchesLive`: whether the old copy was the same
     */
    rebuildAnalytics() {
      const fresh = new AnalyticsProjection({ details: detailsFor('analytics') });
      let events = 0;
      let skipped = 0;
      let whole = true;
      for (const t of EVENT_TOPICS) {
        const n = bus.partitionCount(t);
        for (let p = 0; p < n; p++) {
          const start = bus.startOffset(t, p);
          if (start > 0) whole = false;
          for (const r of bus.read(t, p, start, Infinity)) {
            events++;
            try {
              fresh.apply(r.event);
            } catch (err) {
              if (!(err instanceof SchemaError)) throw err;
              skipped++;
            }
          }
        }
      }
      const snapshot = fresh.snapshot();
      const matchesLive = isDeepStrictEqual(snapshot, analytics.snapshot());
      if (whole) {
        analytics.state = fresh.state;
        analytics.seen = fresh.seen;
      }
      return { events, skipped, snapshot, matchesLive, replaced: whole };
    },
  };
}
