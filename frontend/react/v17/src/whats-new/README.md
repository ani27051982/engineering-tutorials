# What's new in React 17

React 17.0 shipped on 20 October 2020 with **no new developer-facing
features**. The React team called it a "stepping stone": it changes how
React attaches to the page so that later upgrades can be gradual (two
React versions can now share a page), and it removes old surprises. Every
demo lives in `demos/` and is wrapped in `data-testid="whatsnew-demo"`.

| Change | Demo file | What to try |
|---|---|---|
| New JSX transform (`react/jsx-runtime`) | `JsxTransformDemo.tsx` | Compare the compiled output; call `jsx()` by hand |
| Event delegation on the root container | `EventDelegationDemo.tsx` | A second React root inside the page: with `stopPropagation` on, neither the native wrapper listener nor the outer app hears the click |
| No event pooling | `NoPoolingDemo.tsx` | The handler reads `e.target` 50 ms later, which threw/warned in 16 without `e.persist()` |
| Asynchronous effect cleanup | `EffectTimingDemo.tsx` | Remove the child: the parent's layout effect is logged before the child's `useEffect` cleanup (16 did the reverse) |

Not demoed: `onScroll` no longer bubbles, `onFocus`/`onBlur` use
`focusin`/`focusout`, `undefined` returned from `memo`/`forwardRef` throws,
native-style component stacks.

```tsx
// Two React roots on one page. In 16 both listened on `document`;
// in 17 each listens on its own container, so this really stops the event:
<button onClick={(e) => e.stopPropagation()}>Click the inner app</button>
```

**Common mistakes**

- Keeping `import React from 'react'` "because JSX needs it": with the new
  transform it is unused (lint rules `react/react-in-jsx-scope` can go).
- Relying on `document.addEventListener('click', ...)` running *after*
  React handlers that call `stopPropagation()`: from 17 it does not run at
  all.
- Reading `ref.current` in a `useEffect` cleanup: by the time 17 runs it,
  the node may be gone.
