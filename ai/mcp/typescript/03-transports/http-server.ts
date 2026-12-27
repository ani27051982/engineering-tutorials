// Lesson 03: the lesson-01 server over Streamable HTTP, in stateful (session) or stateless mode.
// One endpoint, /mcp: POST carries client messages, GET opens a server-to-client SSE stream,
// DELETE ends a session.
//
// Author: Animesh Kumar Dubey
import { randomUUID } from 'node:crypto';
import type { Server as HttpServer } from 'node:http';
import type { AddressInfo } from 'node:net';
import type { Request, RequestHandler, Response } from 'express';
import type { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import { createMcpExpressApp } from '@modelcontextprotocol/sdk/server/express.js';
import { StreamableHTTPServerTransport } from '@modelcontextprotocol/sdk/server/streamableHttp.js';
import { isInitializeRequest } from '@modelcontextprotocol/sdk/types.js';

export type HttpMode = 'stateful' | 'stateless';

export interface HttpServerOptions {
  mode: HttpMode;
  /** Builds a fresh McpServer: once per session (stateful) or once per request (stateless). */
  createServer: (req: Request) => McpServer;
  /** Answer POSTs with one JSON body instead of an SSE stream (fine when nothing streams). */
  jsonResponse?: boolean;
  /** Mounts middleware (auth, rate limiting) in front of /mcp. Lesson 05 uses it. */
  before?: RequestHandler[];
  port?: number;
}

export interface RunningHttpServer {
  url: URL;
  /** How many McpServer instances the factory built so far. */
  serversCreated: () => number;
  /** Open sessions (always 0 in stateless mode). */
  openSessions: () => number;
  close: () => Promise<void>;
}

const jsonRpcError = (res: Response, status: number, code: number, message: string) =>
  res.status(status).json({ jsonrpc: '2.0', error: { code, message }, id: null });

/**
 * Refuses a browser page from another site. The specification says servers MUST validate Origin and
 * answer 403 when it is foreign; createMcpExpressApp checks the Host header only. Clients that are not
 * browsers send no Origin. A deployed server lists the web origins it serves here.
 */
const localOriginOnly: RequestHandler = (req, res, next) => {
  const origin = req.header('origin');
  if (origin === undefined || /^http:\/\/(localhost|127\.0\.0\.1|\[::1\])(:\d+)?$/.test(origin)) next();
  else jsonRpcError(res, 403, -32000, 'Origin not allowed');
};

/** Starts the server on 127.0.0.1 and a free port (port 0), so tests never collide. */
export async function startHttpServer(options: HttpServerOptions): Promise<RunningHttpServer> {
  // createMcpExpressApp adds the JSON body parser and, for localhost, Host-header validation
  // against DNS rebinding (a web page in the user's browser cannot reach this port by name).
  const app = createMcpExpressApp({ host: '127.0.0.1' });
  app.use(localOriginOnly);
  const middleware = options.before ?? [];
  const sessions = new Map<string, StreamableHTTPServerTransport>();
  let created = 0;
  const build = (req: Request) => {
    created += 1;
    return options.createServer(req);
  };

  if (options.mode === 'stateless') {
    // A new server and transport per request: any replica can answer any request, but there is no
    // server-to-client channel between requests (no GET stream, no notifications later).
    app.post('/mcp', ...middleware, async (req: Request, res: Response) => {
      const server = build(req);
      const transport = new StreamableHTTPServerTransport({
        sessionIdGenerator: undefined,
        enableJsonResponse: options.jsonResponse ?? false
      });
      res.on('close', () => {
        void transport.close();
        void server.close();
      });
      await server.connect(transport);
      await transport.handleRequest(req, res, req.body);
    });
    const notAllowed = (_req: Request, res: Response) => jsonRpcError(res, 405, -32000, 'Method not allowed (stateless server)');
    app.get('/mcp', ...middleware, notAllowed);
    app.delete('/mcp', ...middleware, notAllowed);
  } else {
    // One server and transport per session, found by the Mcp-Session-Id header.
    app.post('/mcp', ...middleware, async (req: Request, res: Response) => {
      const sessionId = req.header('mcp-session-id');
      const existing = sessionId ? sessions.get(sessionId) : undefined;
      if (existing) {
        await existing.handleRequest(req, res, req.body);
        return;
      }
      if (sessionId) {
        // Unknown or expired session: 404 tells the client to initialize again.
        jsonRpcError(res, 404, -32001, 'Session not found');
        return;
      }
      if (!isInitializeRequest(req.body)) {
        jsonRpcError(res, 400, -32000, 'Bad Request: no session id and not an initialize request');
        return;
      }
      const transport: StreamableHTTPServerTransport = new StreamableHTTPServerTransport({
        sessionIdGenerator: () => randomUUID(),
        enableJsonResponse: options.jsonResponse ?? false,
        // Register the session as soon as its id exists, before the response is written, so a
        // fast follow-up request never sees "session not found".
        onsessioninitialized: (id) => {
          sessions.set(id, transport);
        }
      });
      transport.onclose = () => {
        if (transport.sessionId) sessions.delete(transport.sessionId);
      };
      await build(req).connect(transport);
      await transport.handleRequest(req, res, req.body);
    });
    const bySession = async (req: Request, res: Response) => {
      const transport = sessions.get(req.header('mcp-session-id') ?? '');
      if (!transport) {
        jsonRpcError(res, 404, -32001, 'Session not found');
        return;
      }
      await transport.handleRequest(req, res);
    };
    app.get('/mcp', ...middleware, bySession);
    app.delete('/mcp', ...middleware, bySession);
  }

  const http: HttpServer = await new Promise((resolve, reject) => {
    const s = app.listen(options.port ?? 0, '127.0.0.1', (err?: Error) => (err ? reject(err) : resolve(s)));
  });
  const { port } = http.address() as AddressInfo;

  return {
    url: new URL(`http://127.0.0.1:${port}/mcp`),
    serversCreated: () => created,
    openSessions: () => sessions.size,
    close: async () => {
      for (const transport of sessions.values()) await transport.close();
      sessions.clear();
      http.closeAllConnections(); // open SSE streams would otherwise keep close() waiting
      await new Promise<void>((resolve) => http.close(() => resolve()));
    }
  };
}
