/**
 * Pretends to be a slow query.
 *
 * @author Animesh Kumar Dubey
 */
export function wait(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * An async Server Component that takes `delayMs` to resolve. Wrapped in
 * <Suspense>, it does not hold up the rest of the page: the fallback is sent
 * first and this output streams in when it is ready.
 */
export async function SlowServerData({ delayMs = 800 }: { delayMs?: number }) {
  const started = Date.now();
  await wait(delayMs);
  return (
    <p data-testid="streamed">
      Streamed in after {Date.now() - started} ms
    </p>
  );
}
