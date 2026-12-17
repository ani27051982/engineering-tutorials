// Regression: fixtures/regression/sidecar.json
//
// The fake app answers each request step's `app_statuses` in order (past the
// end it repeats the last one; an empty list means 200) and records the
// authorization header and request id it saw.
//
// Author: Animesh Kumar Dubey
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { Sidecar, SidecarConfig } from '../../microservices/sidecar/sidecar.js';

const config = (c) => new SidecarConfig({ authToken: c.auth_token, retryIdempotent: c.retry_idempotent });

for (const c of loadFixture('sidecar').cases) {
  test(`sidecar: ${c.name}`, async () => {
    let script = [];
    let calls = [];
    const app = (request) => {
      calls.push({ auth: request.headers.authorization ?? '', id: request.headers['x-request-id'] });
      const status = script.length === 0 ? 200 : script[Math.min(calls.length - 1, script.length - 1)];
      return { status, body: `${request.method} ${request.path}` };
    };
    const sidecar = new Sidecar(app, config(c.config));
    const results = [];
    for (const step of c.steps) {
      if (step.op === 'reconfigure') {
        sidecar.reconfigure(config(step));
        results.push(null);
        continue;
      }
      script = step.app_statuses;
      calls = [];
      const headers = step.request_id ? { 'x-request-id': step.request_id } : {};
      const response = await sidecar.handle({ method: step.method, path: step.path, headers });
      const last = calls.at(-1);
      assert.equal(response.headers['x-request-id'], last.id, 'the response carries the id the app saw');
      results.push({ status: response.status, attempts: calls.length, request_id: last.id, auth_seen: last.auth });
    }
    assert.deepEqual(
      { results, log: sidecar.log(), metrics: sidecar.metrics() },
      c.expected,
    );
  });
}
