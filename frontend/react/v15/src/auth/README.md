# Sign in, session and guard (React 15)

**Concept.** A form that validates locally, asks an auth service, stores
the user and sends them to a protected page. A guard keeps signed-out
visitors out of `/dashboard`.

| File | What it shows |
|---|---|
| `authService.ts` | a fake backend: `authenticate(DEMO_ACCOUNTS, ...)` behind an async API with a delay. A real app would POST to a server; the password list would never reach the browser |
| `session.tsx` | a small session store (`getUser` / `signIn` / `signOut` / `subscribe`) persisted in `sessionStorage['tutorial.user']`; `<SessionProvider>` puts it on **legacy context**; the `withSession` **higher-order component** reads it |
| `LoginPage.tsx` | controlled inputs, `noValidate`, field errors, **callback refs** to focus the first invalid field, pending state, `role="alert"`, a `mounted` flag for the async answer, `history.push` from the router props |
| `PrivateRoute.tsx` | the guard: a `<Route render>` that returns the page or `<Redirect to="/login" />` |

**Legacy context, and why it is discouraged.**

```tsx
class SessionProvider extends Component<{ store: SessionStore }> {
  static childContextTypes = { session: sessionStoreShape.isRequired };
  getChildContext() { return { session: this.props.store }; }
  render() { return React.Children.only(this.props.children); }
}

class WithSession extends Component {
  static contextTypes = { session: sessionStoreShape.isRequired };
  componentDidMount() { this.unsubscribe = this.context.session.subscribe(() => this.setState(...)); }
  componentWillUnmount() { this.unsubscribe(); }
  ...
}
```

The React 15 documentation marks context as experimental and advises
against it in application code. The API was expected to change (React 16.3
replaced it with `createContext`), and changes to a context value are not
reliably delivered: if any component between provider and consumer returns
`false` from `shouldComponentUpdate` (every `PureComponent` can), the
consumer never re-renders. Hence the pattern used here (and by
react-redux): put a *stable* object on context, and let each consumer
subscribe to it. React Router 4 does not do this, which is why a
`PureComponent` around its links or routes can block a location change
(see the comment in `app/Layout.tsx`). The alternative is plain prop passing, which is
fine for one or two levels.

**Callback refs.**

```tsx
<input ref={(el) => (this.emailInput = el)} ... />
// later: if (errors.email && this.emailInput) this.emailInput.focus();
```

String refs (`ref="email"` + `this.refs.email`) still worked in 15 but
were already discouraged; React 16.3 added `createRef`.

**Common mistakes**

- Putting the *user* on context instead of a store: sign-in does not reach
  components behind a `PureComponent`.
- Forgetting `componentWillUnmount` in the subscriber: every unmounted
  consumer keeps a listener and React warns on the next change.
- `ref="email"` string refs: they tie the ref to the owner component and
  are removed in later versions.
- Handling only "right" and "wrong": a request can also fail. Without a
  rejection handler the form stays pending and the button disabled for good.
- Forgetting `noValidate`: the browser shows its own bubble for
  `type="email"` and your validation never runs.
- Treating the client-side guard as security. It is UX; the server must
  still check every request.
