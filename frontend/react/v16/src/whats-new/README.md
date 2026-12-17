# What's new in React 16

React 16.0 shipped on 26 September 2017 with **Fiber**, a rewrite of the
core. The 16.x line kept adding features until 16.14 (October 2020); the
biggest was **hooks** in 16.8 (6 February 2019). Every demo lives in
`demos/` and is wrapped in `data-testid="whatsnew-demo"`.

| Feature (release) | Demo file | What to try |
|---|---|---|
| Fragments (16.0 arrays/strings, 16.2 `<Fragment>` / `<>`) | `FragmentsDemo.tsx` | `<dt>`/`<dd>` pairs directly inside `<dl>`, no wrapper |
| Error boundaries (16.0; `getDerivedStateFromError` 16.6) | `ErrorBoundaryDemo.tsx` + `app/ErrorBoundary.tsx` | Click the buggy counter three times, then reset |
| Portals (16.0) | `PortalDemo.tsx` | The modal is in `<body>`, yet its clicks bubble to the demo's `onClick` |
| `createRef`, `forwardRef` (16.3) | `RefsDemo.tsx` | A class focuses an input inside a function component |
| New context API (16.3; `static contextType` 16.6) | `ContextDemo.tsx` | Consumer and `contextType` follow the Provider |
| `getDerivedStateFromProps` (16.3) | `DerivedStateDemo.tsx` | Type, then switch user: the draft resets |
| `React.memo` (16.6) | `MemoDemo.tsx` | Re-render the parent: the memo child's count stays |
| `React.lazy` + `Suspense` (16.6) | `LazyDemo.tsx` + `LazyGreeting.tsx` | Load a chunk on demand with a fallback |
| Hooks (16.8) | `HooksDemo.tsx` | `useState`, `useEffect` with cleanup (tab title), a custom `useToggle` |

16.3 also renamed the legacy lifecycles to `UNSAFE_componentWillMount`,
`UNSAFE_componentWillReceiveProps` and `UNSAFE_componentWillUpdate`, and
added `<StrictMode>` to warn about them. 16.14 back-ported the new JSX
transform; this folder keeps the classic runtime.

**Common mistakes**

- Expecting an error boundary to catch errors from event handlers or
  promises: it only catches errors during rendering and lifecycles.
- Using `getDerivedStateFromProps` to copy props into state "just in case";
  most of the time a `key` or a derived value is simpler.
- Wrapping everything in `React.memo`: the props comparison has a cost,
  and an inline object or function prop defeats it anyway.
