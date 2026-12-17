/**
 * A stand-in for the cookie store `cookies()` from next/headers returns,
 * backed by a plain object so tests can look inside. Use it from a
 * jest.mock('next/headers') factory.
 *
 * @author Animesh Kumar Dubey
 */
export interface CookieJar {
  values: Record<string, string>;
  options: Record<string, unknown>;
  get(name: string): { name: string; value: string } | undefined;
  set(name: string, value: string, options?: { maxAge?: number }): void;
}

export function createCookieJar(): CookieJar {
  const jar: CookieJar = {
    values: {},
    options: {},
    get(name) {
      return name in jar.values ? { name, value: jar.values[name] } : undefined;
    },
    set(name, value, options = {}) {
      jar.options[name] = options;
      // An empty value with maxAge 0 is how the browser deletes a cookie.
      if (value === '' || options.maxAge === 0) delete jar.values[name];
      else jar.values[name] = value;
    },
  };
  return jar;
}
