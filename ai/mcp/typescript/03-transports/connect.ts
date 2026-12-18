// Lesson 03: client-side connectors for both transports.
//
// Author: Animesh Kumar Dubey
import { Client, type ClientOptions } from '@modelcontextprotocol/sdk/client/index.js';
import { StdioClientTransport, type StdioServerParameters } from '@modelcontextprotocol/sdk/client/stdio.js';
import { StreamableHTTPClientTransport } from '@modelcontextprotocol/sdk/client/streamableHttp.js';
import { CLIENT_INFO } from '../shared/harness.js';

/** tsx's loader as a file URL, so the child process can run .ts files whatever its cwd. */
const TSX_LOADER = import.meta.resolve('tsx');

/**
 * How to start a .ts server script as a child process: the same node binary, with tsx.
 * `env` is merged over the SDK's small safe default (HOME, PATH, SHELL, TERM, USER, LOGNAME):
 * the child does NOT inherit the parent's environment, so secrets in it stay put unless you pass them.
 */
export function stdioParams(script: string, args: string[] = [], env: Record<string, string> = {}): StdioServerParameters {
  return { command: process.execPath, args: ['--import', TSX_LOADER, script, ...args], env, stderr: 'pipe' };
}

export interface StdioConnection {
  client: Client;
  transport: StdioClientTransport;
  /** Everything the server wrote to stderr so far (its logs; stdout is the protocol). */
  stderr: () => string;
  close: () => Promise<void>;
}

/** Spawns the server and runs the initialize handshake over its stdin/stdout. */
export async function connectStdio(params: StdioServerParameters, options: ClientOptions = {}): Promise<StdioConnection> {
  const transport = new StdioClientTransport(params);
  let errText = '';
  transport.stderr?.on('data', (chunk: Buffer) => {
    errText += chunk.toString('utf8');
  });
  const client = new Client(CLIENT_INFO, options);
  await client.connect(transport); // spawns the child, then initialize
  return {
    client,
    transport,
    stderr: () => errText,
    close: () => client.close() // closes stdin, then signals the child if it does not exit
  };
}

export interface HttpConnection {
  client: Client;
  transport: StreamableHTTPClientTransport;
  close: () => Promise<void>;
}

/** Connects over Streamable HTTP. `headers` go on every request (lesson 05 sends a bearer token). */
export async function connectHttp(url: URL, options: ClientOptions = {}, headers: Record<string, string> = {}): Promise<HttpConnection> {
  const transport = new StreamableHTTPClientTransport(url, { requestInit: { headers } });
  const client = new Client(CLIENT_INFO, options);
  await client.connect(transport);
  return {
    client,
    transport,
    close: async () => {
      // client.close() only drops the connection; the server keeps the session until it gets a
      // DELETE (or times it out), so end it explicitly.
      if (transport.sessionId) await transport.terminateSession();
      await client.close();
    }
  };
}
