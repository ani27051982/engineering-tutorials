/**
 * Mocks the network at its edge: replaces the global `fetch` with one that
 * answers from the same JSON files the production build serves
 * (public/api/*.json). Everything above fetch (getJson, the API modules, the
 * hooks and components) runs for real.
 *
 * @author Animesh Kumar Dubey
 */
import { readFileSync } from 'fs';
import { resolve } from 'path';
import { vi } from 'vitest';

/** Options for {@link mockFetch}. */
export interface MockFetchOptions {
  /** URLs that answer 500 instead of their file. */
  failing?: string[];
}

/** Installs the fake fetch and returns the spy, so tests can count calls. */
export function mockFetch(options: MockFetchOptions = {}) {
  // `init` is unused but typed, so tests can assert on what the app passed.
  const spy = vi.fn(async (input: RequestInfo | URL, _init?: RequestInit) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.pathname : input.url;
    const path = new URL(url, 'http://localhost').pathname;
    if (options.failing?.includes(path)) return new Response('boom', { status: 500 });
    if (!path.startsWith('/api/')) return new Response('not found', { status: 404 });
    try {
      const body = readFileSync(resolve(process.cwd(), 'public', path.slice(1)), 'utf8');
      return new Response(body, { status: 200, headers: { 'content-type': 'application/json' } });
    } catch {
      return new Response('not found', { status: 404 });
    }
  });
  vi.stubGlobal('fetch', spy);
  return spy;
}

/** The demo data, for assertions. */
export function apiData<T>(name: 'products' | 'orders'): T {
  return JSON.parse(readFileSync(resolve(process.cwd(), 'public', 'api', `${name}.json`), 'utf8')) as T;
}
