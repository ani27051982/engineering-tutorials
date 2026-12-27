// Regression: named tests for bugs that are easy to reintroduce.
// Each test name says which bug it guards against.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ApiGateway, RouteTable } from '../../microservices/apigateway/api-gateway.js';
import { CachingProxy, SlowDataService } from '../../structural/proxy/data-proxy.js';
import { EventBus, RecordingSubscriber } from '../../behavioral/observer/event-bus.js';
import { CircuitBreaker, CircuitOpenError } from '../../microservices/circuitbreaker/circuit-breaker.js';
import { RetryPolicy } from '../../microservices/retry/retry.js';
import { HttpRequestBuilder } from '../../creational/builder/http-request-builder.js';
import { Document } from '../../creational/prototype/document-prototype.js';
import { TextEditor, DeleteCommand, CommandHistory, AppendCommand } from '../../behavioral/command/text-editor.js';
import { Order } from '../../behavioral/state/order-state.js';
import { makeBeverage, UnknownMenuItemError } from '../../structural/decorator/coffee.js';
import { OrderStore } from '../../microservices/outbox/outbox.js';

test('bug: plain startsWith routed "/usersx" to the "/users" service', () => {
  const table = new RouteTable();
  table.add('/users', 'user-service');
  assert.equal(table.match('/usersx'), null);
  assert.equal(table.match('/users-archive/1'), null);
});

test('bug: caching proxy cached a rejected promise, so one outage poisoned the key forever', async () => {
  const backend = new SlowDataService({ k: 'v' }, { failKeys: ['k'] });
  const proxy = new CachingProxy(backend);
  await assert.rejects(proxy.fetch('k'));
  backend.failKeys.clear();
  assert.equal(await proxy.fetch('k'), 'v');
  assert.equal(backend.calls, 2);
});

test('bug: unsubscribing during publish skipped the next subscriber', () => {
  const bus = new EventBus();
  const log = [];
  const selfRemoving = {
    name: 'once',
    update(topic, message) {
      log.push(`once:${message}`);
      bus.unsubscribe(this, topic);
    },
  };
  bus.subscribe(selfRemoving, 't');
  bus.subscribe(new RecordingSubscriber('b', log), 't');
  bus.publish('t', 'm1');
  bus.publish('t', 'm2');
  assert.deepEqual(log, ['once:m1', 'b:m1', 'b:m2']);
});

test('bug: half-open breaker let every concurrent request through as a trial', async () => {
  let now = 0;
  const breaker = new CircuitBreaker({ failureThreshold: 1, resetTimeoutMs: 100, now: () => now });
  await assert.rejects(breaker.call(() => {
    throw new Error('down');
  }));
  now = 100;
  let backendCalls = 0;
  let release;
  const gate = new Promise((resolve) => (release = resolve));
  const trial = breaker.call(async () => {
    backendCalls += 1;
    await gate;
    return 'ok';
  });
  await assert.rejects(breaker.call(() => (backendCalls += 1)), CircuitOpenError);
  release();
  assert.equal(await trial, 'ok');
  assert.equal(backendCalls, 1);
});

test('bug: retry slept after the final failed attempt', async () => {
  const delays = [];
  const policy = new RetryPolicy({ maxAttempts: 3, baseDelayMs: 10, multiplier: 2, maxDelayMs: 100, sleep: (ms) => void delays.push(ms) });
  await assert.rejects(policy.execute(() => {
    throw new Error('x');
  }));
  assert.deepEqual(delays, [10, 20]);
});

test('bug: reusing a builder mutated headers of a request built earlier', () => {
  const builder = new HttpRequestBuilder().url('https://example.com').header('a', '1');
  const first = builder.build();
  builder.header('b', '2').query('q', 'x');
  assert.deepEqual(first.headers, { a: '1' });
  assert.equal(first.fullUrl(), 'https://example.com');
});

test('bug: shallow clone shared nested arrays between prototype and copy', () => {
  const original = new Document({ tags: ['a'] });
  original.addSection('S', ['p']);
  const copy = original.clone();
  assert.notEqual(copy.tags, original.tags);
  assert.notEqual(copy.sections[0], original.sections[0]);
  assert.notEqual(copy.sections[0].paragraphs, original.sections[0].paragraphs);
});

test('bug: undo of an over-long delete restored count characters instead of what was removed', () => {
  const editor = new TextEditor();
  const history = new CommandHistory();
  history.execute(new AppendCommand(editor, 'ab'));
  history.execute(new DeleteCommand(editor, 5));
  history.undo();
  assert.equal(editor.text, 'ab');
});

test('bug: a command whose undo or redo threw was dropped from the history', () => {
  const editor = new TextEditor();
  const history = new CommandHistory();
  let broken = false;
  const failIfBroken = () => {
    if (broken) throw new Error('disk full');
  };
  const flaky = {
    execute() {
      failIfBroken();
      editor.append('B');
    },
    undo() {
      failIfBroken();
      editor.deleteLast(1);
    },
  };
  history.execute(new AppendCommand(editor, 'A'));
  history.execute(flaky);

  broken = true;
  assert.throws(() => history.undo(), /disk full/);
  assert.equal(history.canRedo, false);
  broken = false;
  history.undo();
  assert.equal(editor.text, 'A');

  broken = true;
  assert.throws(() => history.redo(), /disk full/);
  assert.equal(history.canRedo, true);
  broken = false;
  history.redo();
  assert.equal(editor.text, 'AB');
});

test('bug: "constructor" was found on Object.prototype and accepted as a menu item or a state', () => {
  assert.throws(() => makeBeverage('constructor'), UnknownMenuItemError);
  assert.throws(() => makeBeverage('espresso', ['toString']), UnknownMenuItemError);
  const order = new Order('o1');
  assert.throws(() => order.restore('constructor'), RangeError);
  assert.equal(order.state, 'NEW');
});

test('bug: failed outbox transaction left the order saved without its event', () => {
  const store = new OrderStore({
    faultInjector: (op) => {
      if (op === 'appendEvent') throw new Error('disk full');
    },
  });
  assert.throws(() => store.placeOrder({ id: 'o1', customerId: 'c', totalCents: 1 }));
  assert.equal(store.getOrder('o1'), undefined);
});

test('bug: a slow call from before the breaker opened closed it, or moved its timeout, when it finished', async () => {
  let now = 0;
  const breaker = new CircuitBreaker({ failureThreshold: 1, resetTimeoutMs: 100, now: () => now });
  const down = async () => { throw new Error('down'); };
  const slowSuccess = Promise.withResolvers();
  const slowFailure = Promise.withResolvers();
  const first = breaker.call(() => slowSuccess.promise);
  const second = breaker.call(() => slowFailure.promise);
  await assert.rejects(breaker.call(down), /down/); // OPEN at t=0

  now = 60;
  slowSuccess.resolve('late');
  assert.equal(await first, 'late');
  assert.equal(breaker.state, 'OPEN');

  slowFailure.reject(new Error('late failure'));
  await assert.rejects(second, /late failure/);
  now = 100; // 100 ms after the breaker opened
  assert.equal(await breaker.call(async () => 'ok'), 'ok');
});

test('bug: an old call that failed during the half-open trial ended the trial', async () => {
  let now = 0;
  const breaker = new CircuitBreaker({ failureThreshold: 1, resetTimeoutMs: 100, now: () => now });
  const old = Promise.withResolvers();
  const trial = Promise.withResolvers();
  const oldCall = breaker.call(() => old.promise);
  await assert.rejects(breaker.call(async () => { throw new Error('down'); }), /down/);
  now = 100;
  const trialCall = breaker.call(() => trial.promise);
  old.reject(new Error('late failure'));
  await assert.rejects(oldCall, /late failure/);
  assert.equal(breaker.state, 'HALF_OPEN');
  await assert.rejects(breaker.call(async () => 'second trial'), CircuitOpenError);
  trial.resolve('recovered');
  assert.equal(await trialCall, 'recovered');
  assert.equal(breaker.state, 'CLOSED');
});

test('bug: an empty x-request-id was kept, so the request had no id to trace it by', async () => {
  const gateway = new ApiGateway().route('/', 'any').register('any', (req) => ({ status: 200, body: req.headers['x-request-id'] }));
  const response = await gateway.handle({ path: '/', headers: { 'x-request-id': '' } });
  assert.deepEqual([response.headers['x-request-id'], response.body], ['req-1', 'req-1']);
});

test('bug: the gateway sent the error text of a failed service, host names and all, to the client', async () => {
  const gateway = new ApiGateway().route('/', 'orders').register('orders', () => {
    throw new Error('connect ECONNREFUSED orders-db.internal:5432');
  });
  const response = await gateway.handle({ path: '/' });
  assert.deepEqual([response.status, response.body], [502, 'service orders unavailable']);
});

test('bug: a service that answered with its own request id gave the response two ids', async () => {
  const gateway = new ApiGateway().route('/', 'any')
    .register('any', () => ({ status: 200, headers: { 'X-Request-Id': 'other' } }));
  assert.deepEqual((await gateway.handle({ path: '/' })).headers, { 'x-request-id': 'req-1' });
});
