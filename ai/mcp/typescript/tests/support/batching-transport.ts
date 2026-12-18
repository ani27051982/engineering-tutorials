// Test support: an in-memory pair whose server side delivers everything it sent in one
// synchronous burst on the next macrotask, the way one read() from a pipe can contain several
// JSON-RPC lines. Reproduces the progress-notification race deterministically.
//
// Author: Animesh Kumar Dubey
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js';
import type { Transport } from '@modelcontextprotocol/sdk/shared/transport.js';

export function createBatchingPair(): [client: InMemoryTransport, server: Transport] {
  const [client, server] = InMemoryTransport.createLinkedPair();
  const queue: Parameters<Transport['send']>[] = [];
  let scheduled = false;
  const batching: Transport = {
    start: () => server.start(),
    close: () => server.close(),
    send: async (...args) => {
      queue.push(args);
      if (!scheduled) {
        scheduled = true;
        setImmediate(() => {
          scheduled = false;
          for (const item of queue.splice(0)) void server.send(...item);
        });
      }
    }
  };
  for (const key of ['onmessage', 'onclose', 'onerror'] as const) {
    Object.defineProperty(batching, key, { get: () => server[key], set: (fn) => (server[key] = fn) });
  }
  return [client, batching];
}
