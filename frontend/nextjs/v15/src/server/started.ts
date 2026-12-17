/**
 * When this server process started, as recorded by src/instrumentation.ts.
 * Kept on globalThis because Next.js may load this module more than once
 * (once per bundle: instrumentation, pages, route handlers).
 *
 * @author Animesh Kumar Dubey
 */

const KEY = '__tutorialServerStartedAt';

type WithStart = typeof globalThis & { [KEY]?: string };

/** Records the start time; called once from register(). Later calls keep the first time. */
export function markServerStarted(at: Date = new Date()): void {
  const g = globalThis as WithStart;
  g[KEY] ??= at.toISOString();
}

/** The recorded start time, or null if instrumentation has not run (for example in tests). */
export function serverStartedAt(): string | null {
  return (globalThis as WithStart)[KEY] ?? null;
}

/** Test helper. */
export function resetServerStarted(): void {
  delete (globalThis as WithStart)[KEY];
}
