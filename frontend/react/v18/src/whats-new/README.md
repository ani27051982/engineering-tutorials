# What's new in React 18

React 18.0 shipped on 29 March 2022. Its theme is **concurrent rendering**,
switched on by the new root API. Every demo lives in `demos/` and is wrapped
in `data-testid="whatsnew-demo"` on the page.

| Feature | Demo file | What to try |
|---|---|---|
| Automatic batching (with `createRoot`) | `BatchingDemo.tsx` | "Two updates in a timeout" adds one DOM commit; the `flushSync` button adds two |
| `useTransition` / `startTransition` | `TransitionDemo.tsx` | Click "Posts" (slow) then "Contact": the slow render is abandoned, `isPending` shows meanwhile |
| `useDeferredValue` | `DeferredValueDemo.tsx` | Type: the input is instant, the result count catches up |
| `useId` | `UseIdDemo.tsx` | Two copies of one component get different ids |
| `useSyncExternalStore` | `ExternalStoreDemo.tsx` | Two readers of a non-React store always agree |
| StrictMode remounts effects (dev only) | `StrictEffectsDemo.tsx` | "Mount the probe": set up → cleaned up → set up in `npm start`; one line in the production build |

Also in 18 but not demoed (they need a server or a library):
streaming server rendering with `<Suspense>` (`renderToPipeableStream`),
selective hydration, `hydrateRoot`, and `useInsertionEffect` (for CSS-in-JS
libraries).

```tsx
// main.tsx: the switch that turns all of this on
createRoot(document.getElementById('root')!).render(<App />);
// React 17 style, still accepted in 18 with a warning, behaves like 17:
// ReactDOM.render(<App />, document.getElementById('root'));
```

**Common mistakes**

- Upgrading the package but keeping `ReactDOM.render`: none of the
  concurrent features (or automatic batching) apply.
- Wrapping a controlled input's own `setState` in `startTransition`.
- Expecting a transition to interrupt one long function: React pauses between
  components, not inside one. `TransitionDemo.tsx` makes every slow row a
  component for that reason.
- "Fixing" the double effect in development by removing StrictMode instead
  of adding the missing cleanup.
