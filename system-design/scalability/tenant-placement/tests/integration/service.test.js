/**
 * The service over real HTTP on loopback ports.
 *
 * @author Animesh Kumar Dubey
 */
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, readFile, stat } from 'node:fs/promises';
import { connect } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, describe, it } from 'node:test';
import { pathToFileURL } from 'node:url';
import { main, seed } from '../../src/index.js';
import { signLogin } from '../../src/keys.js';
import { httpLoad } from '../../scripts/http-load.js';
import { TEST_KEYS, service, until } from '../helpers.js';

const invoice = (customer, cents = 100, branch = 'berlin') => ({ branch, customer, cents });

describe('customers over HTTP', () => {
  let s;
  before(async () => {
    s = await service();
    seed(s.platform);
    await s.gateway.router.refresh();
  });
  after(() => s.close());

  it('write, read, list, sum up, move and cancel', async () => {
    const made = await s.ask('acme', 'POST', '/invoices', { body: invoice('Mia', 700), key: 'a1', headers: { 'x-request-id': 'my-id' } });
    assert.deepEqual([made.status, made.body.id, made.headers.get('x-request-id'), made.headers.get('cache-control')], [201, 'berlin-1', 'my-id', 'no-store']);
    assert.equal((await s.ask('acme', 'POST', '/invoices', { body: invoice('Mia', 700), key: 'a1' })).status, 200);
    assert.equal((await s.ask('acme', 'GET', '/invoices/berlin-1')).body.cents, 700);
    assert.equal((await s.ask('acme', 'GET', '/invoices?branch=berlin&limit=5')).body.invoices.length, 1);
    assert.equal((await s.ask('acme', 'POST', '/invoices/berlin-1/move', { body: { branch: 'rome' } })).body.id, 'rome-1');
    assert.equal((await s.ask('acme', 'POST', '/invoices/rome-1/cancel')).body.state, 'cancelled');
    assert.deepEqual((await s.ask('acme', 'GET', '/totals')).body, { invoices: 0, cents: 0 });
  });

  it('nobody reads or changes what belongs to somebody else, whatever they send', async () => {
    await s.ask('acme', 'POST', '/invoices', { body: invoice('secret of acme', 99_999, 'oslo') });
    await s.ask('bolt', 'POST', '/invoices', { body: invoice('of bolt', 5, 'oslo') }); // on the same server
    const claims = { 'x-tenant': 'acme', 'x-tenant-id': 'acme', 'x-forwarded-user': 'acme', host: 'acme.example' };
    const paths = ['/totals', '/reports/largest', '/invoices', '/invoices?tenant=acme', '/invoices/oslo-1', '/totals?unit=acme'];
    for (const path of paths) {
      const { text } = await s.ask('bolt', 'GET', path, { headers: claims });
      assert.ok(!text.includes('secret') && !text.includes('99999'), path);
    }
    assert.equal((await s.ask('bolt', 'POST', '/invoices/oslo-2/cancel')).status, 409);
    assert.equal((await s.ask('bolt', 'POST', '/invoices', { body: { ...invoice('x'), tenant: 'acme' } })).status, 400);
    assert.equal((await s.ask('acme', 'GET', '/invoices/oslo-1')).body.state, 'open');
  });

  it('logins: none, of the other door, signed by somebody else', async () => {
    const status = async (token, url = s.url) => (await s.http(url, token, 'GET', url === s.url ? '/totals' : '/admin/placement')).status;
    assert.equal(await status(undefined), 401);
    assert.equal(await status(s.platform.adminLogin('oscar', 'operator')), 401);
    assert.equal(await status(signLogin('other key', { sub: 'acme', aud: 'customer', exp: Date.now() + 1e6 })), 401);
    assert.equal(await status(s.platform.login('acme'), s.adminUrl), 401);
  });

  it('too much body is refused before it has arrived, and only after the login was checked', async () => {
    assert.equal((await s.ask('acme', 'POST', '/invoices', { body: 'x'.repeat(20_000) })).status, 413);
    assert.equal((await s.http(s.url, undefined, 'POST', '/invoices', { body: 'x'.repeat(20_000) })).status, 401);
    // Announced, but never sent: the answer comes anyway, and the connection is closed.
    const socket = connect(Number(new URL(s.url).port), '127.0.0.1');
    socket.write('POST /invoices HTTP/1.1\r\nhost: x\r\ncontent-length: 1000000\r\n\r\nabc');
    let answer = '';
    for await (const chunk of socket.setEncoding('utf8')) answer += chunk;
    assert.match(answer, /^HTTP\/1\.1 401 /);
  });

  it('an odd target is an answer and no crash, and a body that trickles in ends with the time of the request', async () => {
    const raw = async (text, port = Number(new URL(s.url).port)) => {
      const socket = connect(port, '127.0.0.1');
      socket.write(text);
      let answer = '';
      for await (const chunk of socket.setEncoding('utf8')) answer += chunk;
      return answer;
    };
    const auth = `authorization: Bearer ${s.platform.login('acme')}`;
    for (const target of ['//', '/%', '//[', '/?', '*']) assert.match(await raw(`GET ${target} HTTP/1.1\r\nhost: x\r\n${auth}\r\nconnection: close\r\n\r\n`), /^HTTP\/1\.1 404 /, target);
    const { timeoutMs } = s.gateway;
    s.gateway.timeoutMs = 50;
    try {
      assert.match(await raw(`POST /invoices HTTP/1.1\r\nhost: x\r\n${auth}\r\ncontent-length: 50\r\n\r\n{`), /^HTTP\/1\.1 408 [^]*connection: close/);
    } finally {
      s.gateway.timeoutMs = timeoutMs;
    }
    assert.equal((await s.http(s.url, undefined, 'GET', '/health')).status, 200);
  });

  it('a client that hangs up in the middle of its body is not counted as our error', async () => {
    const bucket = () => s.gateway.limiter.buckets.get('acme');
    const before = bucket();
    const socket = connect(Number(new URL(s.url).port), '127.0.0.1');
    socket.write(`POST /invoices HTTP/1.1\r\nhost: x\r\nx-request-id: hangs-up\r\nauthorization: Bearer ${s.platform.login('acme')}\r\ncontent-length: 50\r\n\r\n{`);
    await until('its token is taken, and the body is being read', () => bucket() !== before);
    socket.destroy();
    const line = () => s.lines.find((l) => l.msg === 'request' && l.requestId === 'hangs-up');
    await until('the log line', line);
    assert.deepEqual([line().status, line().reason], [400, 'aborted']);
  });

  it('the inner doors serve nobody without a signature', async () => {
    const port = s.platform.net.ports.get('s1');
    const post = (path, body) => fetch(`http://127.0.0.1:${port}${path}`, { method: 'POST', body: JSON.stringify(body) }).then((r) => r.json());
    assert.equal((await post('/serve', { tenant: 'acme', unit: 'acme', epoch: 1, method: 'GET', path: '/totals', server: 's1', time: Date.now() })).body.error, 'unsigned');
    assert.equal((await post('/control', { name: 'leave', server: 's1', time: Date.now(), args: { unit: 'acme' } })).body.error, 'unsigned');
    await assert.rejects(fetch(`http://127.0.0.1:${port}/serve`, { method: 'POST', body: 'no json' }));
  });

  it('health and metrics tell what is going on, logs hold no login', async () => {
    assert.deepEqual((await s.http(s.url, undefined, 'GET', '/health')).body, { status: 'ok', mapVersion: s.gateway.router.map.version, planner: 'on' });
    const { text, headers } = await s.http(s.url, undefined, 'GET', '/metrics');
    assert.match(headers.get('content-type'), /version=0\.0\.4/);
    for (const line of [/gateway_requests_total\{server="s1",status="201",reason="none"\} \d/, /server_booked_share\{server="s1",kind="shared",resource="cpu"\} 0\.26/, /tenant_booked_cores\{tenant="acme",unit="acme",server="s1"\} 2/, /moves\{state="done"\} 0/, /router_events_total\{event="redirects"\} 0/, /server_refused_total\{server="s1",reason="tenant_busy"\} 0/, /server_up\{server="s4"\} 1/, /router_map_version\{router="1"\} \d/]) assert.match(text, line);
    assert.ok(s.lines.some((l) => l.msg === 'request' && l.tenant === 'acme' && l.server === 's1' && l.status === 201));
    assert.ok(!JSON.stringify(s.lines).includes(s.platform.login('acme').split('.')[1].slice(0, 20)));
  });

  it('operators move a customer by hand, over HTTP, and see it', async () => {
    const before = (await s.ask('bolt', 'GET', '/totals')).body;
    const moved = await s.operate('operator', 'POST', '/admin/moves', { body: { unit: 'bolt', to: 's3', copy: 's2' } });
    assert.deepEqual([moved.status, moved.body.outcome], [200, 'done']);
    assert.deepEqual((await s.ask('bolt', 'GET', '/totals')).body, before);
    assert.equal((await s.operate('viewer', 'GET', '/admin/placement')).body.units.bolt.server, 's3');
    assert.equal((await s.operate('viewer', 'POST', '/admin/moves', { body: {} })).status, 403);
    assert.equal((await s.operate('operator', 'POST', '/admin/moves', { body: 'x'.repeat(20_000) })).status, 413);
  });

  it('a server that is killed: 503 for its customers, nothing for the others, and nothing is lost', async () => {
    const before = (await s.ask('corner', 'POST', '/invoices', { body: invoice('kept') })).status;
    assert.equal(before, 201);
    assert.equal((await s.operate('operator', 'POST', '/admin/servers/s2/kill')).body.state, 'down');
    const down = await s.ask('corner', 'GET', '/totals');
    assert.deepEqual([down.status, down.body.error, down.headers.get('retry-after')], [503, 'server_down', '1']);
    assert.equal((await s.ask('acme', 'GET', '/totals')).status, 200);
    assert.equal((await s.operate('operator', 'POST', '/admin/servers/s2/restart')).body.state, 'up');
    assert.equal((await s.ask('corner', 'GET', '/totals')).body.invoices, 1);
  });

  it('a restart of a server that runs changes nothing: no second door that nobody closes', async () => {
    const port = s.platform.net.ports.get('s1');
    assert.equal((await s.operate('operator', 'POST', '/admin/servers/s1/restart')).body.state, 'up');
    assert.equal(s.platform.net.ports.get('s1'), port);
  });
});

it('a short run under load, with moves and a killed server in the middle', async () => {
  const r = await httpLoad({ customers: 6, clients: 2, requests: 1200, seed: 7 });
  assert.deepEqual(r.problems, []);
  assert.equal(r.movesUnderLoad, 2);
  assert.ok(r.acknowledged > 100 && r.sentAgain > 0, 'somebody met the dead server');
});

describe('the program', () => {
  it('writes the addresses and logins into a file that only its owner can read', async () => {
    const dir = await mkdtemp(join(tmpdir(), 'tenant-placement-'));
    const s = await main({ port: 0, dir: pathToFileURL(`${dir}/run/`), write: () => {} });
    try {
      const file = join(dir, 'run', 'env');
      assert.equal((await stat(file)).mode & 0o777, 0o600);
      const env = Object.fromEntries((await readFile(file, 'utf8')).trim().split('\n').map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]));
      assert.equal(env.SERVER_PID, String(process.pid));
      const res = await fetch(`${env.SHOP}/totals`, { headers: { authorization: `Bearer ${env.ACME}` } });
      assert.deepEqual(await res.json(), { invoices: 0, cents: 0 });
      const placement = await fetch(`${env.ADMIN}/admin/placement`, { headers: { authorization: `Bearer ${env.VIEWER}` } });
      assert.equal((await placement.json()).servers.length, 4);
    } finally {
      await s.close();
    }
  });

  it('starts from the command line, and ends on SIGTERM', async () => {
    const child = spawn(process.execPath, [new URL('../../src/index.js', import.meta.url).pathname], { env: { ...process.env, PORT: '0', HOP_KEY: TEST_KEYS.hop }, stdio: ['ignore', 'pipe', 'inherit'] });
    let out = '';
    child.stdout.setEncoding('utf8').on('data', (d) => (out += d));
    const ended = once(child, 'exit');
    let env = '';
    await until('the addresses of this process', async () => {
      env = await readFile(new URL('../../.run/env', import.meta.url), 'utf8').catch(() => '');
      return env.includes(`SERVER_PID=${child.pid}\n`) && env.includes('OPERATOR=');
    });
    // It answers only when everything that comes before the first request is done, the handler of the signal as well.
    assert.equal((await fetch(`${/^SHOP=(.+)$/m.exec(env)[1]}/health`)).status, 200);
    assert.equal(out.split('server started').length - 1, 4);
    child.kill('SIGTERM');
    assert.deepEqual(await ended, [0, null], 'it ends by itself, and not by the signal');
  });
});
