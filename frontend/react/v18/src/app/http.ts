/**
 * The app's only HTTP helper. Every lesson that talks to the "server" goes
 * through here, so the tests can mock the network at one edge (`fetch`)
 * and still exercise the real loading code.
 *
 * @author Animesh Kumar Dubey
 */

/** Thrown for any non-2xx response, so callers can show a friendly message. */
export class HttpError extends Error {
  constructor(
    readonly status: number,
    readonly url: string,
  ) {
    super(`GET ${url} failed with ${status}`);
    this.name = 'HttpError';
  }
}

/**
 * GETs a URL and parses the JSON body.
 *
 * Pass the `signal` of an AbortController so a component that unmounts (or
 * that StrictMode mounts twice in development) can cancel a stale request.
 */
export async function getJson<T>(url: string, signal?: AbortSignal): Promise<T> {
  const response = await fetch(url, { signal, headers: { accept: 'application/json' } });
  if (!response.ok) throw new HttpError(response.status, url);
  return (await response.json()) as T;
}
