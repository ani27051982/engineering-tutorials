/**
 * Client Component button that counts its clicks in state, paired with the
 * server refresh demo on the what's-new page.
 *
 * @author Animesh Kumar Dubey
 */
'use client';

import { useState } from 'react';

/** A Client Component: state and event handlers need the browser. */
export function Counter() {
  const [count, setCount] = useState(0);
  return (
    <button type="button" onClick={() => setCount((c) => c + 1)}>
      Clicked {count} {count === 1 ? 'time' : 'times'}
    </button>
  );
}
