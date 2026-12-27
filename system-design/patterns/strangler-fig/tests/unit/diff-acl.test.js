/**
 * The diff engine behind shadow traffic, and the anti-corruption layer
 * that translates the monolith's tables into the new domain model.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  AclError, customerToDomain, customerToLegacy, formatLegacyTs, formatMoney, mappings, orderToDomain, orderToLegacy, parseLegacyTs, parseLines, parseMoney, parseMoneyFloat,
} from '../../src/acl.js';
import { DEFAULT_RULES, NO_RULES, canonical, compareResponses, diffJson, pathMatches } from '../../src/diff.js';

describe('pathMatches', () => {
  it('matches exact paths, one segment with * and any depth with **', () => {
    assert.ok(pathMatches('generatedAt', 'generatedAt'));
    assert.ok(pathMatches('lines.*.sku', 'lines.3.sku'));
    assert.ok(!pathMatches('lines.*.sku', 'lines.3.qty'));
    assert.ok(pathMatches('**.traceId', 'a.b.c.traceId'));
    assert.ok(pathMatches('**.traceId', 'traceId'));
    assert.ok(!pathMatches('a.*', 'a.b.c'));
  });
});

describe('diffJson', () => {
  const legacy = { id: 'o-1', createdAt: '2026-12-11T20:56:45.000Z', generatedAt: 'x', lines: [{ sku: 'SKU-2', qty: 1 }, { sku: 'SKU-1', qty: 2 }], totalCents: 100 };
  const fresh = { id: 'o-1', createdAt: '2026-12-11T20:56:45Z', generatedAt: 'y', lines: [{ sku: 'SKU-1', qty: 2 }, { sku: 'SKU-2', qty: 1 }], totalCents: 100 };
  it('a naive diff sees noise everywhere', () => {
    const paths = diffJson(legacy, fresh, NO_RULES).map((d) => d.path);
    assert.ok(paths.includes('generatedAt') && paths.includes('createdAt') && paths.includes('lines.0.sku'));
  });
  it('the rules ignore noise, compare instants and match lines by sku', () => {
    assert.deepEqual(diffJson(legacy, fresh, DEFAULT_RULES.orders_get), []);
  });
  it('a real difference is still found, with its path', () => {
    const d = diffJson(legacy, { ...fresh, totalCents: 99 }, DEFAULT_RULES.orders_get);
    assert.deepEqual(d, [{ path: 'totalCents', legacy: 100, new: 99 }]);
    const lines = diffJson(legacy, { ...fresh, lines: [{ sku: 'SKU-1', qty: 2 }] }, DEFAULT_RULES.orders_get);
    assert.equal(lines[0].path, 'lines.length');
  });
  it('missing and extra fields are differences unless ignored', () => {
    assert.deepEqual(diffJson({ a: 1 }, { a: 1, b: 2 }).map((x) => x.path), ['b']);
    assert.deepEqual(diffJson({ a: 1, servedBy: 'legacy' }, { a: 1 }, DEFAULT_RULES.customers_get), []);
  });
  it('canonical sorts object keys', () => {
    assert.equal(canonical({ b: 1, a: [2, { d: 1, c: 2 }] }), '{"a":[2,{"c":2,"d":1}],"b":1}');
  });
  it('compareResponses reports a status mismatch without comparing bodies', () => {
    const r = compareResponses({ status: 200, body: { a: 1 } }, { status: 500, body: { error: 'x' } });
    assert.deepEqual([r.match, r.kind, r.diffs[0].path], [false, 'status', '$status']);
    assert.equal(compareResponses({ status: 404, body: { e: 1 } }, { status: 404, body: { e: 1 } }).kind, 'match');
  });
});

describe('ACL: money, time, lines', () => {
  it('parses legacy amounts exactly', () => {
    assert.equal(parseMoney('4.35'), 435);
    assert.equal(parseMoney('133.95'), 13395);
    assert.equal(parseMoney('7'), 700);
    assert.equal(parseMoney('0.5'), 50);
    assert.throws(() => parseMoney('1,00'), AclError);
    assert.throws(() => parseMoney('-3.00'), AclError);
    assert.equal(formatMoney(13395), '133.95');
    assert.equal(formatMoney(700), '7.00');
  });
  it('the float parser loses a cent on some amounts (the bug the shadow diff found)', () => {
    assert.equal(parseMoneyFloat('4.35'), 434);
    assert.equal(parseMoneyFloat('133.95'), 13394);
    assert.equal(parseMoneyFloat('2.50'), 250, 'and not on others, which is why it slipped through');
  });
  it('legacy timestamps are local time at UTC-6, the domain uses UTC', () => {
    assert.equal(parseLegacyTs('20261211145645'), '2026-12-11T20:56:45Z');
    assert.equal(parseLegacyTs('20261231200000'), '2027-01-01T02:00:00Z', 'crosses a year boundary');
    assert.equal(formatLegacyTs('2027-01-01T02:00:00Z'), '20261231200000');
    assert.throws(() => parseLegacyTs('2026-12-11'), AclError);
  });
  it('a date that does not exist is refused, not moved to another day', () => {
    for (const ts of ['20260230000000', '20261301000000', '20261201250000']) assert.throws(() => parseLegacyTs(ts), AclError, ts);
    assert.equal(parseLegacyTs('20280229120000'), '2028-02-29T18:00:00Z', 'a leap day exists');
  });
  it('parses the packed LINES column', () => {
    assert.deepEqual(parseLines('SKU-1*2@4.35;SKU-9*1@10'), [{ sku: 'SKU-1', qty: 2, priceCents: 435 }, { sku: 'SKU-9', qty: 1, priceCents: 1000 }]);
    assert.throws(() => parseLines('SKU-1x2'), AclError);
  });
});

describe('ACL: records', () => {
  const row = { ORD_NO: '0000007', CUST_NO: '00122', TENANT_CD: 'ACME', ORD_STAT: 'H', CURR_CD: 'USD', TOT_AMT: '530.54', LINES: 'SKU-412*3@158.49;SKU-380*2@17.49;SKU-407*1@20.09', CRT_TS: '20261211145645' };
  it('translates an order both ways without loss', () => {
    const d = orderToDomain(row);
    assert.deepEqual([d.id, d.customerId, d.tenant, d.status, d.totalCents, d.createdAt], ['o-0000007', 'c-00122', 'acme', 'on_hold', 53054, '2026-12-11T20:56:45Z']);
    assert.deepEqual(orderToLegacy(d), row);
  });
  it('an unknown status code is an AclError (a poison row), not a silent default', () => {
    assert.throws(() => orderToDomain({ ...row, ORD_STAT: 'Q' }), AclError);
    assert.throws(() => orderToLegacy({ ...orderToDomain(row), status: 'lost' }), AclError);
  });
  it('a missing text column is an AclError too', () => {
    assert.throws(() => orderToDomain({ ...row, TENANT_CD: null }), AclError);
    assert.throws(() => orderToDomain({ ...row, CUST_NO: undefined }), AclError);
  });
  it('translates a customer both ways', () => {
    const c = { CUST_NO: '00042', TENANT_CD: 'INITECH', NM_FIRST: 'Ana', NM_LAST: 'Silva', EMAIL_ADDR: 'ana@initech.example', STAT_CD: 'S', UPD_TS: '20261201083000' };
    const d = customerToDomain(c);
    assert.deepEqual([d.id, d.tenant, d.status, d.email], ['c-00042', 'initech', 'suspended', 'ana@initech.example']);
    assert.deepEqual(customerToLegacy(d), c);
  });
  it('mappings cover both directions, keyed by table', () => {
    const m = mappings();
    assert.deepEqual(Object.keys(m).sort(), ['CUST_MST', 'ORD_HDR', 'customers', 'orders']);
    assert.equal(m.ORD_HDR.target, 'orders');
    assert.equal(m.ORD_HDR.key('0000007'), 'o-0000007');
    assert.equal(m.orders.target, 'ORD_HDR');
    assert.equal(m.orders.key('o-0000007'), '0000007');
  });
});
