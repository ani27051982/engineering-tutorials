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
 * (Apps of the React 15 era often used jQuery.ajax or a fetch polyfill;
 * `fetch` is built into every browser that runs this tutorial.)
 */
export async function getJson<T>(url: string): Promise<T> {
  const response = await fetch(url, { headers: { accept: 'application/json' } });
  if (!response.ok) throw new HttpError(response.status, url);
  return (await response.json()) as T;
}
