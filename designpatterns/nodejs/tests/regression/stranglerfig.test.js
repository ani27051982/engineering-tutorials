// Regression: fixtures/regression/stranglerfig.json
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ERROR, loadFixture } from '../helpers/fixtures.js';
import { StranglerRouter } from '../../microservices/stranglerfig/strangler-router.js';

for (const c of loadFixture('stranglerfig').cases) {
  test(`strangler fig: ${c.name}`, async () => {
    let modernCalls = 0;
    const legacy = ({ path }) => ({ status: 200, body: `ok:${path}` });
    const modern = ({ path }) => {
      modernCalls += 1;
      if (c.modern_fails.includes(path)) return { status: 500, body: 'boom' };
      if (c.modern_differs.includes(path)) return { status: 200, body: `ok:${path}:v2` };
      return { status: 200, body: `ok:${path}` };
    };
    const router = new StranglerRouter(legacy, modern);
    const actual = [];
    for (const [op, ...args] of c.ops) {
      try {
        switch (op) {
          case 'shadow':
          case 'migrate':
          case 'rollback':
            router[op](args[0]);
            actual.push(null);
            break;
          case 'route':
            actual.push(router.route(args[0]));
            break;
          case 'handle': {
            const response = await router.handle({ method: args[0], path: args[1], headers: {} });
            actual.push(`${response.status}:${response.body}`);
            break;
          }
          case 'mismatches':
            actual.push(router.mismatches());
            break;
          case 'routes':
            actual.push(router.routes());
            break;
          case 'modern_calls':
            actual.push(modernCalls);
            break;
          default:
            throw new Error(`unknown op ${op}`);
        }
      } catch (err) {
        if (err.message.startsWith('unknown op')) throw err;
        actual.push(ERROR);
      }
    }
    assert.deepEqual(actual, c.expected);
  });
}
