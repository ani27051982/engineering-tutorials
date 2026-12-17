/**
 * Demo counting DOM commits to compare automatically batched timeout updates
 * with updates forced apart by flushSync.
 *
 * @author Animesh Kumar Dubey
 */
import { useLayoutEffect, useRef, useState } from 'react';
import { flushSync } from 'react-dom';

/**
 * Automatic batching. Two state updates inside a setTimeout:
 *
 * - React 17: each setState outside a React event handler rendered on its
 *   own, so the DOM was committed twice (once with a half-updated state).
 * - React 18 with createRoot: updates are batched everywhere (timeouts,
 *   promises, native listeners), so one click = one commit.
 *
 * `flushSync` is the opt-out: it forces React to commit right away.
 *
 * The commit counter is written straight into the DOM from a layout effect,
 * because storing it in state would itself cause another commit.
 */
export function BatchingDemo() {
  const [count, setCount] = useState(0);
  const [even, setEven] = useState(true);
  const commits = useRef(0);
  const output = useRef<HTMLSpanElement>(null);

  useLayoutEffect(() => {
    commits.current += 1;
    if (output.current) output.current.textContent = String(commits.current);
  });

  function batched() {
    setTimeout(() => {
      setCount((c) => c + 1);
      setEven((e) => !e);
    }, 0);
  }

  function unbatched() {
    setTimeout(() => {
      flushSync(() => setCount((c) => c + 1));
      flushSync(() => setEven((e) => !e));
    }, 0);
  }

  return (
    <>
      <p>
        Count: <span data-testid="batching-count">{count}</span> ({even ? 'even' : 'odd'}) · DOM commits so far:{' '}
        <span data-testid="batching-commits" ref={output} />
      </p>
      <button type="button" onClick={batched}>
        Two updates in a timeout
      </button>{' '}
      <button type="button" onClick={unbatched}>
        Same, with flushSync
      </button>
    </>
  );
}
