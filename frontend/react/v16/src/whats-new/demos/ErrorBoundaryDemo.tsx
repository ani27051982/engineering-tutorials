/**
 * Demo where an error boundary catches a counter that crashes at three and
 * offers a reset button.
 *
 * @author Animesh Kumar Dubey
 */
import React, { useState } from 'react';
import { ErrorBoundary } from '../../app/ErrorBoundary';

/** A counter that crashes on purpose when it reaches 3. */
function BuggyCounter() {
  const [count, setCount] = useState(0);
  if (count === 3) throw new Error('I crashed at 3!');
  return (
    <button type="button" onClick={() => setCount((c) => c + 1)}>
      Buggy count: {count}
    </button>
  );
}

/**
 * Error boundaries (16.0). The boundary (app/ErrorBoundary.tsx, a class
 * with getDerivedStateFromError / componentDidCatch) catches the render
 * error and shows a fallback; the rest of the page keeps working.
 */
export function ErrorBoundaryDemo() {
  return (
    <ErrorBoundary
      fallback={(error, reset) => (
        <p>
          Caught: <strong data-testid="boundary-error">{error.message}</strong>{' '}
          <button type="button" onClick={reset}>
            Reset the counter
          </button>
        </p>
      )}
    >
      <BuggyCounter />
    </ErrorBoundary>
  );
}
