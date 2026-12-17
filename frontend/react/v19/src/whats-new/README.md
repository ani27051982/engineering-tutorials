# What's new in React 19

React 19.0 shipped on **5 December 2024**, 19.1 in March 2025 and 19.2 in
October 2025; this folder uses 19.3.1. The theme of 19.0 is **Actions**:
async transitions that React tracks for you, plus `use()`, simpler refs and
context, and document metadata. Each section on `/whats-new` has a live demo
(`data-testid="whatsnew-demo"`) from `demos/`.

| Demo | Feature | What to try |
|---|---|---|
| `ActionsDemo.tsx` | `useActionState` + `useFormStatus` (19.0) | save a blank name: the action returns an error; the button shows "Saving…" from `useFormStatus` |
| `OptimisticDemo.tsx` | `useOptimistic` (19.0) | like: the count goes up at once; tick "Make the server fail" and it rolls back |
| `UsePromiseDemo.tsx` | `use(promise)` + Suspense (19.0) | fetch a quote: fallback, then the value, no effect involved |
| `ContextDemo.tsx` | `<Context value>` as provider, `use(Context)` (19.0) | the badge reads the theme with `use()` after an early return |
| `RefsDemo.tsx` | `ref` as a prop, ref cleanup functions (19.0) | focus an input through a plain `ref` prop; a callback ref returns its cleanup |
| `MetadataDemo.tsx` | `<title>` / `<meta>` from components (19.0) | the tab title changes while the demo is mounted |
| `ActivityDemo.tsx` | `<Activity>` (19.2) | count, switch tab, switch back: the count survives |
| `EffectEventDemo.tsx` | `useEffectEvent` (19.2) | an effect reads the latest value without re-running |

```tsx
// ref as a prop: no forwardRef
function NameInput({ ref, ...props }: { ref?: Ref<HTMLInputElement> }) {
  return <input ref={ref} {...props} />;
}

// ref cleanup: the callback may return a function (sketch)
const measure = useCallback((node: HTMLElement) => {
  const observer = new ResizeObserver(...);
  observer.observe(node);
  return () => observer.disconnect();   // called on detach, instead of ref(null)
}, []);
```

**StrictMode in 19.** Besides double effects (since 18), development
StrictMode now also attaches, cleans up and re-attaches callback refs on
mount, and `useMemo` / `useCallback` reuse the first render's result
during the second render.

**Removed in 19** (all deprecated earlier): `ReactDOM.render` / `hydrate`
(use `createRoot` / `hydrateRoot`), `propTypes` and `defaultProps` on
function components, string refs, legacy context (`contextTypes`),
`react-dom/test-utils` (`act` comes from `react`).

**Common mistakes**

- Wrapping the whole app in one Action-aware form library before learning
  the primitives: `<form action>` plus `useActionState` covers most forms.
- `useOptimistic` updates outside an action: they revert immediately.
- Inline callback refs (`ref={(n) => ...}`) that set state: a new function
  each render means detach + re-attach each render (always true), so the
  state update loops. Keep them stable with `useCallback`.
