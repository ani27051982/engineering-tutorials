// Regression: fixtures/regression/distributedtracing.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import {
  SequentialIdGenerator, SpanCollector, Tracer, buildTrace, formatTraceparent, inject, parseTraceparent, spanData,
} from '../../microservices/distributedtracing/distributed-tracing.js';

const fixture = loadFixture('distributedtracing');

for (const c of fixture.traceparent) {
  test(`distributedtracing traceparent: ${c.name}`, () => {
    const ctx = parseTraceparent(c.header);
    assert.equal(ctx === null ? null : formatTraceparent(ctx), c.expected);
  });
}

/** `<span id> <parent id or -> <service>:<name> <start>..<end> <STATUS>` plus ` k=v` per attribute. */
function collectedLine(s) {
  const attrs = Object.keys(s.attributes).sort().map((k) => ` ${k}=${s.attributes[k]}`).join('');
  return `${s.spanId} ${s.parentId ?? '-'} ${s.service}:${s.name} ${s.startMs}..${s.endMs} ${s.status}${attrs}`;
}

/** One script: a shared clock, id generator and collector; one tracer per service. */
function world() {
  const clock = { now: 0 };
  const ids = new SequentialIdGenerator();
  const collector = new SpanCollector();
  const tracers = new Map();
  const spans = new Map();
  const tracer = (service) => {
    if (!tracers.has(service)) tracers.set(service, new Tracer({ service, clock: () => clock.now, ids, collector }));
    return tracers.get(service);
  };
  const started = (handle, span) => {
    spans.set(handle, span);
    return formatTraceparent(span.context());
  };
  const mutate = (fn) => {
    try {
      fn();
      return null;
    } catch {
      return ERROR;
    }
  };
  return (op) => {
    const [kind, ...args] = op;
    switch (kind) {
      case 'advance':
        clock.now += args[0];
        return null;
      case 'start': {
        const [h, service, name, parent] = args;
        return started(h, tracer(service).startSpan(name, parent === null ? null : spans.get(parent).context()));
      }
      case 'start_via_header': {
        const [h, service, name, parent] = args;
        return started(h, tracer(service).startSpanFromHeaders(name, inject(spans.get(parent).context(), {})));
      }
      case 'start_from_header': {
        const [h, service, name, header] = args;
        return started(h, tracer(service).startSpanFromHeaders(name, header === null ? {} : { traceparent: header }));
      }
      case 'attr':
        return mutate(() => spans.get(args[0]).setAttribute(args[1], args[2]));
      case 'status':
        return mutate(() => spans.get(args[0]).setStatus(args[1]));
      case 'end':
        return mutate(() => spans.get(args[0]).end());
      case 'collected':
        return collector.spans().map(collectedLine);
      case 'tree':
        return buildTrace(collector.trace(spans.get(args[0]).traceId)).render();
      case 'critical_path':
        return buildTrace(collector.trace(spans.get(args[0]).traceId)).criticalPath()
          .map((n) => `${n.span.service}:${n.span.name}`);
      default:
        throw new Error(`unknown op ${kind}`);
    }
  };
}

for (const c of fixture.scripts) {
  test(`distributedtracing script: ${c.name}`, () => {
    const run = world();
    assert.deepEqual(c.ops.map(run), c.expected);
  });
}

for (const c of fixture.trees) {
  test(`distributedtracing tree: ${c.name}`, () => {
    const spans = c.spans.map((s) => spanData({
      traceId: s.trace_id, spanId: s.span_id, parentId: s.parent_id, name: s.name, service: s.service,
      startMs: s.start_ms, endMs: s.end_ms, status: s.status,
    }));
    if (c.expected === ERROR) {
      assert.throws(() => buildTrace(spans), { name: 'TraceError' });
      return;
    }
    const tree = buildTrace(spans);
    assert.deepEqual(tree.render(), c.expected.tree);
    assert.deepEqual(tree.criticalPath().map((n) => `${n.span.service}:${n.span.name}`), c.expected.critical_path);
  });
}
