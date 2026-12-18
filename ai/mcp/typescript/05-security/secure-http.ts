// Lesson 05: the secure server behind the SDK's bearer-token middleware, over stateless HTTP.
// Stateless fits auth well: every request carries its token, is verified, and gets a server
// built for exactly that token's scopes.
//
// Author: Animesh Kumar Dubey
import type { OAuthTokenVerifier } from '@modelcontextprotocol/sdk/server/auth/provider.js';
import { requireBearerAuth } from '@modelcontextprotocol/sdk/server/auth/middleware/bearerAuth.js';
import { Catalogue } from '../shared/catalogue.js';
import { startHttpServer, type RunningHttpServer } from '../03-transports/http-server.js';
import { FakeTokenVerifier, LIBRARY_RESOURCE, SCOPE_READ } from './auth.js';
import { createSecureLibraryServer, type AuditEntry } from './secure-server.js';

export interface SecureHttpOptions {
  catalogue?: Catalogue;
  verifier?: OAuthTokenVerifier;
  audit?: (entry: AuditEntry) => void;
}

export async function startSecureHttpServer(options: SecureHttpOptions = {}): Promise<RunningHttpServer> {
  const catalogue = options.catalogue ?? new Catalogue();
  const auth = requireBearerAuth({
    verifier: options.verifier ?? new FakeTokenVerifier(),
    requiredScopes: [SCOPE_READ], // the floor for touching /mcp at all
    expectedResource: LIBRARY_RESOURCE, // reject tokens minted for another server (no token passthrough)
    resourceMetadataUrl: 'https://library.example/.well-known/oauth-protected-resource'
  });
  return startHttpServer({
    mode: 'stateless',
    before: [auth],
    // requireBearerAuth put the verified AuthInfo on req.auth; the transport forwards it to
    // handlers as extra.authInfo.
    createServer: (req) => createSecureLibraryServer(req.auth, catalogue, options.audit)
  });
}
