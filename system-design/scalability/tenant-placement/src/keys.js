/**
 * Signatures: the login of a customer, the login of an operator, the call from the router to a server, and the command
 * of the mover to a server. Each has a key of its own and says for whom it is, so none can be used in place of another.
 * @module keys
 *
 * @author Animesh Kumar Dubey
 */

import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { Refused } from './errors.js';

const mac = (key, text) => createHmac('sha256', key).update(text).digest('base64url');

/** Compares without telling, by its duration, how much was right. */
function same(a, b) {
  const [x, y] = [Buffer.from(a), Buffer.from(b)];
  return x.length === y.length && timingSafeEqual(x, y);
}

/**
 * The secrets of one installation. What is not given in the environment is random and ends with the process. An empty
 * variable (`LOGIN_KEY=`) is not given: anybody can sign with an empty key.
 * @param {Record<string, string|undefined>} [env]
 */
export function secrets(env = {}) {
  const key = (name) => env[name] || randomBytes(32).toString('base64url');
  return { login: key('LOGIN_KEY'), admin: key('ADMIN_KEY'), hop: key('HOP_KEY'), control: key('CONTROL_KEY') };
}

/**
 * A signed login token: `payload.signature`.
 * @param {string} key @param {{sub: string, aud: string, exp: number, role?: string}} claims `exp` in ms
 */
export function signLogin(key, claims) {
  const payload = Buffer.from(JSON.stringify(claims)).toString('base64url');
  return `${payload}.${mac(key, payload)}`;
}

/**
 * Checks a token and returns its claims.
 * @param {string} key @param {string|undefined} header the Authorization header
 * @param {{aud: string, now: number}} expected
 */
export function checkLogin(key, header, { aud, now }) {
  const [, payload, signature] = /^Bearer ([\w-]{1,1000})\.([\w-]{43})$/.exec(header ?? '') ?? [];
  // The signature first: nothing of an unsigned text is even parsed.
  if (!payload || !same(mac(key, payload), signature)) throw new Refused(401, 'login', 'sign in first');
  const claims = JSON.parse(Buffer.from(payload, 'base64url').toString());
  if (claims.aud !== aud) throw new Refused(401, 'login', 'sign in first');
  if (!(claims.exp > now)) throw new Refused(401, 'login_expired', 'the login has ended, sign in again');
  return claims;
}

/** How long a signed call is good for, in ms, in both directions (clocks differ). */
export const CALL_AGE = 10_000;

const callText = (c) => [
  c.server, c.time, c.deadline, c.requestId, c.tenant, c.unit, c.epoch, c.method, c.path, c.query, c.idempotencyKey ?? '',
  createHash('sha256').update(c.body ?? '').digest('hex'),
].map(String).map((s) => `${s.length}:${s}`).join('|'); // lengths, so that no two calls have the same text

/** Signs a call from the router to one server. The router's key opens no step of a move. @param {string} key @param {object} call */
export function signCall(key, call) {
  return { ...call, signature: mac(key, callText(call)) };
}

/** A server's check of a call. @param {string} key @param {object} call @param {{server: string, now: number}} me */
export function checkCall(key, call, { server, now }) {
  const good = typeof call.signature === 'string' && same(mac(key, callText(call)), call.signature);
  if (!good || call.server !== server || Math.abs(now - call.time) > CALL_AGE) {
    throw new Refused(401, 'unsigned', 'only calls from the router are served');
  }
}

const commandText = ({ server, time, name, args }) => JSON.stringify(['command', server, time, name, args]);

/** Signs a command of the mover to one server. @param {string} key @param {{server: string, time: number, name: string, args: object}} command */
export function signCommand(key, command) {
  return { ...command, signature: mac(key, commandText(command)) };
}

/** A server's check of a command. */
export function checkCommand(key, command, { server, now }) {
  const good = typeof command.signature === 'string' && same(mac(key, commandText(command)), command.signature);
  if (!good || command.server !== server || Math.abs(now - command.time) > CALL_AGE) throw new Refused(401, 'unsigned', 'only the mover may do this');
}
