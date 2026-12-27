/**
 * Consumer-driven contract tests: every provider's real answers must hold
 * the fields the BFFs read (provider verification), and the checker must
 * catch a removed or retyped field while allowing new ones.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { CONTRACTS, checkContract } from '../../src/contracts.js';
import { OPS, createServices, validateArgs } from '../../src/services.js';
import { DATA } from '../helpers.js';

const SAMPLE_ARGS = {
  'catalog.list': { offset: 0, limit: 5 },
  'catalog.getMany': { ids: ['p0001', 'p0500'] },
  'pricing.getMany': { ids: ['p0001', 'p0500'] },
  'pricing.set': { productId: 'p0001', amountCents: 999 },
  'reviews.summaries': { ids: ['p0001', 'p0500'] },
  'reviews.list': { productId: 'p0001', limit: 5 },
  'reviews.add': { productId: 'p0001', userId: 'ana', stars: 4, text: 'ok', idempotencyKey: 'k' },
  'recommendations.forUser': { userId: 'ana', limit: 5 },
  'recommendations.similar': { productId: 'p0001', limit: 5 },
};

describe('provider verification', () => {
  it('there is a contract for every operation the BFFs call', () => {
    const ops = Object.entries(OPS).flatMap(([s, o]) => Object.keys(o).map((op) => `${s}.${op}`)).sort();
    assert.deepEqual(Object.keys(CONTRACTS).sort(), ops);
  });

  for (const name of Object.keys(CONTRACTS)) {
    it(`${name}: the real provider honours the consumer contract`, () => {
      const services = createServices(DATA);
      const [service, op] = name.split('.');
      const body = JSON.parse(JSON.stringify(services[service].handle(op, SAMPLE_ARGS[name])));
      assert.deepEqual(checkContract(name, body), []);
    });
  }
});

describe('the contract follows what the BFFs read', () => {
  it('a review title that is renamed breaks the contract (the web page shows it)', () => {
    const body = JSON.parse(JSON.stringify(createServices(DATA).reviews.handle('list', { productId: 'p0001', limit: 1 })));
    body.items[0].headline = body.items[0].title;
    delete body.items[0].title;
    assert.deepEqual(checkContract('reviews.list', body), ['items[0].title is missing']);
  });

  it('recommendations may drop the model name, no BFF reads it', () => {
    assert.deepEqual(checkContract('recommendations.similar', { ids: ['p0001'] }), []);
  });
});

describe('checkContract', () => {
  it('reports a renamed field, a retyped field and a missing array', () => {
    assert.deepEqual(checkContract('pricing.getMany', { items: [{ productId: 'p1', currency: 'USD', priceCents: 1, listCents: 1, version: 1 }] }), ['items[0].amountCents is missing']);
    assert.deepEqual(checkContract('reviews.list', { items: [], total: '7', version: 1 }), ['total should be number, got string']);
    assert.deepEqual(checkContract('recommendations.similar', { model: 'x' }), ['ids should be an array']);
  });

  it('allows extra fields (tolerant reader) and stops after 5 problems', () => {
    assert.deepEqual(checkContract('recommendations.forUser', { ids: ['a'], model: 'm', explanation: 'new field' }), []);
    assert.equal(checkContract('catalog.getMany', { items: [{}, {}, {}] }).length, 5);
  });

  it('services validate arguments', () => {
    assert.throws(() => validateArgs('catalog', 'list', { offset: -1, limit: 2 }), /non-negative/);
    assert.throws(() => validateArgs('pricing', 'getMany', { ids: Array.from({ length: 101 }, (_, i) => `p${i}`) }), /at most 100/);
    assert.throws(() => validateArgs('pricing', 'nope', {}), /unknown operation/);
    assert.deepEqual(validateArgs('catalog', 'list', { offset: 0, limit: 2, extra: 1 }), { offset: 0, limit: 2 });
  });
});
