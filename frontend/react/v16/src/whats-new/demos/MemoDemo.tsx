/**
 * Demo comparing commit counts of a plain child and a React.memo child when the
 * parent re-renders.
 *
 * @author Animesh Kumar Dubey
 */
import React, { memo, useLayoutEffect, useRef, useState } from 'react';

/** Writes its own commit count into the DOM (state would cause more renders). */
function useCommitCounter() {
  const count = useRef(0);
  const output = useRef<HTMLElement>(null);
  useLayoutEffect(() => {
    count.current += 1;
    if (output.current) output.current.textContent = String(count.current);
  });
  return output;
}

function Plain({ label }: { label: string }) {
  const out = useCommitCounter();
  return (
    <li>
      {label}: rendered <strong data-testid="plain-renders" ref={out} /> times
    </li>
  );
}

const Memoised = memo(function Memoised({ label }: { label: string }) {
  const out = useCommitCounter();
  return (
    <li>
      {label}: rendered <strong data-testid="memo-renders" ref={out} /> times
    </li>
  );
});

/**
 * React.memo (16.6): the function-component version of PureComponent. A
 * memoised component re-renders only when its props change (shallow
 * comparison). Click the button: the parent re-renders, the plain child
 * re-renders with it, the memoised one does not.
 */
export function MemoDemo() {
  const [ticks, setTicks] = useState(0);
  return (
    <>
      <button type="button" onClick={() => setTicks((t) => t + 1)}>
        Re-render the parent ({ticks})
      </button>
      <ul>
        <Plain label="Plain child" />
        <Memoised label="memo() child" />
      </ul>
    </>
  );
}
