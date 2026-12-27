/**
 * The way to the servers, in two versions with the same two methods. `HttpNet` uses real sockets on loopback ports.
 * `MemoryNet` is for the virtual clock: a message takes some time, a dead server takes no connection, and a server
 * that dies while it works says nothing.
 *
 *   call(server, call, ms)        a customer's request, signed by the router
 *   command(server, name, args)   a step of a move, signed by the mover
 *
 * Both throw `NotReached` (nothing was done) or `Broken` (nobody knows), and return what the server said otherwise,
 * refusals included.
 * @module net
 *
 * @author Animesh Kumar Dubey
 */

import http from 'node:http';
import { Broken, NotReached, Refused } from './errors.js';
import { signCommand } from './keys.js';

/** Turns a refusal into the form in which it crosses the network. */
export function answerOf(err) {
  if (err instanceof Refused) return { status: err.status, body: { error: err.code, message: err.message }, more: err.more, nothingDone: true };
  throw err;
}

/** Turns a refusal that has crossed the network into an error again; other answers stay as they are. */
export function raise(answer, server) {
  if (answer.nothingDone) throw Object.assign(new Refused(answer.status, answer.body.error, answer.body.message, answer.more), { server });
  return answer;
}

/** Messages in memory, on any clock. */
export class MemoryNet {
  /**
   * @param {{servers: Map<string, import('./server.js').AppServer>, timers: object, controlKey: string, delay?: () => number}} o `delay`: ms of one message in one direction
   */
  constructor({ servers, timers, controlKey, delay = () => 1 }) {
    Object.assign(this, { servers, timers, controlKey, delay });
    this.calls = 0;
  }

  async #to(id) {
    this.calls++;
    await this.timers.sleep(this.delay());
    const server = this.servers.get(id);
    if (!server?.up) throw new NotReached(id);
    return server;
  }

  /** @returns {Promise<{status: number, body: object, more?: object, nothingDone?: boolean}>} */
  async call(id, call, ms) {
    const work = (async () => {
      const server = await this.#to(id);
      const { life } = server;
      const answer = await server.handle(call).catch(answerOf);
      await this.timers.sleep(this.delay());
      if (life !== server.life) throw new Broken(id, 'the connection broke'); // it died with the answer on its way
      return answer;
    })();
    work.catch(() => {}); // it may fail after the time is up
    let cancel;
    const timeout = new Promise((_, reject) => {
      cancel = this.timers.after(ms, () => reject(new Broken(id, 'timeout')));
    });
    return Promise.race([work, timeout]).finally(cancel);
  }

  /** @returns {Promise<object>} */
  async command(id, name, args) {
    const server = await this.#to(id);
    // Through JSON, as on a real network: the target must not share an object with the source.
    const signed = signCommand(this.controlKey, { server: id, time: this.timers.now(), name, args: JSON.parse(JSON.stringify(args)) });
    const result = JSON.parse(JSON.stringify(server.control(signed)));
    await this.timers.sleep(this.delay());
    return result;
  }
}

/** Real HTTP. */
export class HttpNet {
  /** @param {{ports: Map<string, number>, timers: object, controlKey: string}} o */
  constructor({ ports, timers, controlKey }) {
    Object.assign(this, { ports, timers, controlKey });
    this.calls = 0;
    // A new connection for each call. On a kept connection to a server that has just died, a reset can mean "never
    // read" or "done, but the answer is lost", and for a write that is a big difference.
    this.agent = new http.Agent({ keepAlive: false });
  }

  #post(id, path, body, ms) {
    this.calls++;
    return new Promise((resolve, reject) => {
      const port = this.ports.get(id);
      if (port === undefined) {
        reject(new NotReached(id));
        return;
      }
      const text = JSON.stringify(body);
      const req = http.request({ host: '127.0.0.1', port, path, method: 'POST', agent: this.agent, headers: { 'content-type': 'application/json', 'content-length': Buffer.byteLength(text) } });
      const cancel = this.timers.after(ms, () => req.destroy(new Broken(id, 'timeout')));
      const fail = (err) => {
        cancel();
        if (err.code === 'ECONNREFUSED') reject(new NotReached(id));
        else reject(err instanceof Broken ? err : new Broken(id, 'the connection broke'));
      };
      req.on('error', fail);
      req.on('response', async (res) => {
        try {
          let answer = '';
          for await (const chunk of res.setEncoding('utf8')) answer += chunk;
          cancel();
          resolve(JSON.parse(answer));
        } catch (err) {
          fail(err); // cut off in the middle
        }
      });
      req.end(text);
    });
  }

  /** @returns {Promise<{status: number, body: object, more?: object, nothingDone?: boolean}>} */
  call(id, call, ms) {
    return this.#post(id, '/serve', call, ms);
  }

  /** @returns {Promise<object>} */
  async command(id, name, args) {
    const signed = signCommand(this.controlKey, { server: id, time: this.timers.now(), name, args });
    return raise(await this.#post(id, '/control', signed, 10_000), id);
  }
}
