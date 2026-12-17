// Regression: fixtures/regression/apigateway.json
// Checked twice: on the route table directly, and through the gateway
// (where each service handler answers with its own name).
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { RouteTable, ApiGateway } from '../../microservices/apigateway/api-gateway.js';

for (const c of loadFixture('apigateway').cases) {
  test(`api gateway routing: ${c.name}`, () => {
    const table = new RouteTable();
    for (const [prefix, service] of c.routes) table.add(prefix, service);
    for (const r of c.requests) {
      assert.equal(table.match(r.path) ?? '404', r.expected, r.path);
    }
  });

  test(`api gateway end to end: ${c.name}`, async () => {
    const gateway = new ApiGateway();
    for (const [prefix, service] of c.routes) {
      gateway.route(prefix, service).register(service, () => ({ status: 200, body: service }));
    }
    for (const r of c.requests) {
      const res = await gateway.handle({ path: r.path });
      assert.equal(res.status === 404 ? '404' : res.body, r.expected, r.path);
    }
  });
}
