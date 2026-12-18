/**
 * Graceful shutdown of the real process: `node src/index.js` on a free
 * port, a slow checkout in flight, then SIGTERM. Readiness goes false
 * first, the in-flight request still gets its 200, new connections are
 * refused once the listener closes, and the process exits 0.
 *
 * Author: Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { fileURLToPath } from 'node:url';
import { it } from 'node:test';

const INDEX = fileURLToPath(new URL('../../src/index.js', import.meta.url));

function boot(env) {
  const child = spawn(process.execPath, [INDEX], { env: { ...process.env, PORT: '0', LOG: '0', ...env }, stdio: ['ignore', 'pipe', 'pipe'] });
  const lines = [];
  let buf = '';
  let onLine = null;
  child.stdout.setEncoding('utf8');
  child.stdout.on('data', (d) => {
    buf += d;
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const l = JSON.parse(buf.slice(0, i));
      buf = buf.slice(i + 1);
      lines.push(l);
      onLine?.(l);
    }
  });
  let exited = null;
  child.on('exit', (code, signal) => {
    exited = { code, signal };
  });
  const waitFor = (msg) => new Promise((resolve, reject) => {
    const hit = lines.find((l) => l.msg === msg);
    if (hit) return resolve(hit);
    if (exited) return reject(new Error(`process exited (${JSON.stringify(exited)}) before logging ${msg}`));
    child.once('exit', (code, signal) => setImmediate(() => reject(new Error(`process exited (code ${code}, signal ${signal}) before logging ${msg}`))));
    const prev = onLine;
    onLine = (l) => {
      prev?.(l);
      if (l.msg === msg) resolve(l);
    };
  });
  return { child, lines, waitFor };
}

it('SIGTERM: readiness false, in-flight checkout finishes, then exit 0', { timeout: 20_000 }, async () => {
  const { child, lines, waitFor } = boot({ PRESTOP_MS: '400', PAYMENT_MS: '1200' });
  const { url } = await waitFor('listening');
  const post = (path, body, session) => fetch(url + path, {
    method: 'POST', headers: { 'content-type': 'application/json', ...(session ? { authorization: `Bearer ${session}` } : {}) }, body: JSON.stringify(body ?? {}),
  });
  const s = (await (await post('/login', { user: 'ann' })).json()).session;
  assert.equal((await post('/cart/items', { sku: 'sku-1' }, s)).status, 200);

  const checkout = post('/checkout', {}, s); // takes 1.2 s
  await new Promise((resolve) => setTimeout(resolve, 150));
  child.kill('SIGTERM');
  await waitFor('sigterm: readiness false, still serving');

  const ready = await fetch(url + '/ready', { headers: { connection: 'close' } });
  assert.equal(ready.status, 503, 'readiness goes false first');
  assert.equal(ready.headers.get('connection'), 'close');
  assert.equal((await fetch(url + '/health', { headers: { connection: 'close' } })).status, 200, 'still serving during preStop');

  await waitFor('stopped accepting connections');
  await assert.rejects(fetch(url + '/health', { headers: { connection: 'close' } }), 'new connections are refused after the listener closes');

  const done = await checkout;
  assert.equal(done.status, 200);
  assert.deepEqual((await done.json()).ordered, ['sku-1']);

  const [code] = await once(child, 'exit');
  assert.equal(code, 0);
  const msgs = lines.map((l) => l.msg);
  assert.deepEqual(msgs.filter((m) => ['signal', 'sigterm: readiness false, still serving', 'stopped accepting connections', 'drained, exiting', 'exit'].includes(m)),
    ['signal', 'sigterm: readiness false, still serving', 'stopped accepting connections', 'drained, exiting', 'exit']);
  assert.equal(lines.find((l) => l.msg === 'drained, exiting').cutInFlight, 0);
  assert.equal(lines.find((l) => l.msg === 'stopped accepting connections').inflight >= 1, true);
});

it('a second SIGTERM during the drain exits at once with code 1', { timeout: 20_000 }, async () => {
  const { child, waitFor } = boot({ PRESTOP_MS: '5000' });
  await waitFor('listening');
  child.kill('SIGTERM');
  await waitFor('sigterm: readiness false, still serving');
  child.kill('SIGTERM');
  const [code] = await once(child, 'exit');
  assert.equal(code, 1);
});
