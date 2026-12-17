/**
 * A tiny `render` for React 15.
 *
 * @testing-library/react needs React 16.8+ (it imports `act` and, since
 * v13, `createRoot`), so this project uses @testing-library/dom directly
 * (screen, queries, waitFor, findBy) and mounts components the React 15
 * way: `ReactDOM.render` into a container attached to document.body.
 * The container must be in the document because React 15 listens for
 * events on `document`. `cleanup()` unmounts every container afterwards
 * (tests/setup.ts calls it after each test).
 *
 * React 15 has no `act()`: updates inside React event handlers are applied
 * before the event returns, and other updates (after a promise or timer)
 * are applied synchronously, so the DOM is current as soon as a query runs.
 * Asynchronous results are awaited with `findBy...` / `waitFor`.
 *
 * @author Animesh Kumar Dubey
 */
import type { ReactElement } from 'react';
import ReactDOM from 'react-dom';

const containers = new Set<HTMLElement>();

/** What {@link render} returns. */
export interface RenderResult {
  container: HTMLElement;
  /** Re-renders the same root with a new element (React 15 updates in place). */
  rerender(ui: ReactElement<unknown>): void;
  unmount(): void;
}

/** Mounts `ui` into a fresh `<div>` in document.body. */
export function render(ui: ReactElement<unknown>): RenderResult {
  const container = document.createElement('div');
  document.body.appendChild(container);
  containers.add(container);
  ReactDOM.render(ui, container);
  return {
    container,
    rerender: (next) => {
      ReactDOM.render(next, container);
    },
    unmount: () => {
      ReactDOM.unmountComponentAtNode(container);
      container.remove();
      containers.delete(container);
    },
  };
}

/** Unmounts everything {@link render} mounted. */
export function cleanup() {
  containers.forEach((container) => {
    ReactDOM.unmountComponentAtNode(container);
    container.remove();
  });
  containers.clear();
}
