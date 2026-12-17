/**
 * Small helpers for tests that talk HTTP without a server.
 *
 * @author Animesh Kumar Dubey
 */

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
