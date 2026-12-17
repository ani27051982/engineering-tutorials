/**
 * Demo that fetches a simulated quote and reads the promise with use inside a
 * Suspense boundary.
 *
 * @author Animesh Kumar Dubey
 */
import { Suspense, use, useState } from 'react';

const QUOTES = ['Make it work, make it right, make it fast.', 'Simplicity is prerequisite for reliability.'];

/** Pretend request. */
function fetchQuote(index: number, delayMs: number): Promise<string> {
  return new Promise((resolve) => setTimeout(() => resolve(QUOTES[index % QUOTES.length]), delayMs));
}

/** Suspends until the promise resolves, then renders its value. */
function Quote({ quotePromise }: { quotePromise: Promise<string> }) {
  const quote = use(quotePromise);
  return <blockquote data-testid="quote">{quote}</blockquote>;
}

/**
 * `use(promise)`: read a promise during render. The component suspends
 * until it settles; the nearest `<Suspense>` shows its fallback meanwhile
 * (and an error boundary catches a rejection). Unlike hooks, `use` may be
 * called inside conditions and loops. The promise must come from outside
 * the component (state, props, a cache), never created during its render.
 */
export function UsePromiseDemo({ delayMs = 300 }: { delayMs?: number }) {
  const [count, setCount] = useState(0);
  const [quotePromise, setQuotePromise] = useState<Promise<string> | null>(null);
  return (
    <>
      <button
        type="button"
        onClick={() => {
          setQuotePromise(fetchQuote(count, delayMs));
          setCount((c) => c + 1);
        }}
      >
        Fetch a quote
      </button>
      {quotePromise && (
        <Suspense fallback={<p>Loading the quote…</p>}>
          <Quote quotePromise={quotePromise} />
        </Suspense>
      )}
    </>
  );
}
