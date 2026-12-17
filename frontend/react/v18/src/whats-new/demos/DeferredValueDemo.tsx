/**
 * Demo filtering three hundred items with a memoised results list driven by a
 * useDeferredValue copy of the input.
 *
 * @author Animesh Kumar Dubey
 */
import { memo, useDeferredValue, useState } from 'react';

const WORDS = Array.from({ length: 300 }, (_, i) => `item ${i + 1}`);

const Results = memo(function Results({ query }: { query: string }) {
  const matches = WORDS.filter((w) => w.includes(query.trim()));
  return (
    <p>
      <span data-testid="deferred-count">{matches.length}</span> matches for “{query}”
    </p>
  );
});

/**
 * `useDeferredValue`: keep the input urgent and let an expensive child lag
 * behind. The child gets the deferred copy, which React updates in a
 * background render after the keystroke has been painted. (The catalog's
 * search box uses the same trick.)
 */
export function DeferredValueDemo() {
  const [query, setQuery] = useState('');
  const deferred = useDeferredValue(query);
  return (
    <>
      <label>
        Filter items
        <input value={query} onChange={(e) => setQuery(e.target.value)} />
      </label>
      <div style={{ opacity: query !== deferred ? 0.6 : 1 }}>
        <Results query={deferred} />
      </div>
    </>
  );
}
