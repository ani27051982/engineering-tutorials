// Small helpers shared by the lessons: wire a client to a server in memory, and run a demo.
// The InMemoryTransport pair is the SDK's own test transport: real JSON-RPC messages, no I/O.
//
// Author: Animesh Kumar Dubey
import { Client, type ClientOptions } from '@modelcontextprotocol/sdk/client/index.js';
import { InMemoryTransport } from '@modelcontextprotocol/sdk/inMemory.js';
import type { AuthInfo } from '@modelcontextprotocol/sdk/server/auth/types.js';
import type { Transport } from '@modelcontextprotocol/sdk/shared/transport.js';

export const CLIENT_INFO = { name: 'library-client', version: '1.0.0' } as const;

/** Anything that can serve over a transport: McpServer or the low-level Server. */
export interface Connectable {
  connect(transport: Transport): Promise<void>;
  close(): Promise<void>;
}

export interface Linked {
  client: Client;
  close: () => Promise<void>;
}

/**
 * Connects `server` and a new client through a linked in-memory pair. With `authInfo`, every
 * message the client sends carries it, which is how an HTTP transport hands the verified token to
 * the server; this lets unit tests exercise per-client scopes without HTTP.
 */
export async function linkInMemory(
  server: Connectable,
  clientOptions: ClientOptions = {},
  authInfo?: AuthInfo,
  client = new Client(CLIENT_INFO, clientOptions)
): Promise<Linked> {
  const [clientSide, serverSide] = InMemoryTransport.createLinkedPair();
  const clientTransport: Transport = authInfo ? withAuth(clientSide, authInfo) : clientSide;
  await server.connect(serverSide);
  await client.connect(clientTransport);
  return {
    client,
    close: async () => {
      await client.close();
      await server.close();
    }
  };
}

/** Wraps an InMemoryTransport so each outgoing message carries `authInfo`. */
function withAuth(inner: InMemoryTransport, authInfo: AuthInfo): Transport {
  const wrapper: Transport = {
    start: () => inner.start(),
    close: () => inner.close(),
    send: (message, options) => inner.send(message, { ...options, authInfo })
  };
  // The Protocol sets onmessage/onclose/onerror on the transport it is given; forward them.
  for (const key of ['onmessage', 'onclose', 'onerror'] as const) {
    Object.defineProperty(wrapper, key, {
      get: () => inner[key],
      set: (fn) => {
        inner[key] = fn;
      }
    });
  }
  return wrapper;
}

/** True when the module at `metaFilename` is the script node was started with. */
export function isMain(metaFilename: string): boolean {
  return process.argv[1] === metaFilename;
}

/** Runs a demo and prints its lines; exits non-zero on failure so `make run-all` stops. */
export function runAsMain(demo: () => Promise<string[]>): void {
  demo().then(
    (lines) => {
      for (const line of lines) console.log(line);
    },
    (err: unknown) => {
      console.error(err);
      process.exitCode = 1;
    }
  );
}

/** Polls `condition` until it is true; rejects after `timeoutMs` instead of hanging forever. */
export async function waitFor(condition: () => boolean, timeoutMs = 5000, what = 'condition'): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  while (!condition()) {
    if (Date.now() > deadline) throw new Error(`timed out waiting for ${what}`);
    await new Promise((resolve) => setTimeout(resolve, 5));
  }
}
