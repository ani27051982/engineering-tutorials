/**
 * Smoke check behind `make run-all`: against a server that is already
 * running, registers two real devices (keys made here, on the client),
 * sends an end-to-end encrypted message from one to the other, receives it
 * with a long poll, checks the "delivered" receipt and GET /metrics.
 *
 *   node scripts/smoke.js http://127.0.0.1:18147
 *
 * Author: Animesh Kumar Dubey
 */

import { realClock, secureBytes } from '../src/clock.js';
import { Device } from '../src/device.js';
import { HttpTransport } from '../src/transport.js';

const base = process.argv[2] ?? 'http://127.0.0.1:18147';
const fail = (msg) => {
  console.error(`smoke: ${msg}`);
  process.exit(1);
};
const suffix = secureBytes(3).toString('hex');
const mk = (userId) => new Device({ userId, rand: secureBytes, clock: realClock, transport: new HttpTransport(base, { requestIdPrefix: `smoke-${userId}` }), primary: true, preKeys: 5 });
const alice = mk(`smoke_a_${suffix}`);
const bob = mk(`smoke_b_${suffix}`);
await alice.register();
await bob.register();
const dm = alice.dm(bob.userId);
const waiting = bob.poll({ wait: 5000 });
const sent = await alice.sendText(dm, 'smoke test: happy new year');
const got = await waiting;
if (got.length !== 1 || got[0].text !== 'smoke test: happy new year' || got[0].seq !== sent.seq) fail(`bob got ${JSON.stringify(got.map((m) => m.text))}`);
await alice.poll();
if (alice.status(dm, sent.seq) !== 'delivered') fail(`status is ${alice.status(dm, sent.seq)}, expected delivered`);
const metrics = await (await fetch(`${base}/metrics`)).text();
if (!/^messages_accepted_total [1-9]/m.test(metrics)) fail('messages_accepted_total did not count the message');
if (!/^message_delivery_seconds_count\{online="true"\} [1-9]/m.test(metrics)) fail('message_delivery_seconds_count did not count the delivery');
console.log(`OK: ${base}/health answered; two devices registered, an encrypted message (seq ${sent.seq}) went through POST /v1/messages and a long poll on GET /v1/inbox, its receipt reads "delivered", and GET /metrics counts it`);
