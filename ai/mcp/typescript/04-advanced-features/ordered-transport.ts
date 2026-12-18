// Lesson 04: a fix for lost progress notifications (seen with SDK 1.32.3 over stdio and HTTP).
//
// The client's Protocol handles a RESPONSE synchronously but runs NOTIFICATION handlers in a
// microtask. When one read from the pipe or stream holds the last progress notifications AND the
// final response, the response is processed first and deletes the progress handler; the queued
// notifications then hit "Received a progress notification for an unknown token" and are dropped.
// In memory you never see it (one message per call), over stdio it is timing-dependent.
//
// withOrderedDelivery() hands each incoming message to the client in its own macrotask
// (setImmediate), so every notification's microtasks finish before the next message, the
// response included, is looked at. Order is preserved because setImmediate is FIFO.
//
// Author: Animesh Kumar Dubey
import type { Transport } from '@modelcontextprotocol/sdk/shared/transport.js';

export function withOrderedDelivery<T extends Transport>(transport: T): T {
  let handler: Transport['onmessage'];
  const deferred: NonNullable<Transport['onmessage']> = (message, extra) => {
    const target = handler;
    if (target) setImmediate(() => target(message, extra));
  };
  // The transport calls this.onmessage?.(...) for each parsed message; the Protocol sets it on
  // connect. An accessor on the instance lets us intercept both sides.
  Object.defineProperty(transport, 'onmessage', {
    configurable: true,
    enumerable: true,
    get: () => (handler ? deferred : undefined),
    set: (fn: Transport['onmessage']) => {
      handler = fn;
    }
  });
  return transport;
}
