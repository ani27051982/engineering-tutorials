/**
 * Calls a Pages Router API route handler in-process with a minimal fake
 * request/response pair: just the parts of NextApiRequest/NextApiResponse the
 * handlers in this project use.
 *
 * @author Animesh Kumar Dubey
 */
import type { NextApiHandler, NextApiRequest, NextApiResponse } from 'next';

export interface ApiResult {
  status: number;
  body: unknown;
  headers: Record<string, string | string[]>;
}

export interface FakeRequest {
  method?: string;
  body?: unknown;
  cookies?: Record<string, string>;
}

export async function callApi(handler: NextApiHandler, request: FakeRequest = {}): Promise<ApiResult> {
  const result: ApiResult = { status: 200, body: undefined, headers: {} };
  const req = { method: 'GET', cookies: {}, headers: {}, query: {}, ...request } as unknown as NextApiRequest;
  const res = {
    status(code: number) {
      result.status = code;
      return res;
    },
    json(body: unknown) {
      result.body = body;
      return res;
    },
    end() {
      return res;
    },
    setHeader(name: string, value: string | string[]) {
      result.headers[name.toLowerCase()] = value;
      return res;
    },
    async revalidate() {
      result.headers['x-revalidated'] = 'yes';
    },
  } as unknown as NextApiResponse;
  await handler(req, res);
  return result;
}

/** "name=value; Path=/; ..." -> { name: value } for the first pair of a Set-Cookie header. */
export function cookieFrom(setCookie: string | string[] | undefined): Record<string, string> {
  const header = Array.isArray(setCookie) ? setCookie[0] : setCookie;
  if (!header) return {};
  const [pair] = header.split(';');
  const index = pair.indexOf('=');
  return { [pair.slice(0, index)]: pair.slice(index + 1) };
}

/** A Response-like object for mocking fetch. */
export function fakeResponse(status: number, body: unknown = {}, headers: Record<string, string> = {}): Response {
  return {
    ok: status >= 200 && status < 300,
    status,
    headers: { get: (name: string) => headers[name.toLowerCase()] ?? null },
    json: async () => body,
    text: async () => (typeof body === 'string' ? body : JSON.stringify(body)),
  } as unknown as Response;
}
