// Lesson 05: bearer-token verification. FakeTokenVerifier is a STAND-IN for a real verifier
// (JWT signature check against the authorization server's JWKS, or RFC 7662 introspection).
// It implements the SDK's OAuthTokenVerifier, so requireBearerAuth can use it unchanged.
//
// Author: Animesh Kumar Dubey
import { createHash } from 'node:crypto';
import type { OAuthTokenVerifier } from '@modelcontextprotocol/sdk/server/auth/provider.js';
import type { AuthInfo } from '@modelcontextprotocol/sdk/server/auth/types.js';
import { InvalidTokenError } from '@modelcontextprotocol/sdk/server/auth/errors.js';

export const SCOPE_READ = 'catalogue:read';
export const SCOPE_RESERVE = 'catalogue:reserve';

/** The identifier tokens must be issued for (RFC 8707 audience). Not the local URL: a stable name. */
export const LIBRARY_RESOURCE = new URL('https://library.example/mcp');

/** Demo tokens. Real tokens are opaque or JWTs from an authorization server, never hard-coded. */
export const DEMO_TOKENS = {
  reader: 'reader-token-0001',
  librarian: 'librarian-token-0002',
  expired: 'expired-token-0003',
  noScopes: 'noscope-token-0004',
  otherAudience: 'other-audience-token-0005'
} as const;

interface TokenRecord {
  clientId: string;
  scopes: string[];
  /** Seconds from "now" (negative = already expired). */
  expiresIn: number;
  resource: URL;
}

const sha256 = (s: string) => createHash('sha256').update(s).digest('hex');

export class FakeTokenVerifier implements OAuthTokenVerifier {
  // Keyed by hash: the store never holds a usable token, and the lookup never compares secrets
  // character by character.
  private readonly byHash = new Map<string, TokenRecord>();

  constructor(private readonly now: () => number = () => Date.now()) {
    const add = (token: string, record: TokenRecord) => this.byHash.set(sha256(token), record);
    add(DEMO_TOKENS.reader, { clientId: 'reader-app', scopes: [SCOPE_READ], expiresIn: 3600, resource: LIBRARY_RESOURCE });
    add(DEMO_TOKENS.librarian, {
      clientId: 'librarian-app',
      scopes: [SCOPE_READ, SCOPE_RESERVE],
      expiresIn: 3600,
      resource: LIBRARY_RESOURCE
    });
    add(DEMO_TOKENS.expired, { clientId: 'old-app', scopes: [SCOPE_READ], expiresIn: -60, resource: LIBRARY_RESOURCE });
    add(DEMO_TOKENS.noScopes, { clientId: 'bare-app', scopes: [], expiresIn: 3600, resource: LIBRARY_RESOURCE });
    add(DEMO_TOKENS.otherAudience, {
      clientId: 'weather-app',
      scopes: [SCOPE_READ, SCOPE_RESERVE],
      expiresIn: 3600,
      resource: new URL('https://weather.example/mcp')
    });
  }

  async verifyAccessToken(token: string): Promise<AuthInfo> {
    const record = this.byHash.get(sha256(token));
    if (!record) throw new InvalidTokenError('Unknown token');
    return {
      token,
      clientId: record.clientId,
      scopes: [...record.scopes],
      // requireBearerAuth REJECTS a token without expiresAt (seconds since the epoch).
      expiresAt: Math.floor(this.now() / 1000) + record.expiresIn,
      resource: record.resource
    };
  }
}
