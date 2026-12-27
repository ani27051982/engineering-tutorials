/**
 * Rebuilding a business flow from logs alone.
 *
 * With choreography nobody owns the flow: the order service publishes
 * OrderPlaced and has no idea who reacts, what they publish, or whether
 * the order was ever delivered ("event soup"). The cure is boring
 * discipline: every event carries the flow's `correlationId` and the
 * `causationId` of the event that caused it, and every service logs one
 * JSON line when it publishes and one when it handles an event. Then one
 * search for the correlation id gives the whole flow, and the causation
 * ids turn it into a tree: who caused what, who reacted, where it stopped.
 * A client that sends one id with several orders gets them all in one flow,
 * which is complete only when every one of them has ended.
 * @module tracing
 *
 * @author Animesh Kumar Dubey
 */

import { COMMANDS, FLOW } from './events.js';

const OUTCOME = { OrderDelivered: 'DELIVERED', OrderCancelled: 'CANCELLED' };

/**
 * @param {string[]} lines JSON log lines (any order, any services)
 * @param {string} correlationId
 * @returns {object|null} null when no line has this correlation id
 */
export function reconstructFlow(lines, correlationId) {
  const entries = [];
  for (const l of lines) {
    let e;
    try {
      e = JSON.parse(l);
    } catch {
      continue; // a torn line in a log pipeline must not break the trace
    }
    if (e.correlationId === correlationId) entries.push(e);
  }
  if (entries.length === 0) return null;
  const t = (e) => Date.parse(e.ts);
  const nodes = new Map();
  let duplicatesPublished = 0;
  const handledBy = new Map();
  const deadLettered = [];
  let failures = 0;
  for (const e of entries) {
    if (e.msg === 'event published') {
      if (nodes.has(e.eventId)) {
        duplicatesPublished++;
        continue;
      }
      nodes.set(e.eventId, {
        eventId: e.eventId, type: e.type, kind: COMMANDS.has(e.type) ? 'command' : 'event', producer: e.service, causationId: e.causationId ?? null,
        orderVersion: e.orderVersion, topic: e.topic, partition: e.partition, offset: e.offset, ts: t(e), children: [],
      });
    } else if (e.msg === 'event handled') {
      let s = handledBy.get(e.eventId);
      if (!s) handledBy.set(e.eventId, (s = []));
      if (!s.includes(e.service)) s.push(e.service);
    } else if (e.msg === 'event dead-lettered') {
      failures++; // the last attempt has this line instead of "event failed"
      deadLettered.push({ eventId: e.eventId, type: e.type, service: e.service, error: e.error });
    } else if (e.msg === 'event failed') failures++;
  }
  const roots = [];
  for (const n of nodes.values()) {
    const parent = n.causationId && nodes.get(n.causationId);
    if (parent) parent.children.push(n);
    else roots.push(n);
  }
  const t0 = Math.min(...[...nodes.values()].map((n) => n.ts), ...entries.map(t));
  const steps = [];
  const text = [];
  const walk = (n, depth) => {
    const consumers = handledBy.get(n.eventId) ?? [];
    steps.push({
      depth, eventId: n.eventId, type: n.type, kind: n.kind, producer: n.producer, causationId: n.causationId, orderVersion: n.orderVersion,
      topic: n.topic, partition: n.partition, offset: n.offset, atMs: n.ts - t0, handledBy: consumers,
    });
    text.push(`${'  '.repeat(depth)}${n.type} [${n.producer}, ${n.topic}/${n.partition}@${n.offset}, +${n.ts - t0} ms] -> ${consumers.join(', ') || '(nobody yet)'}`);
    n.children.sort((a, b) => a.ts - b.ts || a.orderVersion - b.orderVersion);
    for (const c of n.children) walk(c, depth + 1);
  };
  roots.sort((a, b) => a.ts - b.ts);
  for (const r of roots) walk(r, 0);
  const events = steps.filter((s) => s.kind === 'event');
  // An order ends with one outcome event; count them, so that one finished order cannot hide another.
  const placed = events.filter((s) => s.type === 'OrderPlaced').length;
  const outcomes = events.map((s) => OUTCOME[s.type]).filter(Boolean);
  const outcome = outcomes.length >= Math.max(1, placed) ? [...new Set(outcomes)].join(', ') : null;
  // Where it stopped: the last event, with several orders the last event of the first one without an outcome.
  const eventsOf = (n) => [...(n.kind === 'event' ? [n] : []), ...n.children.flatMap(eventsOf)];
  const open = placed > 1 ? roots.map(eventsOf).find((list) => !list.some((n) => OUTCOME[n.type])) ?? events : events;
  const last = open.reduce((a, b) => (b.orderVersion > (a?.orderVersion ?? 0) ? b : a), null);
  let stuck = null;
  if (!outcome && last) {
    const next = FLOW[FLOW.indexOf(last.type) + 1] ?? null;
    stuck = { after: last.type, waitingFor: next, deadLettered: deadLettered.length > 0 };
  }
  return {
    correlationId, complete: outcome !== null, outcome, events: events.length, commands: steps.length - events.length,
    services: [...new Set(steps.flatMap((s) => [s.producer, ...s.handledBy]))].sort(),
    durationMs: Math.max(...steps.map((s) => s.atMs), 0), steps, tree: text, deadLettered, failures, duplicatesPublished, stuck,
  };
}
