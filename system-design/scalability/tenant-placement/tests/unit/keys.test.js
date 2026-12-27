/** @author Animesh Kumar Dubey */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { CALL_AGE, checkCall, checkCommand, checkLogin, secrets, signCall, signCommand, signLogin } from '../../src/keys.js';
import { refused } from '../helpers.js';

const claims = { sub: 'acme', aud: 'customer', exp: 1000 };
const bearer = (key, c) => `Bearer ${signLogin(key, c)}`;

describe('logins', () => {
  it('a good one tells who it is', () => {
    assert.equal(checkLogin('k', bearer('k', claims), { aud: 'customer', now: 999 }).sub, 'acme');
  });

  for (const [what, header, code] of [
    ['no login', undefined, 'login'], ['not a bearer token', 'Basic abc', 'login'], ['without a signature', 'Bearer abc', 'login'], ['signed with another key', bearer('other', claims), 'login'],
    ['for the other door', bearer('k', { ...claims, aud: 'admin' }), 'login'], ['that has ended', bearer('k', { ...claims, exp: 500 }), 'login_expired'], ['that never ends', bearer('k', { sub: 'acme', aud: 'customer' }), 'login_expired'],
  ]) {
    it(`${what} is refused`, () => refused(code, () => checkLogin('k', header, { aud: 'customer', now: 500 })));
  }

  it('every changed character of the payload or of the signature is noticed', async () => {
    const good = bearer('k', claims);
    for (let i = 7; i < good.length; i++) {
      if (good[i] === '.') continue;
      // The last character holds four bits that decode to nothing; one changed far enough always matters.
      const changed = good.slice(0, i) + (good[i] === 'A' ? 'Q' : 'A') + good.slice(i + 1);
      await refused('login', () => checkLogin('k', changed, { aud: 'customer', now: 500 }));
    }
  });
});

const call = { server: 's1', time: 5000, deadline: 7000, requestId: 'r', tenant: 'acme', unit: 'acme', epoch: 3, method: 'POST', path: '/invoices', query: '', body: '{}', idempotencyKey: 'k1' };

describe('calls between our own parts', () => {
  it('a signed call is accepted by its server, for some seconds', async () => {
    const signed = signCall('k', call);
    checkCall('k', signed, { server: 's1', now: 5000 });
    checkCall('k', signed, { server: 's1', now: 5000 + CALL_AGE });
    await refused('unsigned', () => checkCall('k', signed, { server: 's1', now: 5001 + CALL_AGE }));
    await refused('unsigned', () => checkCall('k', signed, { server: 's1', now: 4999 - CALL_AGE }));
    await refused('unsigned', () => checkCall('k', signed, { server: 's2', now: 5000 }));
    await refused('unsigned', () => checkCall('other', signed, { server: 's1', now: 5000 }));
    await refused('unsigned', () => checkCall('k', call, { server: 's1', now: 5000 }));
  });

  it('every field is part of the signature', async () => {
    const signed = signCall('k', call);
    for (const field of Object.keys(call)) await refused('unsigned', () => checkCall('k', { ...signed, [field]: field === 'server' ? 's2' : 'changed' }, { server: 's1', now: 5000 }));
    // Text that moves from one field into the next must not give the same signature.
    await refused('unsigned', () => checkCall('k', { ...signed, tenant: 'acm', unit: 'eacme' }, { server: 's1', now: 5000 }));
  });

  it('a command needs the key of the mover, its server and its arguments', async () => {
    const signed = signCommand('k', { server: 's1', time: 5000, name: 'fence', args: { unit: 'acme' } });
    checkCommand('k', signed, { server: 's1', now: 5000 });
    for (const [bad, me] of [[{ ...signed, args: { unit: 'bolt' } }, 's1'], [{ ...signed, name: 'open' }, 's1'], [signed, 's2'], [{ ...signed, signature: undefined }, 's1']]) {
      await refused('unsigned', () => checkCommand('k', bad, { server: me, now: 5000 }));
    }
    await refused('unsigned', () => checkCommand('k', signed, { server: 's1', now: 50_000 }));
  });
});

it('secrets come from the environment, and are random otherwise', () => {
  const [a, b] = [secrets({ HOP_KEY: 'given' }), secrets()];
  assert.equal(a.hop, 'given');
  assert.equal(new Set([...Object.values(a), ...Object.values(b)]).size, 8);
  assert.ok(b.hop.length >= 43);
  assert.ok(secrets({ LOGIN_KEY: '' }).login.length >= 43, 'an empty variable is not a key');
});
