/**
 * Demo of a plain counter store read by two components through
 * useSyncExternalStore, with an increment button.
 *
 * @author Animesh Kumar Dubey
 */
import { useSyncExternalStore } from 'react';

/** A store that knows nothing about React: a value, listeners, and setters. */
export function createCounterStore(initial = 0) {
  let value = initial;
  const listeners = new Set<() => void>();
  return {
    get: () => value,
    subscribe(listener: () => void) {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    increment() {
      value += 1;
      listeners.forEach((l) => l());
    },
  };
}

const counterStore = createCounterStore();

function Reader({ name, store }: { name: string; store: ReturnType<typeof createCounterStore> }) {
  const value = useSyncExternalStore(store.subscribe, store.get);
  return (
    <li>
      {name} sees <strong data-testid="store-value">{value}</strong>
    </li>
  );
}

/**
 * `useSyncExternalStore`: subscribe components to a store that lives
 * outside React (Redux, a WebSocket cache, sessionStorage...). Under
 * concurrent rendering, every reader sees the same snapshot in one render,
 * so they can never "tear" (disagree). The app's session uses this hook.
 */
export function ExternalStoreDemo({ store = counterStore }: { store?: ReturnType<typeof createCounterStore> }) {
  return (
    <>
      <ul>
        <Reader name="Reader A" store={store} />
        <Reader name="Reader B" store={store} />
      </ul>
      <button type="button" onClick={store.increment}>
        Increment the store
      </button>
    </>
  );
}
