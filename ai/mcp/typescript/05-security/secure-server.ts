// Lesson 05: the catalogue server with least privilege and strict input validation.
// The tool list a client sees depends on its token's scopes, and every privileged handler checks
// the scope again (defence in depth: the list is a convenience, the check is the control).
//
// Author: Animesh Kumar Dubey
import * as z from 'zod';
import { McpServer } from '@modelcontextprotocol/sdk/server/mcp.js';
import type { AuthInfo } from '@modelcontextprotocol/sdk/server/auth/types.js';
import { BOOK_ID_PATTERN, Catalogue, CatalogueError } from '../shared/catalogue.js';
import { ReserveOutput, SearchOutput, SERVER_INFO, structured, toolError } from '../01-first-server/server.js';
import { SCOPE_READ, SCOPE_RESERVE } from './auth.js';

/** Printable text only: no control characters (NUL, ESC, bidi overrides) in anything we log or echo. */
const SAFE_TEXT = /^[^\p{Cc}\p{Cf}]*$/u;

export const SecureSearchInput = {
  query: z.string().trim().min(1).max(100).regex(SAFE_TEXT, 'must not contain control or format characters'),
  available_only: z.boolean().default(false),
  limit: z.number().int().min(1).max(20).default(5)
};
// An allow-list pattern, not a deny-list: values like "../x" or "bk-001; drop" never reach the store.
export const SecureReserveInput = { id: z.string().regex(BOOK_ID_PATTERN, 'must look like bk-001') };

export interface AuditEntry {
  clientId: string;
  tool: string;
  outcome: 'ok' | 'denied' | 'error';
  detail: string;
}

export const hasScope = (auth: AuthInfo | undefined, scope: string) => auth?.scopes.includes(scope) ?? false;

export function createSecureLibraryServer(
  auth: AuthInfo | undefined,
  catalogue: Catalogue,
  audit: (entry: AuditEntry) => void = () => {}
): McpServer {
  const server = new McpServer({ ...SERVER_INFO, name: 'library-catalogue-secure' });
  const who = (extraAuth?: AuthInfo) => extraAuth?.clientId ?? 'anonymous';

  if (hasScope(auth, SCOPE_READ)) {
    server.registerTool(
      'search_books',
      {
        description: 'Search the library catalogue by title or author.',
        inputSchema: SecureSearchInput,
        outputSchema: SearchOutput,
        annotations: { readOnlyHint: true, openWorldHint: false }
      },
      async ({ query, available_only, limit }) => structured(catalogue.search(query, { availableOnly: available_only, limit }))
    );
  }

  if (hasScope(auth, SCOPE_RESERVE)) {
    server.registerTool(
      'reserve_book',
      {
        description: 'Reserve one available book by id.',
        inputSchema: SecureReserveInput,
        outputSchema: ReserveOutput,
        annotations: { readOnlyHint: false, destructiveHint: false, idempotentHint: false, openWorldHint: false }
      },
      async ({ id }, extra) => {
        // extra.authInfo is the token of THIS request. If a server instance were ever shared
        // between clients, the registration-time scope check above would be the wrong client's.
        if (!hasScope(extra.authInfo, SCOPE_RESERVE)) {
          audit({ clientId: who(extra.authInfo), tool: 'reserve_book', outcome: 'denied', detail: id });
          return toolError(`Forbidden: scope ${SCOPE_RESERVE} required`);
        }
        try {
          const book = catalogue.reserve(id);
          audit({ clientId: who(extra.authInfo), tool: 'reserve_book', outcome: 'ok', detail: id });
          return structured({ book, reserved: true as const });
        } catch (err) {
          if (!(err instanceof CatalogueError)) throw err;
          audit({ clientId: who(extra.authInfo), tool: 'reserve_book', outcome: 'error', detail: err.code });
          return toolError(`${err.code}: ${err.message}`);
        }
      }
    );
  }
  return server;
}
