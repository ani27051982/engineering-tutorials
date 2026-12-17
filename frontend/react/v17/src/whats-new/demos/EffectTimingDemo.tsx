/**
 * Demo logging that a removed child's useEffect cleanup runs after the parent's
 * layout effect under React 17's asynchronous cleanup.
 *
 * @author Animesh Kumar Dubey
 */
import { useEffect, useLayoutEffect, useState } from 'react';

function Child({ onLog }: { onLog: (line: string) => void }) {
  useEffect(() => () => onLog('child: useEffect cleanup'), [onLog]);
  return <p className="muted">The child is mounted.</p>;
}

/**
 * Effect cleanup timing. In React 16, removing a component ran its
 * `useEffect` cleanup synchronously, in the middle of the commit. React 17
 * runs it asynchronously, after the screen has been updated (like the
 * effect itself), so big unmounts no longer block painting.
 *
 * Click "Remove the child": the parent's layout effect (which runs as part
 * of the commit) is logged first, the child's cleanup after it. In React 16
 * the order was reversed. Also new in 17: all cleanups of a render run
 * before any of its new effects.
 *
 * The catch: by the time the cleanup runs, a ref may already be null, so
 * copy `ref.current` into a variable inside the effect.
 */
export function EffectTimingDemo() {
  const [show, setShow] = useState(true);
  const [log, setLog] = useState<string[]>([]);
  // A stable function, so the child's effect does not re-run every render.
  const [onLog] = useState(() => (line: string) => setLog((l) => [...l, line]));

  useLayoutEffect(() => {
    if (!show) onLog('parent: commit finished (layout effect)');
  }, [show, onLog]);

  return (
    <>
      <button
        type="button"
        onClick={() => {
          setLog([]);
          setShow((s) => !s);
        }}
      >
        {show ? 'Remove the child' : 'Add the child back'}
      </button>
      {show && <Child onLog={onLog} />}
      <ol data-testid="effect-log">
        {log.map((line, i) => (
          <li key={i}>{line}</li>
        ))}
      </ol>
    </>
  );
}
