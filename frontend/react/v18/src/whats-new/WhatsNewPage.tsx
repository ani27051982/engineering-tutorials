/**
 * React 18 what's-new page with demos of automatic batching, transitions,
 * deferred values, useId, external stores and StrictMode effects.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactNode } from 'react';
import { BatchingDemo } from './demos/BatchingDemo';
import { DeferredValueDemo } from './demos/DeferredValueDemo';
import { ExternalStoreDemo } from './demos/ExternalStoreDemo';
import { StrictEffectsDemo } from './demos/StrictEffectsDemo';
import { TransitionDemo } from './demos/TransitionDemo';
import { UseIdDemo } from './demos/UseIdDemo';

/** One feature: a title, why it matters, and a live demo. */
function Feature({ title, children, demo }: { title: string; children: ReactNode; demo: ReactNode }) {
  return (
    <section className="demo" data-testid="whatsnew-demo" aria-label={title}>
      <h2>{title}</h2>
      {children}
      {demo}
    </section>
  );
}

/**
 * React 18.0 (March 2022) headline features. Everything here relies on the
 * new root API, `createRoot` (see main.tsx); under the legacy
 * `ReactDOM.render` root, React 18 behaves like React 17.
 */
export function WhatsNewPage() {
  return (
    <>
      <h1>What's new in React 18</h1>
      <p>
        React 18 introduced <strong>concurrent rendering</strong>: React can prepare a render in the background,
        interrupt it, and throw it away. You opt in by creating the root with <code>createRoot</code> and by marking
        updates as non-urgent. Server-side features (streaming SSR with Suspense, selective hydration) are part of
        the same release but need a server, so they are only mentioned here.
      </p>
      <Feature title="Automatic batching" demo={<BatchingDemo />}>
        <p>
          Several state updates in a timeout, promise or native event handler now produce a single render. Use{' '}
          <code>flushSync</code> when you really need the DOM updated immediately.
        </p>
      </Feature>
      <Feature title="Transitions: useTransition" demo={<TransitionDemo />}>
        <p>
          <code>startTransition</code> marks an update as interruptible; <code>isPending</code> says it is still
          rendering. Urgent updates (typing, clicking) jump the queue.
        </p>
      </Feature>
      <Feature title="useDeferredValue" demo={<DeferredValueDemo />}>
        <p>Render an expensive part of the screen with a value that is allowed to lag behind the input.</p>
      </Feature>
      <Feature title="useId" demo={<UseIdDemo />}>
        <p>Stable unique ids for label/input pairs and ARIA attributes, identical on server and client.</p>
      </Feature>
      <Feature title="useSyncExternalStore" demo={<ExternalStoreDemo />}>
        <p>The supported way to read a store that lives outside React without tearing.</p>
      </Feature>
      <Feature title="StrictMode: effects run twice in development" demo={<StrictEffectsDemo />}>
        <p>
          Development builds mount, unmount and remount components to prepare for features that preserve state
          across unmounts. Write effects whose cleanup undoes their setup.
        </p>
      </Feature>
    </>
  );
}
