/**
 * Demo that loads the LazyGreeting component on demand with React.lazy and
 * shows a Suspense fallback meanwhile.
 *
 * @author Animesh Kumar Dubey
 */
import React, { lazy, Suspense, useState } from 'react';

// The import() starts only when <LazyGreeting> first renders.
const LazyGreeting = lazy(() => import('./LazyGreeting'));

/**
 * React.lazy + Suspense (16.6) for code splitting. `lazy` takes a function
 * returning a dynamic import of a module with a default export; `Suspense`
 * shows the fallback until the chunk arrives. In 16 this works on the
 * client only (no server rendering), and data fetching with Suspense came
 * much later. The app's routes use the same trick (app/App.tsx).
 */
export function LazyDemo() {
  const [show, setShow] = useState(false);
  return (
    <>
      <button type="button" onClick={() => setShow(true)} disabled={show}>
        Load the component
      </button>
      {show && (
        <Suspense fallback={<p>Loading the chunk…</p>}>
          <LazyGreeting />
        </Suspense>
      )}
    </>
  );
}
